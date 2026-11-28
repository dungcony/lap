package com.laptopchecker.model;

public record SystemOverview(
        DeviceType deviceType,
        String manufacturer,
        String model,
        String sku,
        String serialNumber,
        String motherboardManufacturer,
        String motherboardModel,
        String biosVersion,
        String biosDate,
        String osName,
        String osBuild,
        long uptimeSeconds,
        boolean runningAsAdmin
) {
    public enum DeviceType {
        LAPTOP("Laptop"),
        DESKTOP("PC Desktop"),
        UNKNOWN("Chưa rõ");

        private final String labelVi;

        DeviceType(String labelVi) {
            this.labelVi = labelVi;
        }

        public String labelVi() {
            return labelVi;
        }
    }
}
