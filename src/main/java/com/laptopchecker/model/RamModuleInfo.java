package com.laptopchecker.model;

public record RamModuleInfo(
        String slot,
        String manufacturer,
        String partNumber,
        String serialNumber,
        long capacityBytes,
        String memoryType,
        int ratedSpeedMhz,
        int configuredSpeedMhz
) {
    public double capacityGb() {
        return capacityBytes / (1024.0 * 1024.0 * 1024.0);
    }
}
