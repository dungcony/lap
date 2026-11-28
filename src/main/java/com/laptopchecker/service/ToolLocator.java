package com.laptopchecker.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Optional;

public final class ToolLocator {
    private ToolLocator() {
    }

    public static Optional<Path> findTool(String... relativeCandidates) {
        String propDir = System.getProperty("app.tools.dir");
        List<Path> baseDirs = propDir != null && !propDir.isBlank()
                ? List.of(Paths.get(propDir), Paths.get("tools"), Paths.get("."))
                : List.of(Paths.get("tools"), Paths.get("."));

        for (Path base : baseDirs) {
            for (String rel : relativeCandidates) {
                Path candidate = base.resolve(rel).toAbsolutePath().normalize();
                if (Files.isRegularFile(candidate)) {
                    return Optional.of(candidate);
                }
            }
        }
        return Optional.empty();
    }

    public static Optional<Path> findSmartctl() {
        return findTool("smartctl.exe", "smartmontools/smartctl.exe");
    }

    public static Optional<Path> findSensorHelper() {
        return findTool("sensor-helper/HardwareSensorHelper.exe", "HardwareSensorHelper.exe");
    }

    public static Optional<Path> findGpuStressHelper() {
        return findTool("GpuStressHelper.exe", "gpu-stress/GpuStressHelper.exe");
    }

    public static Optional<Path> findCameraHelper() {
        return findTool("CameraHelper.exe", "camera-helper/CameraHelper.exe");
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }
}
