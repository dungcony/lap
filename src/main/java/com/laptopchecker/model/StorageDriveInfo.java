package com.laptopchecker.model;

import java.util.List;

public record StorageDriveInfo(
        String deviceId,
        String mountLetter,
        String model,
        String serial,
        String firmware,
        String busType,
        String protocolProfile,
        long reportedBytes,
        Boolean smartPassed,
        Integer temperatureC,
        Long powerOnHours,
        Double totalWrittenGb,
        Integer healthRemainingPct,
        Long reallocatedOrMediaErrors,
        String pcieLinkInfo,
        List<String> smartNotes,
        DiagnosticSeverity severity,
        String verdict
) {
    public double reportedGb() {
        return reportedBytes / 1_000_000_000.0;
    }

    public double reportedGiB() {
        return reportedBytes / (1024.0 * 1024.0 * 1024.0);
    }
}
