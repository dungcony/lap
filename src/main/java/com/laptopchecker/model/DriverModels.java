package com.laptopchecker.model;

import java.util.List;

public final class DriverModels {
    private DriverModels() {
    }

    public enum DriverIssueType {
        MISSING_DRIVER("Thiếu driver"),
        BROKEN_DRIVER("Driver lỗi"),
        GENERIC_OR_WRONG_DRIVER("Driver mặc định / sai chuẩn"),
        OK("Ổn định");

        private final String labelVi;

        DriverIssueType(String labelVi) {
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

    public record DriverDeviceItem(
            String name,
            String pnpClass,
            String deviceId,
            List<String> hardwareIds,
            String decodedVendorChip,
            int errorCode,
            String driverProvider,
            String driverVersion,
            String driverDate,
            String infName,
            DriverIssueType issueType,
            DiagnosticSeverity severity,
            String diagnosisDetail
    ) {
        public String primaryHardwareId() {
            if (hardwareIds != null && !hardwareIds.isEmpty()) {
                return hardwareIds.get(0);
            }
            return deviceId != null ? deviceId : "";
        }
    }

    public record CatalogDriverCandidate(
            String updateId,
            String title,
            String products,
            String classification,
            String lastUpdated,
            String version,
            String sizeText,
            long sizeBytes
    ) {
        @Override
        public String toString() {
            return String.format("%s | v%s | %s | %s (%s)",
                    title, version.isBlank() ? "?" : version,
                    products.isBlank() ? "Windows" : products,
                    lastUpdated, sizeText);
        }
    }

    public record DriverInstallResult(
            boolean success,
            boolean rebootRequired,
            String summary,
            String rawOutput
    ) {
    }
}
