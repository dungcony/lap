package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.SensorSnapshot;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

public final class SensorHelperService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public SensorSnapshot readOnce() {
        Optional<Path> helper = ToolLocator.findSensorHelper();
        if (helper.isEmpty() || !ToolLocator.isWindows()) {
            return emptySnapshot(List.of("Chạy ngoài môi trường Windows hoặc thiếu HardwareSensorHelper.exe."));
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(
                List.of(helper.get().toString(), "--once"),
                Duration.ofSeconds(15)
        );
        if (!res.isSuccess() || res.stdout().isBlank()) {
            String err = res.stderr().isBlank() ? "Không đọc được dữ liệu từ HardwareSensorHelper." : res.stderr().trim();
            return emptySnapshot(List.of(err));
        }
        return parseSnapshotJson(res.stdout());
    }

    public StreamingSession startStream(int intervalMs, Consumer<SensorSnapshot> onSnapshot) {
        Optional<Path> helper = ToolLocator.findSensorHelper();
        if (helper.isEmpty() || !ToolLocator.isWindows()) {
            return new StreamingSession(null, null);
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    helper.get().toString(),
                    "--stream",
                    String.valueOf(Math.max(250, intervalMs))
            );
            Process process = pb.start();
            Thread readerThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.isBlank()) {
                            continue;
                        }
                        SensorSnapshot snap = parseSnapshotJson(line);
                        onSnapshot.accept(snap);
                    }
                } catch (IOException ignored) {
                }
            }, "sensor-stream-reader");
            readerThread.setDaemon(true);
            readerThread.start();
            return new StreamingSession(process, readerThread);
        } catch (IOException ex) {
            return new StreamingSession(null, null);
        }
    }

    public static SensorSnapshot parseSnapshotJson(String jsonLine) {
        try {
            JsonNode root = MAPPER.readTree(jsonLine);
            long ts = root.path("timestampMs").asLong(System.currentTimeMillis());

            JsonNode cpu = root.path("cpu");
            List<Double> coreTemps = new ArrayList<>();
            if (cpu.has("coreTemps") && cpu.get("coreTemps").isArray()) {
                for (JsonNode n : cpu.get("coreTemps")) {
                    if (n.isNumber()) {
                        coreTemps.add(n.asDouble());
                    }
                }
            }

            List<SensorSnapshot.GpuSensor> gpus = new ArrayList<>();
            if (root.has("gpus") && root.get("gpus").isArray()) {
                for (JsonNode g : root.get("gpus")) {
                    gpus.add(new SensorSnapshot.GpuSensor(
                            textOrNull(g, "name"),
                            textOrNull(g, "vendorId"),
                            textOrNull(g, "deviceId"),
                            textOrNull(g, "subSystemId"),
                            textOrNull(g, "vbiosVersion"),
                            textOrNull(g, "driverVersion"),
                            textOrNull(g, "pcieLinkInfo"),
                            doubleOrNull(g, "coreTempC"),
                            doubleOrNull(g, "hotspotTempC"),
                            doubleOrNull(g, "vramTempC"),
                            doubleOrNull(g, "coreClockMhz"),
                            doubleOrNull(g, "memoryClockMhz"),
                            doubleOrNull(g, "loadPct"),
                            doubleOrNull(g, "powerW"),
                            doubleOrNull(g, "fanRpm"),
                            doubleOrNull(g, "fanPwmPct"),
                            doubleOrNull(g, "vramUsedMb"),
                            doubleOrNull(g, "vramTotalMb")
                    ));
                }
            }

            JsonNode mb = root.path("motherboard");
            List<Double> mbFans = new ArrayList<>();
            if (mb.has("fansRpm") && mb.get("fansRpm").isArray()) {
                for (JsonNode n : mb.get("fansRpm")) {
                    if (n.isNumber()) {
                        mbFans.add(n.asDouble());
                    }
                }
            }

            List<SensorSnapshot.StorageSensor> storages = new ArrayList<>();
            if (root.has("storages") && root.get("storages").isArray()) {
                for (JsonNode s : root.get("storages")) {
                    storages.add(new SensorSnapshot.StorageSensor(
                            textOrNull(s, "name"),
                            doubleOrNull(s, "tempC"),
                            doubleOrNull(s, "remainingLifePct"),
                            doubleOrNull(s, "totalWrittenGb")
                    ));
                }
            }

            List<String> warnings = new ArrayList<>();
            if (root.has("warnings") && root.get("warnings").isArray()) {
                for (JsonNode w : root.get("warnings")) {
                    if (w.isTextual() && !w.asText().isBlank()) {
                        warnings.add(w.asText());
                    }
                }
            }

            return new SensorSnapshot(
                    ts,
                    doubleOrNull(cpu, "packageTempC"),
                    doubleOrNull(cpu, "maxCoreTempC"),
                    coreTemps,
                    doubleOrNull(cpu, "avgClockMhz"),
                    doubleOrNull(cpu, "maxClockMhz"),
                    doubleOrNull(cpu, "packagePowerW"),
                    doubleOrNull(cpu, "loadPct"),
                    cpu.path("thermalThrottle").asBoolean(false),
                    gpus,
                    doubleOrNull(mb, "vcoreV"),
                    doubleOrNull(mb, "volt12V"),
                    doubleOrNull(mb, "volt5V"),
                    doubleOrNull(mb, "volt33V"),
                    mbFans,
                    storages,
                    warnings
            );
        } catch (Exception ex) {
            return emptySnapshot(List.of("Lỗi phân tích JSON cảm biến: " + ex.getMessage()));
        }
    }

    private static SensorSnapshot emptySnapshot(List<String> warnings) {
        return new SensorSnapshot(
                System.currentTimeMillis(),
                null, null, List.of(), null, null, null, null, false,
                List.of(), null, null, null, null, List.of(), List.of(), warnings
        );
    }

    private static Double doubleOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        return node.get(field).asDouble();
    }

    private static String textOrNull(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String text = node.get(field).asText();
        return text.isBlank() ? null : text;
    }

    public static final class StreamingSession implements AutoCloseable {
        private final Process process;
        private final Thread readerThread;

        public StreamingSession(Process process, Thread readerThread) {
            this.process = process;
            this.readerThread = readerThread;
        }

        @Override
        public void close() {
            if (process != null) {
                try {
                    process.getOutputStream().close();
                } catch (IOException ignored) {
                }
                if (process.isAlive()) {
                    process.destroy();
                    try {
                        if (!process.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            process.destroyForcibly();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        process.destroyForcibly();
                    }
                }
            }
            if (readerThread != null && readerThread.isAlive()) {
                try {
                    readerThread.join(1000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
