package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.db.SpecDatabase;
import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.SystemOverview;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import oshi.SystemInfo;
import oshi.hardware.PowerSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

public final class BatteryService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record BatteryReportData(
            String id,
            String manufacturer,
            String chemistry,
            int designCapacityMwh,
            int fullChargeCapacityMwh,
            int cycleCount
    ) {
    }

    public record EstimatedWearRange(
            String modelName,
            int expectedWhMin,
            int expectedWhMax,
            double minWearPct,
            double maxWearPct
    ) {
    }

    public BatteryInfo inspectBattery() {
        BatteryInfo info = null;
        if (ToolLocator.isWindows()) {
            info = queryWindowsBattery();
        }

        if (info == null) {
            info = readOshiBattery();
        } else if (info.present() && needsCapacityFallback(info)) {
            BatteryInfo oshiInfo = readOshiBattery();
            if (oshiInfo != null && oshiInfo.present()) {
                info = mergeMissingBatteryFields(info, oshiInfo);
            }
        }

        if (info == null) {
            return noBattery();
        }

        if (ToolLocator.isWindows() && info.present() && needsCapacityFallback(info)) {
            BatteryReportData report = queryPowercfgBatteryReport(info.name());
            if (report != null) {
                info = mergeReportData(info, report);
            }
        }
        return info;
    }

    private static boolean needsCapacityFallback(BatteryInfo info) {
        return info.designCapacityMwh() <= 0 || info.fullChargeCapacityMwh() <= 0 || info.cycleCount() < 0;
    }

    private BatteryInfo readOshiBattery() {
        List<PowerSource> sources = new SystemInfo().getHardware().getPowerSources();
        if (sources.isEmpty()) {
            return null;
        }
        PowerSource ps = sources.get(0);
        for (PowerSource candidate : sources) {
            if (candidate.getDesignCapacity() > 0 || candidate.getMaxCapacity() > 0) {
                ps = candidate;
                break;
            }
        }

        int voltageMv = ps.getVoltage() > 0 ? (int) Math.round(ps.getVoltage() * 1000.0) : 0;
        int design = toMwh(ps.getDesignCapacity(), ps.getCapacityUnits(), ps.getVoltage());
        int full = toMwh(ps.getMaxCapacity(), ps.getCapacityUnits(), ps.getVoltage());
        int current = toMwh(ps.getCurrentCapacity(), ps.getCapacityUnits(), ps.getVoltage());
        int cycles = ps.getCycleCount();
        double chargePct = ps.getRemainingCapacityPercent() * 100.0;
        String state = ps.isCharging() ? "Đang sạc" : (ps.isDischarging() ? "Đang dùng pin" : "Đã cắm nguồn");

        return buildEvaluatedBattery(
                safe(ps.getName()),
                safe(ps.getManufacturer()),
                safe(ps.getChemistry()),
                design,
                full,
                current,
                chargePct,
                cycles,
                voltageMv,
                state
        );
    }

    private static int toMwh(int rawValue, PowerSource.CapacityUnits units, double voltageVolts) {
        if (rawValue <= 0 || units == PowerSource.CapacityUnits.RELATIVE) {
            return 0;
        }
        if (units == PowerSource.CapacityUnits.MAH) {
            return voltageVolts > 0 ? (int) Math.round(rawValue * voltageVolts) : 0;
        }
        return rawValue;
    }

    public static BatteryInfo mergeMissingBatteryFields(BatteryInfo primary, BatteryInfo fallback) {
        if (primary == null) {
            return fallback;
        }
        if (fallback == null || !fallback.present()) {
            return primary;
        }
        int design = primary.designCapacityMwh() > 0 ? primary.designCapacityMwh() : fallback.designCapacityMwh();
        int full = primary.fullChargeCapacityMwh() > 0 ? primary.fullChargeCapacityMwh() : fallback.fullChargeCapacityMwh();
        int remaining = primary.remainingCapacityMwh() > 0 ? primary.remainingCapacityMwh() : fallback.remainingCapacityMwh();
        int cycles = primary.cycleCount() >= 0 ? primary.cycleCount() : fallback.cycleCount();
        int voltage = primary.voltageMv() > 0 ? primary.voltageMv() : fallback.voltageMv();
        String name = !primary.name().isBlank() ? primary.name() : fallback.name();
        String mfg = !primary.manufacturer().isBlank() ? primary.manufacturer() : fallback.manufacturer();
        String chem = !primary.chemistry().isBlank() ? primary.chemistry() : fallback.chemistry();
        double chargePct = primary.chargePercent() > 0 ? primary.chargePercent() : fallback.chargePercent();
        String state = !"Không rõ".equals(primary.powerState()) ? primary.powerState() : fallback.powerState();

        return buildEvaluatedBattery(name, mfg, chem, design, full, remaining, chargePct, cycles, voltage, state);
    }

    private static BatteryInfo mergeReportData(BatteryInfo info, BatteryReportData report) {
        int design = info.designCapacityMwh() > 0 ? info.designCapacityMwh() : report.designCapacityMwh();
        int full = info.fullChargeCapacityMwh() > 0 ? info.fullChargeCapacityMwh() : report.fullChargeCapacityMwh();
        int cycles = info.cycleCount() >= 0 ? info.cycleCount() : report.cycleCount();
        String mfg = !info.manufacturer().isBlank() ? info.manufacturer() : report.manufacturer();
        String chem = !info.chemistry().isBlank() ? info.chemistry() : mapChemistry(report.chemistry());

        return buildEvaluatedBattery(
                info.name(), mfg, chem, design, full,
                info.remainingCapacityMwh(), info.chargePercent(), cycles, info.voltageMv(), info.powerState());
    }

    private BatteryReportData queryPowercfgBatteryReport(String preferredName) {
        Path tmpFile = null;
        try {
            tmpFile = Files.createTempFile("lchk_bat_", ".xml");
            ProcessRunner.CommandResult res = ProcessRunner.run(
                    List.of("powercfg", "/batteryreport", "/xml", "/output", tmpFile.toAbsolutePath().toString()),
                    Duration.ofSeconds(10)
            );
            if (!res.isSuccess() || !Files.exists(tmpFile)) {
                return null;
            }
            String xml = Files.readString(tmpFile, StandardCharsets.UTF_8);
            return parseBatteryReportXml(xml, preferredName);
        } catch (Exception ignored) {
            return null;
        } finally {
            if (tmpFile != null) {
                try {
                    Files.deleteIfExists(tmpFile);
                } catch (IOException ignored) {
                }
            }
        }
    }

    public static BatteryReportData parseBatteryReportXml(String xml, String preferredName) {
        if (xml == null || xml.isBlank()) {
            return null;
        }
        try {
            DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
            dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            dbf.setNamespaceAware(false);
            Document doc = dbf.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));

            NodeList nodes = doc.getElementsByTagName("Battery");
            BatteryReportData best = null;
            String preferredLower = preferredName == null ? "" : preferredName.trim().toLowerCase(Locale.ROOT);
            for (int i = 0; i < nodes.getLength(); i++) {
                if (!(nodes.item(i) instanceof Element el)) {
                    continue;
                }
                String id = xmlTag(el, "Id");
                String mfg = xmlTag(el, "Manufacturer");
                String chem = xmlTag(el, "Chemistry");
                int design = parseIntSafe(xmlTag(el, "DesignCapacity"), 0);
                int full = parseIntSafe(xmlTag(el, "FullChargeCapacity"), 0);
                int cycles = parseIntSafe(xmlTag(el, "CycleCount"), -1);
                BatteryReportData candidate = new BatteryReportData(id, mfg, chem, design, full, cycles);

                if (best == null) {
                    best = candidate;
                } else {
                    boolean matchesName = !preferredLower.isBlank() && id.toLowerCase(Locale.ROOT).contains(preferredLower);
                    boolean betterData = candidate.designCapacityMwh() > 0 && best.designCapacityMwh() <= 0;
                    if (matchesName || betterData) {
                        best = candidate;
                    }
                }
            }
            return best;
        } catch (Exception ex) {
            return null;
        }
    }

    public static Optional<EstimatedWearRange> estimateWearRangeFromModel(BatteryInfo battery, SystemOverview overview) {
        if (battery == null || !battery.present() || battery.fullChargeCapacityMwh() <= 0 || overview == null) {
            return Optional.empty();
        }
        Optional<SpecDatabase.LaptopSpecEntry> matchOpt = SpecDatabase.getInstance()
                .findLaptopSpec(overview.manufacturer(), overview.model(), overview.sku());
        if (matchOpt.isEmpty()) {
            return Optional.empty();
        }
        SpecDatabase.LaptopSpecEntry spec = matchOpt.get();
        int minWh = spec.expectedBatteryWhMin();
        int maxWh = spec.expectedBatteryWhMax();
        if (minWh <= 0 || maxWh < minWh) {
            return Optional.empty();
        }
        double fullWh = battery.fullChargeCapacityMwh() / 1000.0;
        double minWear = clampPct((1.0 - (fullWh / minWh)) * 100.0);
        double maxWear = clampPct((1.0 - (fullWh / maxWh)) * 100.0);
        return Optional.of(new EstimatedWearRange(
                spec.modelName(), minWh, maxWh, Math.min(minWear, maxWear), Math.max(minWear, maxWear)));
    }

    private static double clampPct(double val) {
        double clamped = Math.max(0.0, Math.min(100.0, val));
        return Math.round(clamped * 10.0) / 10.0;
    }

    private static String xmlTag(Element parent, String tag) {
        NodeList list = parent.getElementsByTagName(tag);
        if (list.getLength() == 0 || list.item(0) == null) {
            return "";
        }
        return safe(list.item(0).getTextContent());
    }

    private static int parseIntSafe(String text, int fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.replaceAll("[^0-9-]", ""));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private BatteryInfo queryWindowsBattery() {
        String ps = """
                $bat = Get-CimInstance Win32_Battery -ErrorAction SilentlyContinue | Select-Object -First 1
                if (-not $bat) { '{"present":false}'; exit 0 }
                $staticList = @(Get-CimInstance -Namespace root\\wmi -ClassName BatteryStaticData -ErrorAction SilentlyContinue)
                $static = $staticList | Where-Object { $_.DesignedCapacity -gt 0 } | Select-Object -First 1
                if (-not $static) { $static = $staticList | Select-Object -First 1 }
                $fullList = @(Get-CimInstance -Namespace root\\wmi -ClassName BatteryFullChargedCapacity -ErrorAction SilentlyContinue)
                $full = $fullList | Where-Object { $_.FullChargedCapacity -gt 0 } | Select-Object -First 1
                if (-not $full) { $full = $fullList | Select-Object -First 1 }
                $cycList = @(Get-CimInstance -Namespace root\\wmi -ClassName BatteryCycleCount -ErrorAction SilentlyContinue)
                $cyc = $cycList | Where-Object { $_.CycleCount -gt 0 } | Select-Object -First 1
                if (-not $cyc) { $cyc = $cycList | Select-Object -First 1 }
                $status = Get-CimInstance -Namespace root\\wmi -ClassName BatteryStatus -ErrorAction SilentlyContinue | Select-Object -First 1
                [PSCustomObject]@{
                  present = $true
                  name = $bat.Name
                  manufacturer = if ($static) { $static.ManufactureName } else { '' }
                  chemistry = [string]$bat.Chemistry
                  designMwh = if ($static -and [int]$static.DesignedCapacity -gt 0) { [int]$static.DesignedCapacity } elseif ($bat.DesignCapacity) { [int]$bat.DesignCapacity } else { 0 }
                  fullMwh = if ($full -and [int]$full.FullChargedCapacity -gt 0) { [int]$full.FullChargedCapacity } elseif ($bat.FullChargeCapacity) { [int]$bat.FullChargeCapacity } else { 0 }
                  remainingMwh = if ($status) { [int]$status.RemainingCapacity } else { 0 }
                  chargePct = [double]$bat.EstimatedChargeRemaining
                  cycleCount = if ($cyc) { [int]$cyc.CycleCount } else { -1 }
                  voltageMv = if ($status -and $status.Voltage -gt 0) { [int]$status.Voltage } else { [int]$bat.DesignVoltage }
                  charging = if ($status) { [bool]$status.Charging } else { $false }
                  discharging = if ($status) { [bool]$status.Discharging } else { $false }
                  powerOnline = if ($status) { [bool]$status.PowerOnline } else { $false }
                } | ConvertTo-Json -Compress
                """;
        ProcessRunner.CommandResult res = ProcessRunner.runPowerShell(ps, Duration.ofSeconds(8));
        if (!res.isSuccess() || res.stdout().isBlank()) {
            return null;
        }
        return parseWindowsBatteryJson(res.stdout());
    }

    public static BatteryInfo parseWindowsBatteryJson(String json) {
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.path("present").asBoolean(false)) {
                return noBattery();
            }
            String state = root.path("charging").asBoolean(false) ? "Đang sạc"
                    : (root.path("discharging").asBoolean(false) ? "Đang xả pin"
                    : (root.path("powerOnline").asBoolean(false) ? "Cắm nguồn AC (Không sạc)" : "Không rõ"));
            return buildEvaluatedBattery(
                    root.path("name").asText("").trim(),
                    root.path("manufacturer").asText("").trim(),
                    mapChemistry(root.path("chemistry").asText("")),
                    root.path("designMwh").asInt(0),
                    root.path("fullMwh").asInt(0),
                    root.path("remainingMwh").asInt(0),
                    root.path("chargePct").asDouble(0.0),
                    root.path("cycleCount").asInt(-1),
                    root.path("voltageMv").asInt(0),
                    state
            );
        } catch (Exception ex) {
            return null;
        }
    }

    public static BatteryInfo buildEvaluatedBattery(
            String name,
            String manufacturer,
            String chemistry,
            int designMwh,
            int fullMwh,
            int remainingMwh,
            double chargePct,
            int cycleCount,
            int voltageMv,
            String powerState
    ) {
        double wearPct = -1.0;
        if (designMwh > 0 && fullMwh > 0) {
            wearPct = Math.max(0.0, Math.min(100.0, (1.0 - ((double) fullMwh / designMwh)) * 100.0));
            wearPct = Math.round(wearPct * 10.0) / 10.0;
        }

        DiagnosticSeverity severity;
        String verdict;
        if (designMwh <= 0 || fullMwh <= 0) {
            severity = DiagnosticSeverity.WARN;
            verdict = cycleCount >= 500
                    ? String.format(Locale.ROOT,
                    "Không đọc được dung lượng thiết kế pin (WMI báo 0), nhưng đã sạc %d lần — pin đã hao mòn nhiều, nên test thực tế thời lượng.", cycleCount)
                    : "Không đọc được đầy đủ thông số dung lượng pin (có thể mạch pin bị khóa hoặc pin thay thế không chuẩn).";
        } else if (wearPct >= 40.0) {
            severity = DiagnosticSeverity.FAIL;
            verdict = String.format(Locale.ROOT, "Pin chai nặng (%.1f%%) — nên thương lượng giảm giá hoặc thay pin mới.", wearPct);
        } else if (wearPct >= 20.0 || cycleCount >= 500) {
            severity = DiagnosticSeverity.WARN;
            verdict = String.format(Locale.ROOT, "Pin đã hao mòn mức trung bình (chai %.1f%%, %s lần sạc).",
                    wearPct, cycleCount >= 0 ? String.valueOf(cycleCount) : "chưa rõ");
        } else {
            severity = DiagnosticSeverity.PASS;
            verdict = String.format(Locale.ROOT, "Pin còn tốt (chai %.1f%%, dung lượng thực %d / %d mWh).",
                    wearPct, fullMwh, designMwh);
        }

        return new BatteryInfo(
                true,
                name.isBlank() ? "Pin hệ thống" : name,
                manufacturer,
                chemistry,
                designMwh,
                fullMwh,
                remainingMwh,
                Math.round(chargePct * 10.0) / 10.0,
                wearPct,
                cycleCount,
                voltageMv,
                powerState,
                severity,
                verdict
        );
    }

    private static BatteryInfo noBattery() {
        return new BatteryInfo(
                false,
                "Không có pin",
                "",
                "",
                0, 0, 0, 0.0, 0.0, -1, 0,
                "PC Desktop / Không lắp pin",
                DiagnosticSeverity.INFO,
                "Hệ thống không có pin (PC Desktop hoặc laptop đã tháo pin)."
        );
    }

    private static String mapChemistry(String code) {
        return switch (code.trim()) {
            case "3" -> "Lead Acid";
            case "4" -> "Nickel Cadmium";
            case "5" -> "Nickel Metal Hydride";
            case "6" -> "Lithium-ion (Li-Ion)";
            case "7" -> "Zinc Air";
            case "8" -> "Lithium Polymer (Li-Po)";
            default -> code.isBlank() ? "Li-Ion / Li-Po" : code;
        };
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
