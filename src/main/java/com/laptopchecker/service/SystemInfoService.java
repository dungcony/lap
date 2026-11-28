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
        String sku = readSystemSkuViaWmi().orElse("");
        boolean isAdmin = checkAdminPrivileges();

        SystemOverview overview = new SystemOverview(
                deviceType,
                safeStr(cs.getManufacturer()),
                safeStr(cs.getModel()),
                sku,
                safeStr(cs.getSerialNumber()),
                safeStr(cs.getBaseboard().getManufacturer()),
                safeStr(cs.getBaseboard().getModel()),
                safeStr(cs.getFirmware().getVersion()),
                safeStr(cs.getFirmware().getReleaseDate()),
                os.getFamily() + " " + os.getVersionInfo().getVersion(),
                safeStr(os.getVersionInfo().getBuildNumber()),
                os.getSystemUptime(),
                isAdmin
        );

        CentralProcessor proc = hal.getProcessor();
        CentralProcessor.ProcessorIdentifier pid = proc.getProcessorIdentifier();
        CpuInfo cpu = new CpuInfo(
                safeStr(pid.getName()),
                safeStr(pid.getVendor()),
                safeStr(pid.getIdentifier()),
                proc.getPhysicalProcessorCount(),
                proc.getLogicalProcessorCount(),
                pid.getVendorFreq() > 0 ? pid.getVendorFreq() / 1_000_000L : 0L,
                proc.getMaxFreq() > 0 ? proc.getMaxFreq() / 1_000_000L : 0L
        );

        List<RamModuleInfo> ramModules = collectRamModules(hal);
        SensorSnapshot sensors = existingSensors != null ? existingSensors : new SensorHelperService().readOnce();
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
        if (combined.contains("thinkpad") || combined.contains("latitude") || combined.contains("elitebook")
                || combined.contains("probook") || combined.contains("zenbook") || combined.contains("vivobook")
                || combined.contains("legion") || combined.contains("inspiron") || combined.contains("xps")) {
            return SystemOverview.DeviceType.LAPTOP;
        }
        return ToolLocator.isWindows() ? SystemOverview.DeviceType.DESKTOP : SystemOverview.DeviceType.UNKNOWN;
    }

    private Optional<String> readSystemSkuViaWmi() {
        if (!ToolLocator.isWindows()) {
            return Optional.empty();
        }
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(
                "(Get-CimInstance Win32_ComputerSystem).SystemSKUNumber",
                Duration.ofSeconds(5)
        );
        if (res.isSuccess() && !res.stdout().isBlank()) {
            return Optional.of(res.stdout().trim());
        }
        return Optional.empty();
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
        List<GpuInfo> result = new ArrayList<>();

        if (!dxgiList.isEmpty()) {
            for (DxgiAdapterInfo d : dxgiList) {
                SensorSnapshot.GpuSensor sensorMatch = matchGpuSensor(d.name(), d.deviceId(), sensors);
                boolean discrete = isDiscreteGpu(d.vendorId(), d.name(), d.dedicatedVramMb());
                result.add(new GpuInfo(
                        d.name(),
                        d.vendorId(),
                        d.deviceId(),
                        d.subSysId(),
                        d.dedicatedVramMb(),
                        sensorMatch != null && sensorMatch.driverVersion() != null ? sensorMatch.driverVersion() : "",
                        sensorMatch != null && sensorMatch.vbiosVersion() != null ? sensorMatch.vbiosVersion() : "",
                        sensorMatch != null && sensorMatch.pcieLinkInfo() != null ? sensorMatch.pcieLinkInfo() : "",
                        discrete
                ));
            }
            return result;
        }

        for (GraphicsCard gc : hal.getGraphicsCards()) {
            String devIdRaw = safeStr(gc.getDeviceId());
            String ven = extractHexId(devIdRaw, "VEN_");
            String dev = extractHexId(devIdRaw, "DEV_");
            if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("NVIDIA")) {
                ven = "10DE";
            } else if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("AMD")) {
                ven = "1002";
            } else if (ven == null && gc.getVendor().toUpperCase(Locale.ROOT).contains("INTEL")) {
                ven = "8086";
            }
            long vramMb = gc.getVRam() / (1024L * 1024L);
            SensorSnapshot.GpuSensor sensorMatch = matchGpuSensor(gc.getName(), dev, sensors);
            if (sensorMatch != null && sensorMatch.vramTotalMb() != null && sensorMatch.vramTotalMb() > vramMb) {
                vramMb = Math.round(sensorMatch.vramTotalMb());
            }
            result.add(new GpuInfo(
                    safeStr(gc.getName()),
                    ven,
                    dev != null ? dev : devIdRaw,
                    sensorMatch != null ? sensorMatch.subSystemId() : null,
                    vramMb,
                    safeStr(gc.getVersionInfo()),
                    sensorMatch != null ? safeStr(sensorMatch.vbiosVersion()) : "",
                    sensorMatch != null ? safeStr(sensorMatch.pcieLinkInfo()) : "",
                    isDiscreteGpu(ven, gc.getName(), vramMb)
            ));
        }
        return result;
    }

    private record DxgiAdapterInfo(String name, String vendorId, String deviceId, String subSysId, long dedicatedVramMb) {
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

    private SensorSnapshot.GpuSensor matchGpuSensor(String gpuName, String deviceId, SensorSnapshot sensors) {
        if (sensors == null || sensors.gpus() == null) {
            return null;
        }
        for (SensorSnapshot.GpuSensor gs : sensors.gpus()) {
            if (deviceId != null && gs.deviceId() != null && deviceId.equalsIgnoreCase(gs.deviceId())) {
                return gs;
            }
            if (gpuName != null && gs.name() != null) {
                String a = gpuName.toLowerCase(Locale.ROOT);
                String b = gs.name().toLowerCase(Locale.ROOT);
                if (a.contains(b) || b.contains(a)) {
                    return gs;
                }
            }
        }
        return null;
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
        if (pnp == null) {
            return null;
        }
        String upper = pnp.toUpperCase(Locale.ROOT);
        int idx = upper.indexOf(key);
        if (idx >= 0 && idx + key.length() + 4 <= upper.length()) {
            return upper.substring(idx + key.length(), idx + key.length() + 4);
        }
        return null;
    }

    private static String safeStr(String s) {
        return s == null ? "" : s.trim();
    }
}
