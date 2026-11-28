package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.db.SpecDatabase;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.FakeCapacityResult;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.StorageBenchmarkResult;
import com.laptopchecker.model.StorageDriveInfo;
import oshi.SystemInfo;
import oshi.hardware.HWDiskStore;
import oshi.software.os.OSFileStore;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StorageService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern MODEL_CAPACITY_PATTERN = Pattern.compile("\\b(120|128|240|250|256|480|500|512|960|1000|1024|2000|2048|4000|4096)\\s*(GB|TB)\\b", Pattern.CASE_INSENSITIVE);
    private static final int IO_CHUNK_BYTES = 4 * 1024 * 1024;
    private static final long FAKE_CHECK_CHUNK_BYTES = 64L * 1024 * 1024;

    private record WindowsDiskMeta(int index, String model, String serial, String busType, String mediaType,
                                   long sizeBytes, String driveLetters) {
    }

    private record SmartctlScanEntry(String name, String type) {
    }

    public List<StorageDriveInfo> scanDrives(SensorSnapshot sensors) {
        List<WindowsDiskMeta> wmiDisks = queryWindowsDiskMetadata();
        List<SmartctlData> smartList = queryAllSmartctl();
        List<StorageDriveInfo> result = new ArrayList<>();

        if (!wmiDisks.isEmpty()) {
            for (WindowsDiskMeta disk : wmiDisks) {
                SmartctlData smart = matchSmartctl(disk, smartList);
                SensorSnapshot.StorageSensor sensorMatch = matchStorageSensor(disk.model(), sensors);
                result.add(buildDriveInfo(
                        "PhysicalDrive" + disk.index(),
                        disk.driveLetters(),
                        firstNonBlank(smart != null ? smart.model : null, disk.model()),
                        firstNonBlank(smart != null ? smart.serial : null, disk.serial()),
                        smart != null ? smart.firmware : "",
                        disk.busType(),
                        disk.mediaType(),
                        disk.sizeBytes() > 0 ? disk.sizeBytes() : (smart != null ? smart.capacityBytes : 0L),
                        smart,
                        sensorMatch
                ));
            }
            return result;
        }

        if (!smartList.isEmpty()) {
            for (SmartctlData smart : smartList) {
                result.add(buildDriveInfo(
                        smart.deviceName,
                        "",
                        smart.model,
                        smart.serial,
                        smart.firmware,
                        smart.isNvme ? "NVMe" : "SATA",
                        "SSD",
                        smart.capacityBytes,
                        smart,
                        null
                ));
            }
            return result;
        }

        // Cross-platform fallback when neither Windows WMI nor smartctl is available (e.g. Linux dev test).
        SystemInfo si = new SystemInfo();
        List<OSFileStore> stores = si.getOperatingSystem().getFileSystem().getFileStores();
        for (HWDiskStore hw : si.getHardware().getDiskStores()) {
            String mount = stores.isEmpty() ? "" : stores.get(0).getMount();
            result.add(buildDriveInfo(
                    hw.getName(),
                    mount,
                    hw.getModel(),
                    hw.getSerial(),
                    "",
                    "Unknown",
                    "SSD",
                    hw.getSize(),
                    null,
                    matchStorageSensor(hw.getModel(), sensors)
            ));
        }
        return result;
    }

    public StorageBenchmarkResult runQuickSpeedBenchmark(StorageDriveInfo drive, long requestedBytes) throws IOException {
        Path root = resolveWritableMount(drive.mountLetter());
        long freeBytes = Files.getFileStore(root).getUsableSpace();
        long safeBytes = Math.min(requestedBytes, Math.max(256L * 1024 * 1024, freeBytes - 512L * 1024 * 1024));
        safeBytes = (safeBytes / IO_CHUNK_BYTES) * IO_CHUNK_BYTES;
        if (safeBytes < 128L * 1024 * 1024) {
            throw new IOException("Không đủ dung lượng trống trên ổ " + root + " để test tốc độ.");
        }

        Path testFile = root.resolve(".lc_speed_test_" + System.currentTimeMillis() + ".bin");
        byte[] pattern = new byte[IO_CHUNK_BYTES];
        new Random(0x5EED1234L).nextBytes(pattern);

        double writeMbPerSec;
        double readMbPerSec;

        try (Win32UnbufferedFile.AlignedBuffer buf = new Win32UnbufferedFile.AlignedBuffer(IO_CHUNK_BYTES)) {
            buf.writeBytes(pattern, IO_CHUNK_BYTES);
            long chunks = safeBytes / IO_CHUNK_BYTES;

            long t0 = System.nanoTime();
            try (Win32UnbufferedFile writer = Win32UnbufferedFile.openWrite(testFile)) {
                for (long i = 0; i < chunks; i++) {
                    writer.write(buf, IO_CHUNK_BYTES);
                }
                writer.forceToDisk();
            }
            long writeNs = Math.max(1L, System.nanoTime() - t0);
            writeMbPerSec = (safeBytes / (1024.0 * 1024.0)) / (writeNs / 1_000_000_000.0);

            long t1 = System.nanoTime();
            try (Win32UnbufferedFile reader = Win32UnbufferedFile.openRead(testFile)) {
                for (long i = 0; i < chunks; i++) {
                    int n = reader.read(buf, IO_CHUNK_BYTES);
                    if (n <= 0) {
                        break;
                    }
                }
            }
            long readNs = Math.max(1L, System.nanoTime() - t1);
            readMbPerSec = (safeBytes / (1024.0 * 1024.0)) / (readNs / 1_000_000_000.0);
        } finally {
            Files.deleteIfExists(testFile);
        }

        return evaluateBenchmark(drive, safeBytes, readMbPerSec, writeMbPerSec);
    }

    public static StorageBenchmarkResult evaluateBenchmark(
            StorageDriveInfo drive, long testSizeBytes, double readMbPerSec, double writeMbPerSec) {
        SpecDatabase db = SpecDatabase.getInstance();
        Optional<SpecDatabase.SsdModelEntry> modelMatch = db.findSsdModel(drive.model());
        String protoKey = drive.protocolProfile();
        if (modelMatch.isPresent() && ("Unknown".equals(protoKey) || protoKey == null || protoKey.isBlank())) {
            protoKey = modelMatch.get().protocol();
        }
        Optional<SpecDatabase.SsdProtocolBaseline> protoMatch = db.findSsdProtocol(protoKey);

        double minRead;
        double typicalRead;
        double minWrite;
        double typicalWrite;
        String baselineName;

        if (modelMatch.isPresent()) {
            SpecDatabase.SsdModelEntry m = modelMatch.get();
            typicalRead = m.ratedReadMb();
            typicalWrite = m.ratedWriteMb();
            minRead = typicalRead * 0.65;
            minWrite = typicalWrite * 0.55;
            baselineName = m.brand() + " " + m.pattern() + " (NSX: "
                    + Math.round(typicalRead) + "/" + Math.round(typicalWrite) + " MB/s)";
        } else if (protoMatch.isPresent()) {
            SpecDatabase.SsdProtocolBaseline p = protoMatch.get();
            minRead = p.minReadMb();
            typicalRead = p.typicalReadMb();
            minWrite = p.minWriteMb();
            typicalWrite = p.typicalWriteMb();
            baselineName = "Chuẩn " + p.label();
        } else {
            minRead = 350;
            typicalRead = 500;
            minWrite = 250;
            typicalWrite = 450;
            baselineName = "Chuẩn SATA/SSD cơ bản";
        }

        DiagnosticSeverity severity;
        String summary;
        if (readMbPerSec < minRead * 0.7 || writeMbPerSec < minWrite * 0.6) {
            severity = DiagnosticSeverity.FAIL;
            summary = String.format(Locale.ROOT,
                    "Tốc độ sụt giảm nặng so với %s (Đọc %.0f MB/s, Ghi %.0f MB/s).",
                    baselineName, readMbPerSec, writeMbPerSec);
        } else if (readMbPerSec < minRead || writeMbPerSec < minWrite) {
            severity = DiagnosticSeverity.WARN;
            summary = String.format(Locale.ROOT,
                    "Tốc độ thấp hơn ngưỡng kỳ vọng của %s (có thể chạy sai khe PCIe hoặc NAND xuống cấp/hết SLC cache).",
                    baselineName);
        } else {
            severity = DiagnosticSeverity.PASS;
            summary = String.format(Locale.ROOT,
                    "Tốc độ Đọc/Ghi đạt chuẩn %s (Đọc %.0f MB/s, Ghi %.0f MB/s).",
                    baselineName, readMbPerSec, writeMbPerSec);
        }

        return new StorageBenchmarkResult(
                drive.mountLetter().isBlank() ? drive.model() : drive.mountLetter() + " (" + drive.model() + ")",
                testSizeBytes,
                Math.round(writeMbPerSec * 10.0) / 10.0,
                Math.round(readMbPerSec * 10.0) / 10.0,
                Math.round(minRead),
                Math.round(typicalRead),
                Math.round(minWrite),
                Math.round(typicalWrite),
                baselineName,
                severity,
                summary
        );
    }

    /**
     * Writes deterministic sector-stamped unbuffered chunks across free disk space and verifies
     * every 4KB sector upon readback to expose wrap-around or discarded-write fake capacity drives.
     */
    public FakeCapacityResult runDeepFakeCapacityCheck(
            StorageDriveInfo drive,
            long requestedBytes,
            AtomicBoolean cancelled,
            BiConsumer<String, Integer> progressCallback
    ) throws IOException {
        Path root = resolveWritableMount(drive.mountLetter());
        FileStore store = Files.getFileStore(root);
        long freeBytes = store.getUsableSpace();
        long safetyMargin = 1024L * 1024 * 1024;
        long maxTestable = Math.max(0L, freeBytes - safetyMargin);
        long targetBytes = requestedBytes <= 0 ? maxTestable : Math.min(requestedBytes, maxTestable);
        targetBytes = (targetBytes / FAKE_CHECK_CHUNK_BYTES) * FAKE_CHECK_CHUNK_BYTES;

        if (targetBytes < FAKE_CHECK_CHUNK_BYTES) {
            throw new IOException("Không đủ dung lượng trống an toàn (cần ít nhất ~1.1 GB trống) trên " + root);
        }

        Path workDir = root.resolve(".lc_fake_cap_verify_" + System.currentTimeMillis());
        Files.createDirectories(workDir);
        List<Path> createdFiles = new ArrayList<>();
        int totalFiles = (int) (targetBytes / FAKE_CHECK_CHUNK_BYTES);
        long sessionSeed = System.nanoTime() ^ 0x9E3779B97F4A7C15L;
        byte[] ioScratch = new byte[IO_CHUNK_BYTES];

        try (Win32UnbufferedFile.AlignedBuffer buf = new Win32UnbufferedFile.AlignedBuffer(IO_CHUNK_BYTES)) {
            long globalOffset = 0;
            for (int fIdx = 0; fIdx < totalFiles; fIdx++) {
                if (cancelled.get()) {
                    return new FakeCapacityResult(root.toString(), targetBytes, globalOffset,
                            false, false, null, "Người dùng đã hủy kiểm tra.");
                }
                Path chunkFile = workDir.resolve(String.format("chunk_%05d.bin", fIdx));
                createdFiles.add(chunkFile);

                try (Win32UnbufferedFile writer = Win32UnbufferedFile.openWrite(chunkFile)) {
                    for (long sub = 0; sub < FAKE_CHECK_CHUNK_BYTES; sub += IO_CHUNK_BYTES) {
                        fillDeterministicBlock(ioScratch, globalOffset + sub, sessionSeed);
                        buf.writeBytes(ioScratch, IO_CHUNK_BYTES);
                        writer.write(buf, IO_CHUNK_BYTES);
                    }
                    writer.forceToDisk();
                } catch (IOException writeEx) {
                    return new FakeCapacityResult(root.toString(), targetBytes, globalOffset,
                            false, true, globalOffset,
                            String.format(Locale.ROOT, "Phát hiện lỗi ghi vật lý tại mốc %.2f GB: %s",
                                    globalOffset / (1024.0 * 1024 * 1024), writeEx.getMessage()));
                }

                globalOffset += FAKE_CHECK_CHUNK_BYTES;
                int pct = (int) ((fIdx + 1) * 50L / totalFiles);
                progressCallback.accept(String.format(Locale.ROOT, "Đang ghi kiểm chứng %.2f / %.2f GB...",
                        globalOffset / (1024.0 * 1024 * 1024), targetBytes / (1024.0 * 1024 * 1024)), pct);
            }

            long verifiedBytes = 0;
            for (int fIdx = 0; fIdx < createdFiles.size(); fIdx++) {
                if (cancelled.get()) {
                    return new FakeCapacityResult(root.toString(), targetBytes, verifiedBytes,
                            false, false, null, "Người dùng đã hủy kiểm tra trong pha đọc đối chiếu.");
                }
                Path chunkFile = createdFiles.get(fIdx);
                try (Win32UnbufferedFile reader = Win32UnbufferedFile.openRead(chunkFile)) {
                    for (long sub = 0; sub < FAKE_CHECK_CHUNK_BYTES; sub += IO_CHUNK_BYTES) {
                        int n = reader.read(buf, IO_CHUNK_BYTES);
                        if (n != IO_CHUNK_BYTES) {
                            long failAt = verifiedBytes + sub;
                            return new FakeCapacityResult(root.toString(), targetBytes, verifiedBytes,
                                    false, true, failAt,
                                    String.format(Locale.ROOT, "NGHI VẤN Ổ FAKE DUNG LƯỢNG! File bị cắt/hỏng khi đọc lại tại %.2f GB.",
                                            failAt / (1024.0 * 1024 * 1024)));
                        }
                        buf.readBytes(ioScratch, IO_CHUNK_BYTES);
                        int badSectorOffset = verifyDeterministicBlock(ioScratch, verifiedBytes + sub, sessionSeed);
                        if (badSectorOffset >= 0) {
                            long failAt = verifiedBytes + sub + badSectorOffset;
                            return new FakeCapacityResult(root.toString(), targetBytes, failAt,
                                    false, true, failAt,
                                    String.format(Locale.ROOT, "PHÁT HIỆN Ổ FAKE DUNG LƯỢNG! Dữ liệu đọc lại sai checksum tại mốc %.2f GB (ghi đè vòng lặp / mất dữ liệu).",
                                            failAt / (1024.0 * 1024 * 1024)));
                        }
                    }
                }
                verifiedBytes += FAKE_CHECK_CHUNK_BYTES;
                int pct = 50 + (int) ((fIdx + 1) * 50L / createdFiles.size());
                progressCallback.accept(String.format(Locale.ROOT, "Đang đọc đối chiếu %.2f / %.2f GB...",
                        verifiedBytes / (1024.0 * 1024 * 1024), targetBytes / (1024.0 * 1024 * 1024)), pct);
            }

            return new FakeCapacityResult(
                    root.toString(),
                    targetBytes,
                    verifiedBytes,
                    true,
                    false,
                    null,
                    String.format(Locale.ROOT, "Đạt! Đã ghi và đọc đối chiếu toàn vẹn %.2f GB vùng trống, không phát hiện lỗi fake dung lượng.",
                            verifiedBytes / (1024.0 * 1024 * 1024))
            );
        } finally {
            for (Path p : createdFiles) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            }
            try {
                Files.deleteIfExists(workDir);
            } catch (IOException ignored) {
            }
        }
    }

    public static void fillDeterministicBlock(byte[] block, long baseOffset, long sessionSeed) {
        ByteBuffer bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
        for (int pos = 0; pos < block.length; pos += 4096) {
            long sectorOffset = baseOffset + pos;
            long h = splitMix64(sectorOffset ^ sessionSeed);
            bb.putLong(pos, sectorOffset);
            for (int inner = 8; inner < 4096; inner += 8) {
                h = splitMix64(h + inner);
                bb.putLong(pos + inner, h);
            }
        }
    }

    public static int verifyDeterministicBlock(byte[] block, long baseOffset, long sessionSeed) {
        ByteBuffer bb = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN);
        for (int pos = 0; pos < block.length; pos += 4096) {
            long expectedOffset = baseOffset + pos;
            long h = splitMix64(expectedOffset ^ sessionSeed);
            if (bb.getLong(pos) != expectedOffset) {
                return pos;
            }
            for (int inner = 8; inner < 4096; inner += 8) {
                h = splitMix64(h + inner);
                if (bb.getLong(pos + inner) != h) {
                    return pos;
                }
            }
        }
        return -1;
    }

    private static long splitMix64(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private static Path resolveWritableMount(String mountLetter) throws IOException {
        Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
        if (mountLetter != null && !mountLetter.isBlank()) {
            for (String raw : mountLetter.split(",")) {
                String letter = raw.trim();
                if (letter.isEmpty()) {
                    continue;
                }
                Path p = Paths.get(letter.endsWith("\\") || letter.endsWith("/") ? letter : letter + "\\");
                if (canWriteProbeFile(p)) {
                    return p;
                }
                // Non-elevated runs cannot write to C:\ root, so reuse %TEMP% when it lives on the same drive.
                if (Files.exists(tmp) && tmp.toAbsolutePath().toString().toUpperCase(Locale.ROOT)
                        .startsWith(letter.substring(0, 1).toUpperCase(Locale.ROOT) + ":")) {
                    if (canWriteProbeFile(tmp)) {
                        return tmp;
                    }
                }
            }
        }
        if (Files.exists(tmp) && canWriteProbeFile(tmp)) {
            return tmp;
        }
        throw new IOException("Không tìm thấy phân vùng có quyền ghi để chạy test ổ đĩa.");
    }

    private static boolean canWriteProbeFile(Path dir) {
        if (!Files.exists(dir)) {
            return false;
        }
        Path probe = dir.resolve(".lc_probe_" + System.nanoTime());
        try {
            Files.createFile(probe);
            Files.deleteIfExists(probe);
            return true;
        } catch (IOException ex) {
            return false;
        }
    }

    private StorageDriveInfo buildDriveInfo(
            String deviceId,
            String mountLetter,
            String model,
            String serial,
            String firmware,
            String busType,
            String mediaType,
            long reportedBytes,
            SmartctlData smart,
            SensorSnapshot.StorageSensor sensorMatch
    ) {
        List<String> notes = new ArrayList<>();
        DiagnosticSeverity severity = DiagnosticSeverity.PASS;

        Boolean passed = smart != null ? smart.passed : null;
        Integer tempC = smart != null && smart.temperatureC != null
                ? smart.temperatureC
                : (sensorMatch != null && sensorMatch.tempC() != null ? (int) Math.round(sensorMatch.tempC()) : null);
        Long hours = smart != null ? smart.powerOnHours : null;
        Double tbwGb = smart != null && smart.totalWrittenGb != null
                ? smart.totalWrittenGb
                : (sensorMatch != null ? sensorMatch.totalWrittenGb() : null);
        Integer healthPct = smart != null && smart.healthRemainingPct != null
                ? smart.healthRemainingPct
                : (sensorMatch != null && sensorMatch.remainingLifePct() != null
                ? (int) Math.round(sensorMatch.remainingLifePct()) : null);
        Long errors = smart != null ? smart.mediaOrReallocatedErrors : null;
        String pcieLink = smart != null ? smart.pcieLinkInfo : "";
        String protoProfile = inferProtocolProfile(busType, mediaType, pcieLink);

        if (Boolean.FALSE.equals(passed)) {
            severity = DiagnosticSeverity.FAIL;
            notes.add("SMART báo FAIL — ổ cứng có nguy cơ hỏng!");
        }
        if (errors != null && errors > 0) {
            severity = DiagnosticSeverity.FAIL;
            notes.add("Phát hiện " + errors + " bad sector / media error.");
        }
        if (healthPct != null && healthPct < 20) {
            severity = worst(severity, DiagnosticSeverity.FAIL);
            notes.add("Tuổi thọ SSD còn rất thấp (" + healthPct + "%).");
        } else if (healthPct != null && healthPct < 60) {
            severity = worst(severity, DiagnosticSeverity.WARN);
            notes.add("SSD đã hao mòn đáng kể (còn " + healthPct + "%).");
        }
        if (tempC != null && tempC >= 70) {
            severity = worst(severity, DiagnosticSeverity.WARN);
            notes.add("Nhiệt độ ổ đang cao (" + tempC + "°C).");
        }

        // Cross-check capacity hint in model name (e.g. "Samsung 256GB") against reported size.
        Optional<String> capMismatch = detectModelCapacityMismatch(model, reportedBytes);
        if (capMismatch.isPresent()) {
            severity = DiagnosticSeverity.FAIL;
            notes.add(capMismatch.get());
        }

        if (smart == null) {
            if (severity == DiagnosticSeverity.PASS) {
                severity = DiagnosticSeverity.INFO;
            }
            notes.add("Không đọc được SMART chi tiết (ổ USB bridge không hỗ trợ hoặc thiếu smartctl.exe).");
        }

        String verdict = notes.isEmpty() ? "Tình trạng ổ cứng bình thường." : String.join(" ", notes);

        return new StorageDriveInfo(
                deviceId,
                mountLetter,
                safe(model),
                safe(serial),
                safe(firmware),
                safe(busType),
                protoProfile,
                reportedBytes,
                passed,
                tempC,
                hours,
                tbwGb != null ? Math.round(tbwGb * 10.0) / 10.0 : null,
                healthPct,
                errors,
                pcieLink,
                notes,
                severity,
                verdict
        );
    }

    public static Optional<String> detectModelCapacityMismatch(String model, long reportedBytes) {
        if (model == null || model.isBlank() || reportedBytes <= 0) {
            return Optional.empty();
        }
        Matcher m = MODEL_CAPACITY_PATTERN.matcher(model);
        if (!m.find()) {
            return Optional.empty();
        }
        long val = Long.parseLong(m.group(1));
        String unit = m.group(2).toUpperCase(Locale.ROOT);
        long modelBytes = "TB".equals(unit) ? val * 1_000_000_000_000L : val * 1_000_000_000L;
        double ratio = (double) reportedBytes / (double) modelBytes;
        if (ratio > 1.45 || ratio < 0.65) {
            return Optional.of(String.format(Locale.ROOT,
                    "NGHI VẤN FAKE DUNG LƯỢNG: Tên model ghi %d%s nhưng hệ thống báo %.0f GB!",
                    val, unit, reportedBytes / 1_000_000_000.0));
        }
        return Optional.empty();
    }

    private static String inferProtocolProfile(String busType, String mediaType, String pcieLink) {
        String bus = safe(busType).toUpperCase(Locale.ROOT);
        String media = safe(mediaType).toUpperCase(Locale.ROOT);
        String link = safe(pcieLink).toUpperCase(Locale.ROOT);

        if (bus.contains("NVME")) {
            if (link.contains("GEN5") || link.contains("32.0 GT/S")) return "NVME_PCIE5_X4";
            if (link.contains("GEN4") || link.contains("16.0 GT/S")) return "NVME_PCIE4_X4";
            if (link.contains("X2")) return "NVME_PCIE3_X2";
            return "NVME_PCIE3_X4";
        }
        if (bus.contains("USB")) {
            return "USB3";
        }
        if (media.contains("HDD")) {
            return "HDD_SATA";
        }
        return "SATA3";
    }

    private List<WindowsDiskMeta> queryWindowsDiskMetadata() {
        if (!ToolLocator.isWindows()) {
            return List.of();
        }
        String ps = "Get-Disk | ForEach-Object { " +
                "$d = $_; " +
                "$letters = (Get-Partition -DiskNumber $d.Number -ErrorAction SilentlyContinue | Where-Object { $_.DriveLetter } | ForEach-Object { $_.DriveLetter + ':' }) -join ', '; " +
                "$phys = Get-PhysicalDisk -ErrorAction SilentlyContinue | Where-Object { $_.DeviceId -eq [string]$d.Number } | Select-Object -First 1; " +
                "[PSCustomObject]@{ Index=$d.Number; Model=$d.FriendlyName; Serial=$d.SerialNumber; BusType=[string]$d.BusType; MediaType=if($phys){[string]$phys.MediaType}else{'SSD'}; Size=[int64]$d.Size; Letters=$letters } " +
                "} | ConvertTo-Json -Compress";
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(10));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        List<WindowsDiskMeta> out = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(res.stdout());
            if (root.isObject()) {
                out.add(parseWinDiskNode(root));
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    out.add(parseWinDiskNode(n));
                }
            }
            out.sort(Comparator.comparingInt(WindowsDiskMeta::index));
        } catch (Exception ignored) {
        }
        return out;
    }

    private static WindowsDiskMeta parseWinDiskNode(JsonNode n) {
        return new WindowsDiskMeta(
                n.path("Index").asInt(0),
                n.path("Model").asText("").trim(),
                n.path("Serial").asText("").trim(),
                n.path("BusType").asText("").trim(),
                n.path("MediaType").asText("").trim(),
                n.path("Size").asLong(0L),
                n.path("Letters").asText("").trim()
        );
    }

    public static final class SmartctlData {
        public String deviceName;
        public String model;
        public String serial;
        public String firmware;
        public long capacityBytes;
        public boolean isNvme;
        public Boolean passed;
        public Integer temperatureC;
        public Long powerOnHours;
        public Double totalWrittenGb;
        public Integer healthRemainingPct;
        public Long mediaOrReallocatedErrors;
        public String pcieLinkInfo;
    }

    private List<SmartctlData> queryAllSmartctl() {
        Optional<Path> smartctl = ToolLocator.findSmartctl();
        if (smartctl.isEmpty() || !ToolLocator.isWindows()) {
            return List.of();
        }
        ProcessRunner.CommandResult scanRes = ProcessRunner.run(
                List.of(smartctl.get().toString(), "--scan", "-j"),
                Duration.ofSeconds(10)
        );
        if (scanRes.stdout().isBlank()) {
            return List.of();
        }
        List<SmartctlScanEntry> entries = parseSmartctlScan(scanRes.stdout());
        List<SmartctlData> results = new ArrayList<>();
        for (SmartctlScanEntry e : entries) {
            List<String> cmd = new ArrayList<>();
            cmd.add(smartctl.get().toString());
            cmd.add("-a");
            cmd.add("-j");
            if (e.type() != null && !e.type().isBlank()) {
                cmd.add("-d");
                cmd.add(e.type());
            }
            cmd.add(e.name());
            ProcessRunner.CommandResult detailRes = ProcessRunner.run(cmd, Duration.ofSeconds(10));
            if (!detailRes.stdout().isBlank()) {
                SmartctlData parsed = parseSmartctlDetailJson(e.name(), detailRes.stdout());
                if (parsed != null) {
                    results.add(parsed);
                }
            }
        }
        return results;
    }

    public static List<SmartctlScanEntry> parseSmartctlScan(String json) {
        List<SmartctlScanEntry> list = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            JsonNode devs = root.path("devices");
            if (devs.isArray()) {
                for (JsonNode d : devs) {
                    String name = d.path("name").asText("");
                    String type = d.path("type").asText("");
                    if (!name.isBlank()) {
                        list.add(new SmartctlScanEntry(name, type));
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static SmartctlData parseSmartctlDetailJson(String deviceName, String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.has("model_name") && !root.has("smart_status")) {
                return null;
            }
            SmartctlData data = new SmartctlData();
            data.deviceName = deviceName;
            data.model = root.path("model_name").asText("").trim();
            data.serial = root.path("serial_number").asText("").trim();
            data.firmware = root.path("firmware_version").asText("").trim();
            data.capacityBytes = root.path("user_capacity").path("bytes").asLong(0L);
            data.isNvme = "nvme".equalsIgnoreCase(root.path("device").path("protocol").asText(""))
                    || root.has("nvme_smart_health_information_log");

            if (root.has("smart_status") && root.get("smart_status").has("passed")) {
                data.passed = root.get("smart_status").get("passed").asBoolean();
            }
            if (root.has("temperature") && root.get("temperature").has("current")) {
                data.temperatureC = root.get("temperature").get("current").asInt();
            }
            if (root.has("power_on_time") && root.get("power_on_time").has("hours")) {
                data.powerOnHours = root.get("power_on_time").get("hours").asLong();
            }

            if (root.has("nvme_smart_health_information_log")) {
                JsonNode nvme = root.get("nvme_smart_health_information_log");
                if (nvme.has("data_units_written")) {
                    // NVMe data unit = 1000 * 512 bytes = 512,000 bytes.
                    double bytes = nvme.get("data_units_written").asDouble() * 512_000.0;
                    data.totalWrittenGb = bytes / 1_000_000_000.0;
                }
                if (nvme.has("percentage_used")) {
                    int used = nvme.get("percentage_used").asInt();
                    data.healthRemainingPct = Math.max(0, 100 - used);
                }
                if (nvme.has("media_errors")) {
                    data.mediaOrReallocatedErrors = nvme.get("media_errors").asLong();
                }
                if (data.temperatureC == null && nvme.has("temperature")) {
                    data.temperatureC = nvme.get("temperature").asInt();
                }
                if (data.powerOnHours == null && nvme.has("power_on_hours")) {
                    data.powerOnHours = nvme.get("power_on_hours").asLong();
                }
            }

            if (root.has("ata_smart_attributes") && root.get("ata_smart_attributes").has("table")) {
                long errSum = 0;
                for (JsonNode attr : root.get("ata_smart_attributes").get("table")) {
                    int id = attr.path("id").asInt(-1);
                    long rawVal = attr.path("raw").path("value").asLong(0L);
                    int val = attr.path("value").asInt(0);
                    if (id == 5 || id == 197 || id == 198) {
                        errSum += Math.max(0L, rawVal & 0xFFFFFFFFL);
                    } else if (id == 9 && data.powerOnHours == null) {
                        data.powerOnHours = rawVal & 0xFFFFFFFFL;
                    } else if ((id == 231 || id == 233) && data.healthRemainingPct == null && val > 0 && val <= 100) {
                        data.healthRemainingPct = val;
                    } else if (id == 241 && data.totalWrittenGb == null && rawVal > 0) {
                        // Many SATA controllers report 512-byte LBAs in attribute 241.
                        data.totalWrittenGb = (rawVal * 512.0) / 1_000_000_000.0;
                    }
                }
                if (data.mediaOrReallocatedErrors == null) {
                    data.mediaOrReallocatedErrors = errSum;
                }
            }

            if (root.has("nvme_pci_vendor")) {
                data.pcieLinkInfo = "NVMe PCIe";
            }
            return data;
        } catch (Exception ex) {
            return null;
        }
    }

    private SmartctlData matchSmartctl(WindowsDiskMeta disk, List<SmartctlData> smartList) {
        if (smartList.isEmpty()) {
            return null;
        }
        String ser = safe(disk.serial()).replace("_", "").replace("-", "").toUpperCase(Locale.ROOT);
        for (SmartctlData s : smartList) {
            String sSer = safe(s.serial).replace("_", "").replace("-", "").toUpperCase(Locale.ROOT);
            if (!ser.isBlank() && !sSer.isBlank() && (ser.contains(sSer) || sSer.contains(ser))) {
                return s;
            }
        }
        String mod = safe(disk.model()).toUpperCase(Locale.ROOT);
        for (SmartctlData s : smartList) {
            String sMod = safe(s.model).toUpperCase(Locale.ROOT);
            if (!mod.isBlank() && !sMod.isBlank() && (mod.contains(sMod) || sMod.contains(mod))) {
                return s;
            }
        }
        if (disk.index() >= 0 && disk.index() < smartList.size()) {
            return smartList.get(disk.index());
        }
        return null;
    }

    private SensorSnapshot.StorageSensor matchStorageSensor(String model, SensorSnapshot sensors) {
        if (sensors == null || sensors.storages() == null || model == null) {
            return null;
        }
        String lower = model.toLowerCase(Locale.ROOT);
        for (SensorSnapshot.StorageSensor st : sensors.storages()) {
            if (st.name() != null) {
                String sn = st.name().toLowerCase(Locale.ROOT);
                if (lower.contains(sn) || sn.contains(lower)) {
                    return st;
                }
            }
        }
        return null;
    }

    private static String firstNonBlank(String a, String b) {
        return (a != null && !a.isBlank()) ? a : safe(b);
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }

    private static DiagnosticSeverity worst(DiagnosticSeverity a, DiagnosticSeverity b) {
        Map<DiagnosticSeverity, Integer> rank = new HashMap<>();
        rank.put(DiagnosticSeverity.INFO, 0);
        rank.put(DiagnosticSeverity.UNKNOWN, 0);
        rank.put(DiagnosticSeverity.PASS, 1);
        rank.put(DiagnosticSeverity.WARN, 2);
        rank.put(DiagnosticSeverity.FAIL, 3);
        return rank.getOrDefault(a, 0) >= rank.getOrDefault(b, 0) ? a : b;
    }
}
