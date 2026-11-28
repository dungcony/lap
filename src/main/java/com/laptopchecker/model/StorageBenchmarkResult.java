package com.laptopchecker.model;

public record StorageBenchmarkResult(
        String driveLabel,
        long testSizeBytes,
        double seqWriteMbPerSec,
        double seqReadMbPerSec,
        double expectedMinReadMb,
        double expectedTypicalReadMb,
        double expectedMinWriteMb,
        double expectedTypicalWriteMb,
        String baselineName,
        DiagnosticSeverity severity,
        String summary
) {
}
