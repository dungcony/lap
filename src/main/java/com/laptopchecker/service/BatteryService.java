package com.laptopchecker.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import oshi.SystemInfo;
import oshi.hardware.PowerSource;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

public final class BatteryService {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public BatteryInfo inspectBattery() {
        if (ToolLocator.isWindows()) {
            BatteryInfo wmiInfo = queryWindowsBattery();
            if (wmiInfo != null) {
                return wmiInfo;
            }
        }

        List<PowerSource> sources = new SystemInfo().getHardware().getPowerSources();
        if (sources.isEmpty()) {
            return noBattery();
        }
        PowerSource ps = sources.get(0);
        int design = ps.getDesignCapacity();
        int full = ps.getMaxCapacity();
        int current = ps.getCurrentCapacity();
        int cycles = ps.getCycleCount();
        int voltageMv = ps.getVoltage() > 0 ? (int) Math.round(ps.getVoltage() * 1000.0) : 0;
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

    private BatteryInfo queryWindowsBattery() {
        String ps = """
                $bat = Get-CimInstance Win32_Battery -ErrorAction SilentlyContinue | Select-Object -First 1
                if (-not $bat) { '{"present":false}'; exit 0 }
                $static = Get-CimInstance -Namespace root\\wmi -ClassName BatteryStaticData -ErrorAction SilentlyContinue | Select-Object -First 1
                $full = Get-CimInstance -Namespace root\\wmi -ClassName BatteryFullChargedCapacity -ErrorAction SilentlyContinue | Select-Object -First 1
                $cyc = Get-CimInstance -Namespace root\\wmi -ClassName BatteryCycleCount -ErrorAction SilentlyContinue | Select-Object -First 1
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
