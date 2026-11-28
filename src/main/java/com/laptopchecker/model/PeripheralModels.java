package com.laptopchecker.model;

import java.util.List;

public final class PeripheralModels {
    private PeripheralModels() {
    }

    public record PnpDeviceStatus(
            String category,
            String name,
            String status,
            int errorCode,
            String driverVersion,
            DiagnosticSeverity severity
    ) {
    }

    public record WifiStatus(
            boolean adapterPresent,
            String adapterName,
            String radioType,
            String state,
            String ssid,
            Integer signalPercent,
            String rxRateMbps,
            String txRateMbps
    ) {
    }

    public record CameraDevice(
            int index,
            String name,
            int width,
            int height
    ) {
        @Override
        public String toString() {
            if (width > 0 && height > 0) {
                return name + " (" + width + "x" + height + ")";
            }
            return name;
        }
    }

    public record PeripheralScanResult(
            List<PnpDeviceStatus> devices,
            WifiStatus wifi,
            List<String> usbControllers
    ) {
    }
}
