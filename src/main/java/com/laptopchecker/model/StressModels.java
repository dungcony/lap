package com.laptopchecker.model;

import java.util.List;

public final class StressModels {
    private StressModels() {
    }

    public enum StressTarget {
        CPU_GPU_RAM("CPU + GPU + RAM (Toàn hệ thống)"),
        CPU_RAM("CPU + RAM"),
        GPU_ONLY("Chỉ GPU & VRAM");

        private final String labelVi;

        StressTarget(String labelVi) {
            this.labelVi = labelVi;
        }

        public String labelVi() {
            return labelVi;
        }

        @Override
        public String toString() {
            return labelVi;
        }
    }

    public record StressSample(
            int elapsedSec,
            Double cpuTempC,
            Double cpuClockMhz,
            Double cpuPowerW,
            Double gpuCoreTempC,
            Double gpuHotspotTempC,
            Double gpuVramTempC,
            Double gpuCoreClockMhz,
            Double gpuFanRpm,
            Double gpuFanPwmPct,
            Double gpuPowerW,
            Double gpuLoadPct,
            Double volt12V,
            Double volt5V,
            Double volt33V,
            boolean thermalThrottle
    ) {
    }

    public record MiningRiskAssessment(
            String gpuName,
            int riskScore,
            DiagnosticSeverity severity,
            String riskLevelVi,
            List<String> indicators
    ) {
    }

    public record PsuAssessment(
            int estimatedPeakSystemWatts,
            int recommendedPsuWatts,
            Double minVolt12V,
            Double maxVolt12V,
            Double minVolt5V,
            Double minVolt33V,
            DiagnosticSeverity severity,
            String summary,
            List<String> notes
    ) {
    }

    public record StressSummary(
            boolean abortedForSafety,
            String abortReason,
            int durationSec,
            Double maxCpuTempC,
            Double maxGpuCoreTempC,
            Double maxGpuHotspotTempC,
            Double maxGpuVramTempC,
            boolean cpuThrottled,
            long ramVerifiedMb,
            int ramErrors,
            List<StressSample> samples,
            MiningRiskAssessment miningRisk,
            PsuAssessment psuAssessment
    ) {
    }
}
