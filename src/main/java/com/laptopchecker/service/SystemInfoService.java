package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.RamModuleInfo;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.SystemOverview;
import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.ComputerSystem;
import oshi.hardware.GraphicsCard;
import oshi.hardware.HardwareAbstractionLayer;
import oshi.hardware.PhysicalMemory;
import oshi.software.os.OperatingSystem;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

public final class SystemInfoService {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<Integer> LAPTOP_CHASSIS = Set.of(8, 9, 10, 11, 14, 30, 31, 32);
    private static final Set<Integer> DESKTOP_CHASSIS = Set.of(3, 4, 5, 6, 7, 13, 15, 35);

    private final SystemInfo oshi = new SystemInfo();

    public record HardwareSnapshotBundle(
            SystemOverview overview,
            CpuInfo cpu,
            List<RamModuleInfo> ramModules,
            List<GpuInfo> gpus,
            SensorSnapshot sensors
    ) {
    }

    public HardwareSnapshotBundle collectAll(SensorSnapshot existingSensors) {
        HardwareAbstractionLayer hal = oshi.getHardware();
        OperatingSystem os = oshi.getOperatingSystem();

        ComputerSystem cs = hal.getComputerSystem();
        SystemOverview.DeviceType deviceType = detectDeviceType(hal, cs.getManufacturer(), cs.getModel());
        WindowsSystemMeta winMeta = readWindowsSystemMeta();
        String sku = winMeta.sku();
        boolean isAdmin = checkAdminPrivileges();

        String mbMfg = cleanHardwareField(safeStr(cs.getBaseboard().getManufacturer()));
        if (mbMfg.isBlank()) {
            mbMfg = winMeta.boardMfg();
        }
        String mbModel = cleanHardwareField(safeStr(cs.getBaseboard().getModel()));
        if (mbModel.isBlank()) {
            mbModel = !winMeta.boardModel().isBlank() ? winMeta.boardModel() : winMeta.boardProduct();
        }

        SensorSnapshot sensors = existingSensors != null ? existingSensors : new SensorHelperService().readOnce();

        SystemOverview overview = new SystemOverview(
                deviceType,
                cleanHardwareField(safeStr(cs.getManufacturer())),
                cleanHardwareField(safeStr(cs.getModel())),
                sku,
                cleanHardwareField(safeStr(cs.getSerialNumber())),
                mbMfg,
                mbModel,
                safeStr(cs.getFirmware().getVersion()),
                safeStr(cs.getFirmware().getReleaseDate()),
                os.getFamily() + " " + os.getVersionInfo().getVersion(),
                safeStr(os.getVersionInfo().getBuildNumber()),
                os.getSystemUptime(),
                isAdmin
        );

        CentralProcessor proc = hal.getProcessor();
        CentralProcessor.ProcessorIdentifier pid = proc.getProcessorIdentifier();
        long baseClock = pid.getVendorFreq() > 0 ? pid.getVendorFreq() / 1_000_000L : 0L;
        long maxClock = proc.getMaxFreq() > 0 ? proc.getMaxFreq() / 1_000_000L : 0L;
        if (sensors != null && sensors.cpuMaxClockMhz() != null && sensors.cpuMaxClockMhz() > maxClock) {
            maxClock = Math.round(sensors.cpuMaxClockMhz());
        }
        CpuInfo cpu = new CpuInfo(
                safeStr(pid.getName()),
                safeStr(pid.getVendor()),
                safeStr(pid.getIdentifier()),
                proc.getPhysicalProcessorCount(),
                proc.getLogicalProcessorCount(),
                baseClock,
                maxClock
        );

        List<RamModuleInfo> ramModules = collectRamModules(hal);
        List<GpuInfo> gpus = collectGpus(hal, sensors, deviceType == SystemOverview.DeviceType.LAPTOP);

        return new HardwareSnapshotBundle(overview, cpu, ramModules, gpus, sensors);
    }

    private SystemOverview.DeviceType detectDeviceType(HardwareAbstractionLayer hal, String manufacturer, String model) {
        if (ToolLocator.isWindows()) {
            ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(
                    "(Get-CimInstance Win32_SystemEnclosure | Select-Object -ExpandProperty ChassisTypes) -join ','",
                    Duration.ofSeconds(6)
            );
            if (res.isSuccess() && !res.stdout().isBlank()) {
                for (String token : res.stdout().trim().split(",")) {
                    try {
                        int code = Integer.parseInt(token.trim());
                        if (LAPTOP_CHASSIS.contains(code)) {
                            return SystemOverview.DeviceType.LAPTOP;
                        }
                        if (DESKTOP_CHASSIS.contains(code)) {
                            return SystemOverview.DeviceType.DESKTOP;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        if (!hal.getPowerSources().isEmpty()) {
            return SystemOverview.DeviceType.LAPTOP;
        }
        String combined = (safeStr(manufacturer) + " " + safeStr(model)).toLowerCase(Locale.ROOT);
        if (combined.contains("thinkpad") || combined.contains("ideapad") || combined.contains("thinkbook")
                || combined.contains("yoga") || combined.contains("latitude") || combined.contains("elitebook")
                || combined.contains("probook") || combined.contains("pavilion") || combined.contains("victus")
                || combined.contains("omen") || combined.contains("zenbook") || combined.contains("vivobook")
                || combined.contains("legion") || combined.contains("inspiron") || combined.contains("xps")
                || combined.contains("nitro") || combined.contains("predator") || combined.contains("aspire")
                || combined.contains("swift") || combined.contains("tuf") || combined.contains("rog")
                || combined.contains("modern") || combined.contains("katana")) {
            return SystemOverview.DeviceType.LAPTOP;
        }
        return ToolLocator.isWindows() ? SystemOverview.DeviceType.DESKTOP : SystemOverview.DeviceType.UNKNOWN;
    }

    private record WindowsSystemMeta(String sku, String boardMfg, String boardProduct, String boardModel) {
    }

    private WindowsSystemMeta readWindowsSystemMeta() {
        if (!ToolLocator.isWindows()) {
            return new WindowsSystemMeta("", "", "", "");
        }
        String ps = """
                $cs = Get-CimInstance Win32_ComputerSystem -ErrorAction SilentlyContinue | Select-Object -First 1
                $bb = Get-CimInstance Win32_BaseBoard -ErrorAction SilentlyContinue | Select-Object -First 1
                [PSCustomObject]@{
                  sku = if ($cs -and $cs.SystemSKUNumber) { [string]$cs.SystemSKUNumber } else { '' }
                  boardMfg = if ($bb -and $bb.Manufacturer) { [string]$bb.Manufacturer } else { '' }
                  boardProduct = if ($bb -and $bb.Product) { [string]$bb.Product } else { '' }
                  boardModel = if ($bb -and $bb.Model) { [string]$bb.Model } else { '' }
                } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(5));
        if (res.isSuccess() && !res.stdout().isBlank()) {
            try {
                JsonNode n = MAPPER.readTree(res.stdout());
                return new WindowsSystemMeta(
                        cleanHardwareField(n.path("sku").asText("")),
                        cleanHardwareField(n.path("boardMfg").asText("")),
                        cleanHardwareField(n.path("boardProduct").asText("")),
                        cleanHardwareField(n.path("boardModel").asText(""))
                );
            } catch (Exception ignored) {
            }
        }
        return new WindowsSystemMeta("", "", "", "");
    }

    private boolean checkAdminPrivileges() {
        if (!ToolLocator.isWindows()) {
            return false;
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(List.of("net", "session"), Duration.ofSeconds(3));
        return res.isSuccess();
    }

    private List<RamModuleInfo> collectRamModules(HardwareAbstractionLayer hal) {
        if (ToolLocator.isWindows()) {
            String ps = "Get-CimInstance Win32_PhysicalMemory | Select-Object DeviceLocator,Manufacturer,PartNumber,SerialNumber,Capacity,Speed,ConfiguredClockSpeed,SMBIOSMemoryType | ConvertTo-Json -Compress";
            ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(8));
            if (res.isSuccess() && !res.stdout().isBlank()) {
                List<RamModuleInfo> parsed = parseWmiRamJson(res.stdout());
                if (!parsed.isEmpty()) {
                    return parsed;
                }
            }
        }

        List<RamModuleInfo> fallback = new ArrayList<>();
        for (PhysicalMemory pm : hal.getMemory().getPhysicalMemory()) {
            int mhz = pm.getClockSpeed() > 0 ? (int) (pm.getClockSpeed() / 1_000_000L) : 0;
            fallback.add(new RamModuleInfo(
                    safeStr(pm.getBankLabel()),
                    safeStr(pm.getManufacturer()),
                    "",
                    "",
                    pm.getCapacity(),
                    safeStr(pm.getMemoryType()),
                    mhz,
                    mhz
            ));
        }
        return fallback;
    }

    public static List<RamModuleInfo> parseWmiRamJson(String json) {
        List<RamModuleInfo> result = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(json);
            if (root.isObject()) {
                result.add(parseRamNode(root));
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    result.add(parseRamNode(n));
                }
            }
        } catch (Exception ignored) {
        }
        return result;
    }

    private static RamModuleInfo parseRamNode(JsonNode n) {
        int smbiosType = n.path("SMBIOSMemoryType").asInt(0);
        String typeStr = switch (smbiosType) {
            case 24 -> "DDR3";
            case 26 -> "DDR4";
            case 29 -> "LPDDR4";
            case 30 -> "LPDDR4X";
            case 34 -> "DDR5";
            case 35 -> "LPDDR5";
            default -> smbiosType > 0 ? "RAM (" + smbiosType + ")" : "Unknown";
        };
        int rated = n.path("Speed").asInt(0);
        int configured = n.path("ConfiguredClockSpeed").asInt(rated);
        return new RamModuleInfo(
                n.path("DeviceLocator").asText("").trim(),
                n.path("Manufacturer").asText("").trim(),
                n.path("PartNumber").asText("").trim(),
                n.path("SerialNumber").asText("").trim(),
                n.path("Capacity").asLong(0),
                typeStr,
                rated,
                configured > 0 ? configured : rated
        );
    }

    private List<GpuInfo> collectGpus(HardwareAbstractionLayer hal, SensorSnapshot sensors, boolean isLaptop) {
        List<DxgiAdapterInfo> dxgiList = queryDxgiAdapters();
        List<GraphicsCard> oshiCards = hal.getGraphicsCards();
        List<GpuInfo> result = new ArrayList<>();

        if (!dxgiList.isEmpty()) {
            for (DxgiAdapterInfo d : dxgiList) {
                SensorSnapshot.GpuSensor sensorMatch = matchGpuSensor(d.name(), d.deviceId(), sensors);
                String driverVer = sensorMatch != null && sensorMatch.driverVersion() != null
                        ? sensorMatch.driverVersion()
                        : findOshiDriverVersion(d.name(), oshiCards);
                boolean discrete = isDiscreteGpu(d.vendorId(), d.name(), d.dedicatedVramMb());
                result.add(new GpuInfo(
                        d.name(),
                        d.vendorId(),
                        d.deviceId(),
                        d.subSysId(),
                        d.dedicatedVramMb(),
                        driverVer,
                        sensorMatch != null && sensorMatch.vbiosVersion() != null ? sensorMatch.vbiosVersion() : "",
                        sensorMatch != null && sensorMatch.pcieLinkInfo() != null ? sensorMatch.pcieLinkInfo() : "",
                        discrete
                ));
            }
            return result;
        }

        List<WmiVideoController> wmiGpus = queryWmiVideoControllers();
        for (GraphicsCard gc : oshiCards) {
            String devIdRaw = safeStr(gc.getDeviceId());
            String ven = extractHexId(devIdRaw, "VEN_");
            String dev = extractHexId(devIdRaw, "DEV_");
            String subSys = extractSegment(devIdRaw, "SUBSYS_", 8);

            SensorSnapshot.GpuSensor sensorMatch = matchGpuSensor(gc.getName(), dev, sensors);
            WmiVideoController wmiMatch = matchWmiVideoController(gc.getName(), wmiGpus);

            if (ven == null && sensorMatch != null && isHex4(sensorMatch.vendorId())) {
                ven = sensorMatch.vendorId().toUpperCase(Locale.ROOT);
            }
            if (dev == null && sensorMatch != null && isHex4(sensorMatch.deviceId())) {
                dev = sensorMatch.deviceId().toUpperCase(Locale.ROOT);
            }
            if (subSys == null && sensorMatch != null && sensorMatch.subSystemId() != null) {
                subSys = sensorMatch.subSystemId();
            }

            if (ven == null && wmiMatch != null) {
                ven = extractHexId(wmiMatch.pnpDeviceId(), "VEN_");
            }
            if (dev == null && wmiMatch != null) {
                dev = extractHexId(wmiMatch.pnpDeviceId(), "DEV_");
            }
            if (subSys == null && wmiMatch != null) {
                subSys = extractSegment(wmiMatch.pnpDeviceId(), "SUBSYS_", 8);
            }

            if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("NVIDIA")) {
                ven = "10DE";
            } else if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("AMD")) {
                ven = "1002";
            } else if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("INTEL")) {
                ven = "8086";
            }

            long vramMb = gc.getVRam() / (1024L * 1024L);
            if (sensorMatch != null && sensorMatch.vramTotalMb() != null && sensorMatch.vramTotalMb() > vramMb) {
                vramMb = Math.round(sensorMatch.vramTotalMb());
            }
            String driverVer = sensorMatch != null && sensorMatch.driverVersion() != null && !sensorMatch.driverVersion().isBlank()
                    ? sensorMatch.driverVersion()
                    : (wmiMatch != null && !wmiMatch.driverVersion().isBlank()
                    ? wmiMatch.driverVersion()
                    : cleanDriverVersion(gc.getVersionInfo()));

            // Avoid exposing WMI adapter labels like "VideoController1" as PCI device IDs.
            String cleanDev = isHex4(dev) ? dev.toUpperCase(Locale.ROOT) : "";
            result.add(new GpuInfo(
                    safeStr(gc.getName()),
                    ven != null ? ven.toUpperCase(Locale.ROOT) : "",
                    cleanDev,
                    subSys,
                    vramMb,
                    driverVer,
                    sensorMatch != null ? safeStr(sensorMatch.vbiosVersion()) : "",
                    sensorMatch != null ? safeStr(sensorMatch.pcieLinkInfo()) : "",
                    isDiscreteGpu(ven, gc.getName(), vramMb)
            ));
        }
        return result;
    }

    private record DxgiAdapterInfo(String name, String vendorId, String deviceId, String subSysId, long dedicatedVramMb) {
    }

    private record WmiVideoController(String name, String pnpDeviceId, String driverVersion) {
    }

    private List<DxgiAdapterInfo> queryDxgiAdapters() {
        Optional<Path> gpuHelper = ToolLocator.findGpuStressHelper();
        if (gpuHelper.isEmpty() || !ToolLocator.isWindows()) {
            return List.of();
        }
        ProcessRunner.CommandResult res = ProcessRunner.run(
                List.of(gpuHelper.get().toString(), "--list"),
                Duration.ofSeconds(6)
        );
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        List<DxgiAdapterInfo> list = new ArrayList<>();
        try {
            JsonNode arr = MAPPER.readTree(res.stdout());
            if (arr.isArray()) {
                for (JsonNode n : arr) {
                    list.add(new DxgiAdapterInfo(
                            n.path("name").asText(""),
                            n.path("vendorId").asText(""),
                            n.path("deviceId").asText(""),
                            n.path("subSysId").asText(""),
                            n.path("dedicatedVramMb").asLong(0)
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private List<WmiVideoController> queryWmiVideoControllers() {
        if (!ToolLocator.isWindows()) {
            return List.of();
        }
        String ps = "Get-CimInstance Win32_VideoController -ErrorAction SilentlyContinue | Select-Object Name,PNPDeviceID,DriverVersion | ConvertTo-Json -Compress";
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(5));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return List.of();
        }
        List<WmiVideoController> list = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(res.stdout());
            if (root.isObject()) {
                list.add(new WmiVideoController(
                        root.path("Name").asText("").trim(),
                        root.path("PNPDeviceID").asText("").trim(),
                        root.path("DriverVersion").asText("").trim()
                ));
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    list.add(new WmiVideoController(
                            n.path("Name").asText("").trim(),
                            n.path("PNPDeviceID").asText("").trim(),
                            n.path("DriverVersion").asText("").trim()
                    ));
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private WmiVideoController matchWmiVideoController(String gpuName, List<WmiVideoController> wmiList) {
        String target = normalizeGpuName(gpuName);
        if (target.isBlank()) {
            return null;
        }
        for (WmiVideoController w : wmiList) {
            String candidate = normalizeGpuName(w.name());
            if (!candidate.isBlank() && (candidate.equals(target) || candidate.contains(target) || target.contains(candidate))) {
                return w;
            }
        }
        return null;
    }

    private String findOshiDriverVersion(String gpuName, List<GraphicsCard> cards) {
        String target = normalizeGpuName(gpuName);
        if (target.isBlank() || cards == null) {
            return "";
        }
        for (GraphicsCard gc : cards) {
            String candidate = normalizeGpuName(gc.getName());
            if (!candidate.isBlank() && (candidate.equals(target) || candidate.contains(target) || target.contains(candidate))) {
                return cleanDriverVersion(gc.getVersionInfo());
            }
        }
        return "";
    }

    private SensorSnapshot.GpuSensor matchGpuSensor(String gpuName, String deviceId, SensorSnapshot sensors) {
        if (sensors == null || sensors.gpus() == null) {
            return null;
        }
        String normTarget = normalizeGpuName(gpuName);
        for (SensorSnapshot.GpuSensor gs : sensors.gpus()) {
            if (deviceId != null && !deviceId.isBlank() && gs.deviceId() != null && deviceId.equalsIgnoreCase(gs.deviceId())) {
                return gs;
            }
            if (!normTarget.isBlank() && gs.name() != null) {
                String normSensor = normalizeGpuName(gs.name());
                if (!normSensor.isBlank() && (normTarget.contains(normSensor) || normSensor.contains(normTarget))) {
                    return gs;
                }
            }
        }
        return null;
    }

    private static String normalizeGpuName(String name) {
        if (name == null) {
            return "";
        }
        return name.replace("(R)", "")
                .replace("(r)", "")
                .replace("(TM)", "")
                .replace("(tm)", "")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private boolean isDiscreteGpu(String vendorId, String name, long vramMb) {
        String upper = safeStr(name).toUpperCase(Locale.ROOT);
        if ("10DE".equalsIgnoreCase(vendorId) || upper.contains("NVIDIA") || upper.contains("GEFORCE") || upper.contains("QUADRO")) {
            return true;
        }
        if ("1002".equalsIgnoreCase(vendorId) || upper.contains("RADEON")) {
            // Integrated Radeon Graphics usually has <= 512MB or "Radeon(TM) Graphics".
            return !upper.contains("RADEON(TM) GRAPHICS") && !upper.equals("AMD RADEON GRAPHICS") && vramMb >= 2048;
        }
        return upper.contains("ARC");
    }

    private static String extractHexId(String pnp, String key) {
        return extractSegment(pnp, key, 4);
    }

    private static String extractSegment(String pnp, String key, int len) {
        if (pnp == null) {
            return null;
        }
        String upper = pnp.toUpperCase(Locale.ROOT);
        int idx = upper.indexOf(key);
        if (idx >= 0 && idx + key.length() + len <= upper.length()) {
            return upper.substring(idx + key.length(), idx + key.length() + len);
        }
        return null;
    }

    private static boolean isHex4(String s) {
        if (s == null || s.length() != 4) {
            return false;
        }
        for (int i = 0; i < 4; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String cleanDriverVersion(String raw) {
        String s = safeStr(raw);
        if (s.toLowerCase(Locale.ROOT).startsWith("driverversion=")) {
            s = s.substring("driverversion=".length()).trim();
        }
        return s;
    }

    private static String cleanHardwareField(String raw) {
        String s = safeStr(raw);
        if (s.isBlank()) {
            return "";
        }
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.equals("unknown") || lower.equals("invalid") || lower.equals("default string")
                || lower.equals("to be filled by o.e.m.") || lower.equals("none") || lower.equals("n/a")) {
            return "";
        }
        return s;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }
}
