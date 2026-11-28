package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.PeripheralModels;
import oshi.SystemInfo;
import oshi.hardware.UsbDevice;

import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.TargetDataLine;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

public final class PeripheralService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public enum SpeakerChannel {
        LEFT, RIGHT, STEREO
    }

    public PeripheralModels.PeripheralScanResult scanPeripherals() {
        List<PeripheralModels.PnpDeviceStatus> devices = scanWindowsPnpDevices();
        PeripheralModels.WifiStatus wifi = scanWifiStatus();
        List<String> usbControllers = devices.stream()
                .filter(d -> "USB".equals(d.category()))
                .map(PeripheralModels.PnpDeviceStatus::name)
                .toList();
        return new PeripheralModels.PeripheralScanResult(devices, wifi, usbControllers);
    }

    private List<PeripheralModels.PnpDeviceStatus> scanWindowsPnpDevices() {
        if (!ToolLocator.isWindows()) {
            return List.of();
        }
        String ps = """
                $classes = @('MEDIA','AudioEndpoint','Camera','Image','Keyboard','Mouse','HIDClass','Bluetooth','Net','USB')
                Get-CimInstance Win32_PnPEntity -ErrorAction SilentlyContinue |
                  Where-Object { $classes -contains $_.PNPClass } |
                  Select-Object PNPClass,Name,Status,ConfigManagerErrorCode,PNPDeviceID |
                  ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(10));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        return parsePnpJson(res.stdout());
    }

    public static List<PeripheralModels.PnpDeviceStatus> parsePnpJson(String json) {
        List<PeripheralModels.PnpDeviceStatus> list = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                addPnpNode(root, list);
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    addPnpNode(n, list);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static void addPnpNode(JsonNode n, List<PeripheralModels.PnpDeviceStatus> out) {
        String pnpClass = n.path("PNPClass").asText("").trim();
        String name = n.path("Name").asText("").trim();
        if (name.isBlank()) {
            return;
        }
        String status = n.path("Status").asText("").trim();
        int errCode = n.path("ConfigManagerErrorCode").asInt(0);
        String pnpId = n.path("PNPDeviceID").asText("").trim();

        String category = mapCategory(pnpClass, name);
        if (category == null) {
            return;
        }

        // Skip generic virtual/root entries when classifying noisy HID devices unless they have errors.
        if ("HID".equals(category) && errCode == 0 && !name.toLowerCase(Locale.ROOT).contains("touchpad")
                && !name.toLowerCase(Locale.ROOT).contains("precision")
                && !name.toLowerCase(Locale.ROOT).contains("synaptics")
                && !name.toLowerCase(Locale.ROOT).contains("elan")) {
            return;
        }

        DiagnosticSeverity sev = errCode == 0 ? DiagnosticSeverity.PASS
                : (errCode == 22 ? DiagnosticSeverity.WARN : DiagnosticSeverity.FAIL);
        String detailStatus = errCode == 0 ? (status.isBlank() ? "OK" : status)
                : "Lỗi Device Manager (Code " + errCode + ")";

        out.add(new PeripheralModels.PnpDeviceStatus(category, name, detailStatus, errCode, pnpId, sev));
    }

    private static String mapCategory(String pnpClass, String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return switch (pnpClass.toUpperCase(Locale.ROOT)) {
            case "MEDIA", "AUDIOENDPOINT" -> "Âm thanh / Mic";
            case "CAMERA", "IMAGE" -> "Webcam";
            case "KEYBOARD" -> "Bàn phím";
            case "MOUSE" -> "Chuột / Touchpad";
            case "HIDCLASS" -> "HID";
            case "BLUETOOTH" -> "Bluetooth";
            case "NET" -> (lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("wireless")
                    || lower.contains("ethernet") || lower.contains("lan") || lower.contains("realtek")
                    || lower.contains("intel") || lower.contains("mediatek") || lower.contains("qualcomm"))
                    ? "Mạng / Wi-Fi" : null;
            case "USB" -> (lower.contains("host controller") || lower.contains("root hub")) ? "USB" : null;
            default -> null;
        };
    }

    public PeripheralModels.WifiStatus scanWifiStatus() {
        if (!ToolLocator.isWindows()) {
            return new PeripheralModels.WifiStatus(false, "", "", "Chưa kiểm tra (Linux)", "", null, "", "");
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(
                List.of("netsh", "wlan", "show", "interfaces"),
                Duration.ofSeconds(5)
        );
        if (res.stdout().isBlank()) {
            return new PeripheralModels.WifiStatus(false, "", "", "Không có hoặc đã tắt Wi-Fi", "", null, "", "");
        }
        return parseNetshWlanOutput(res.stdout());
    }

    public static PeripheralModels.WifiStatus parseNetshWlanOutput(String output) {
        if (output == null || output.isBlank() || output.toLowerCase(Locale.ROOT).contains("no wireless interface")) {
            return new PeripheralModels.WifiStatus(false, "", "", "Không có card Wi-Fi", "", null, "", "");
        }
        String name = "";
        String state = "";
        String ssid = "";
        String radio = "";
        String rx = "";
        String tx = "";
        Integer signal = null;

        for (String rawLine : output.split("\\R")) {
            int colon = rawLine.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = rawLine.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String val = rawLine.substring(colon + 1).trim();
            if (key.equals("description") || key.equals("name")) {
                if (key.equals("description") || name.isBlank()) {
                    name = val;
                }
            } else if (key.equals("state")) {
                state = val;
            } else if (key.equals("ssid")) {
                ssid = val;
            } else if (key.contains("radio type")) {
                radio = val;
            } else if (key.contains("receive rate")) {
                rx = val;
            } else if (key.contains("transmit rate")) {
                tx = val;
            } else if (key.equals("signal")) {
                try {
                    signal = Integer.parseInt(val.replace("%", "").trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        boolean present = !name.isBlank() || !state.isBlank();
        return new PeripheralModels.WifiStatus(present, name, radio, state, ssid, signal, rx, tx);
    }

    public Set<String> snapshotConnectedUsbDevices() {
        Set<String> items = new LinkedHashSet<>();
        List<UsbDevice> roots = new SystemInfo().getHardware().getUsbDevices(true);
        collectUsbTree(roots, items);
        return items;
    }

    private void collectUsbTree(List<UsbDevice> nodes, Set<String> out) {
        if (nodes == null) {
            return;
        }
        for (UsbDevice u : nodes) {
            String n = u.getName() != null ? u.getName().trim() : "";
            String vid = u.getVendorId() != null ? u.getVendorId().trim() : "";
            String pid = u.getProductId() != null ? u.getProductId().trim() : "";
            if (!n.isBlank() && !n.toLowerCase(Locale.ROOT).contains("root hub")) {
                String label = (!vid.isBlank() && !pid.isBlank())
                        ? String.format("%s [%s:%s]", n, vid, pid)
                        : n;
                out.add(label);
            }
            collectUsbTree(u.getConnectedDevices(), out);
        }
    }

    public void playSpeakerTestTone(SpeakerChannel channel) throws LineUnavailableException {
        float sampleRate = 44100f;
        AudioFormat fmt = new AudioFormat(sampleRate, 16, 2, true, false);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
        try (SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info)) {
            line.open(fmt, 8192);
            line.start();
            int totalSamples = (int) (sampleRate * 1.4);
            byte[] buf = new byte[totalSamples * 4];
            double freq = channel == SpeakerChannel.LEFT ? 440.0 : (channel == SpeakerChannel.RIGHT ? 587.33 : 523.25);

            for (int i = 0; i < totalSamples; i++) {
                double env = Math.min(1.0, Math.min(i / 800.0, (totalSamples - i) / 1200.0));
                short sample = (short) (Math.sin(2.0 * Math.PI * freq * i / sampleRate) * 14000.0 * env);
                short left = (channel == SpeakerChannel.LEFT || channel == SpeakerChannel.STEREO) ? sample : 0;
                short right = (channel == SpeakerChannel.RIGHT || channel == SpeakerChannel.STEREO) ? sample : 0;

                int idx = i * 4;
                buf[idx] = (byte) (left & 0xFF);
                buf[idx + 1] = (byte) ((left >> 8) & 0xFF);
                buf[idx + 2] = (byte) (right & 0xFF);
                buf[idx + 3] = (byte) ((right >> 8) & 0xFF);
            }
            line.write(buf, 0, buf.length);
            line.drain();
            line.stop();
        }
    }

    public byte[] recordMicrophone(int durationMs, AtomicBoolean cancelled, IntConsumer vuCallback)
            throws LineUnavailableException {
        AudioFormat fmt = new AudioFormat(16000f, 16, 1, true, false);
        DataLine.Info info = new DataLine.Info(TargetDataLine.class, fmt);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();

        try (TargetDataLine mic = (TargetDataLine) AudioSystem.getLine(info)) {
            mic.open(fmt, 4096);
            mic.start();
            byte[] chunk = new byte[1024];
            long endMs = System.currentTimeMillis() + durationMs;

            while (System.currentTimeMillis() < endMs && !cancelled.get()) {
                int read = mic.read(chunk, 0, chunk.length);
                if (read > 0) {
                    baos.write(chunk, 0, read);
                    vuCallback.accept(computeRmsPercent(chunk, read));
                }
            }
            mic.stop();
        }
        return baos.toByteArray();
    }

    public void playbackRecordedMic(byte[] pcmData) throws LineUnavailableException {
        if (pcmData == null || pcmData.length == 0) {
            return;
        }
        AudioFormat fmt = new AudioFormat(16000f, 16, 1, true, false);
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, fmt);
        try (SourceDataLine line = (SourceDataLine) AudioSystem.getLine(info)) {
            line.open(fmt, 4096);
            line.start();
            line.write(pcmData, 0, pcmData.length);
            line.drain();
            line.stop();
        }
    }

    private static int computeRmsPercent(byte[] pcm16Le, int length) {
        if (length < 2) {
            return 0;
        }
        double sumSq = 0;
        int samples = length / 2;
        for (int i = 0; i < samples * 2; i += 2) {
            short s = (short) ((pcm16Le[i] & 0xFF) | (pcm16Le[i + 1] << 8));
            sumSq += (double) s * s;
        }
        double rms = Math.sqrt(sumSq / samples);
        return (int) Math.min(100, Math.round((rms / 12000.0) * 100.0));
    }

    public List<PeripheralModels.CameraDevice> listCameras() {
        Optional<Path> camExe = ToolLocator.findCameraHelper();
        if (camExe.isEmpty() || !ToolLocator.isWindows()) {
            return List.of();
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(
                List.of(camExe.get().toString(), "--list"),
                Duration.ofSeconds(8)
        );
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        List<PeripheralModels.CameraDevice> cams = new ArrayList<>();
        try {
            JsonNode arr = MAPPER.readTree(res.stdout());
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    cams.add(new PeripheralModels.CameraDevice(
                            n.path("index").asInt(0),
                            n.path("name").asText("Camera"),
                            n.path("width").asInt(0),
                            n.path("height").asInt(0)
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return cams;
    }

    public CameraStreamSession startCameraStream(int cameraIndex, Consumer<BufferedImage> onFrame, Consumer<String> onError) {
        Optional<Path> camExe = ToolLocator.findCameraHelper();
        if (camExe.isEmpty() || !ToolLocator.isWindows()) {
            onError.accept("Không tìm thấy CameraHelper.exe (chỉ hỗ trợ trên Windows).");
            return new CameraStreamSession(null, null);
        }
        try {
            Process proc = new ProcessBuilder(
                    camExe.get().toString(),
                    "--stream",
                    String.valueOf(cameraIndex)
            ).start();
            Thread reader = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.startsWith("FRAME ")) {
                            String[] parts = line.split(" ", 4);
                            if (parts.length == 4) {
                                byte[] jpeg = Base64.getDecoder().decode(parts[3]);
                                BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
                                if (img != null) {
                                    onFrame.accept(img);
                                }
                            }
                        }
                    }
                } catch (Exception ex) {
                    onError.accept("Lỗi đọc luồng camera: " + ex.getMessage());
                }
            }, "camera-stream-reader");
            reader.setDaemon(true);
            reader.start();
            return new CameraStreamSession(proc, reader);
        } catch (IOException ex) {
            onError.accept("Không khởi chạy được CameraHelper: " + ex.getMessage());
            return new CameraStreamSession(null, null);
        }
    }

    public static final class CameraStreamSession implements AutoCloseable {
        private final Process proc;
        private final Thread reader;

        public CameraStreamSession(Process proc, Thread reader) {
            this.proc = proc;
            this.reader = reader;
        }

        @Override
        public void close() {
            if (proc != null) {
                try {
                    proc.getOutputStream().write("STOP\n".getBytes(StandardCharsets.UTF_8));
                    proc.getOutputStream().flush();
                    proc.getOutputStream().close();
                } catch (IOException ignored) {
                }
                if (proc.isAlive()) {
                    proc.destroy();
                    try {
                        if (!proc.waitFor(1200, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            proc.destroyForcibly();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        proc.destroyForcibly();
                    }
                }
            }
            if (reader != null && reader.isAlive()) {
                try {
                    reader.join(800);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
