package com.laptopchecker.model;

public record GpuInfo(
        String name,
        String vendorId,
        String deviceId,
        String subSystemId,
        long dedicatedVramMb,
        String driverVersion,
        String vbiosVersion,
        String pcieLinkInfo,
        boolean discreteGpu
) {
    public String pciIdFormatted() {
        if (vendorId == null || vendorId.isBlank() || deviceId == null || deviceId.isBlank()) {
            return (vendorId != null && !vendorId.isBlank()) ? vendorId.toUpperCase() + ":N/A" : "N/A";
        }
        return vendorId.toUpperCase() + ":" + deviceId.toUpperCase();
    }
}
