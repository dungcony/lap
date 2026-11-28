package com.laptopchecker.model;

import java.util.List;

public record SensorSnapshot(
        long timestampMs,
        Double cpuPackageTempC,
        Double cpuMaxCoreTempC,
        List<Double> cpuCoreTempsC,
        Double cpuAvgClockMhz,
        Double cpuMaxClockMhz,
        Double cpuPackagePowerW,
        Double cpuLoadPct,
        boolean cpuThermalThrottle,
        List<GpuSensor> gpus,
        Double vcoreV,
        Double volt12V,
        Double volt5V,
        Double volt33V,
        List<Double> motherboardFansRpm,
        List<StorageSensor> storages,
        List<String> warnings
) {
    public record GpuSensor(
            String name,
            String vendorId,
            String deviceId,
            String subSystemId,
            String vbiosVersion,
            String driverVersion,
            String pcieLinkInfo,
            Double coreTempC,
            Double hotspotTempC,
            Double vramTempC,
            Double coreClockMhz,
            Double memoryClockMhz,
            Double loadPct,
            Double powerW,
            Double fanRpm,
            Double fanPwmPct,
            Double vramUsedMb,
            Double vramTotalMb
    ) {
    }

    public record StorageSensor(
            String name,
            Double tempC,
            Double remainingLifePct,
            Double totalWrittenGb
    ) {
    }
}
