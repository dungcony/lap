package com.laptopchecker.model;

public record BatteryInfo(
        boolean present,
        String name,
        String manufacturer,
        String chemistry,
        int designCapacityMwh,
        int fullChargeCapacityMwh,
        int remainingCapacityMwh,
        double chargePercent,
        double wearPercent,
        int cycleCount,
        int voltageMv,
        String powerState,
        DiagnosticSeverity severity,
        String verdict
) {
}
