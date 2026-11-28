package com.laptopchecker.model;

public record CpuInfo(
        String name,
        String vendor,
        String identifier,
        int physicalCores,
        int logicalCores,
        long baseClockMhz,
        long maxClockMhz
) {
}
