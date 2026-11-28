package com.laptopchecker.service;

import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.StressModels;
import com.sun.jna.Memory;
import oshi.SystemInfo;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

public final class StressTestService {
    public static final double DEFAULT_THERMAL_CUTOFF_C = 98.0;

    private final HardwareAnalysisService analysisService = new HardwareAnalysisService();

    public StressModels.StressSummary runStressTest(
            StressModels.StressTarget target,
            int durationSec,
            double thermalCutoffC,
            CpuInfo cpuInfo,
            List<GpuInfo> gpus,
            AtomicBoolean cancelled,
            Consumer<StressModels.StressSample> onSample
    ) {
        return runStressTest(target, durationSec, thermalCutoffC, cpuInfo, gpus, false, cancelled, onSample);
    }

    public StressModels.StressSummary runStressTest(
            StressModels.StressTarget target,
            int durationSec,
            double thermalCutoffC,
            CpuInfo cpuInfo,
            List<GpuInfo> gpus,
            boolean isLaptop,
            AtomicBoolean cancelled,
            Consumer<StressModels.StressSample> onSample
    ) {
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<SensorSnapshot> latestSnapshot = new AtomicReference<>();
        List<StressModels.StressSample> samples = new CopyOnWriteArrayList<>();

        List<Thread> workers = new ArrayList<>();
        AtomicLong ramVerifiedBytes = new AtomicLong(0);
        AtomicInteger ramErrors = new AtomicInteger(0);
        Process gpuStressProc = null;
        SensorHelperService.StreamingSession sensorSession = null;

        boolean runCpu = target == StressModels.StressTarget.CPU_GPU_RAM || target == StressModels.StressTarget.CPU_RAM;
        boolean runRam = runCpu;
        boolean runGpu = target == StressModels.StressTarget.CPU_GPU_RAM || target == StressModels.StressTarget.GPU_ONLY;

        boolean abortedForSafety = false;
        String abortReason = "";
        Double maxCpuTemp = null;
        Double maxGpuCoreTemp = null;
        Double maxGpuHotspot = null;
        Double maxGpuVram = null;
        boolean cpuThrottled = false;

        try {
            sensorSession = new SensorHelperService().startStream(1000, latestSnapshot::set);

            if (runCpu) {
                int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
                for (int i = 0; i < threads; i++) {
                    Thread t = new Thread(() -> runCpuBurnLoop(running), "cpu-stress-" + i);
                    t.setDaemon(true);
                    t.start();
                    workers.add(t);
                }
            }

            if (runRam) {
                Thread ramThread = new Thread(() -> runRamPatternLoop(running, ramVerifiedBytes, ramErrors), "ram-stress");
                ramThread.setDaemon(true);
                ramThread.start();
                workers.add(ramThread);
            }

            if (runGpu && ToolLocator.isWindows()) {
                Optional<Path> gpuExe = ToolLocator.findGpuStressHelper();
                if (gpuExe.isPresent()) {
                    try {
                        gpuStressProc = new ProcessBuilder(
                                gpuExe.get().toString(),
                                "--duration",
                                String.valueOf(durationSec + 5)
                        ).start();
                    } catch (IOException ignored) {
                    }
                }
            }

            long startMs = System.currentTimeMillis();
            for (int sec = 1; sec <= durationSec; sec++) {
                if (cancelled.get() || !running.get()) {
                    break;
                }
                long nextTick = startMs + sec * 1000L;
                long sleepMs = nextTick - System.currentTimeMillis();
                if (sleepMs > 0) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (cancelled.get()) {
                    break;
                }

                SensorSnapshot snap = latestSnapshot.get();
                StressModels.StressSample sample = buildSample(sec, snap);
                samples.add(sample);
                onSample.accept(sample);

                if (sample.cpuTempC() != null) {
                    maxCpuTemp = maxCpuTemp == null ? sample.cpuTempC() : Math.max(maxCpuTemp, sample.cpuTempC());
                    if (sample.cpuTempC() >= 95.0) {
                        cpuThrottled = true;
                    }
                }
                if (sample.thermalThrottle()) {
                    cpuThrottled = true;
                }
                if (sample.gpuCoreTempC() != null) {
                    maxGpuCoreTemp = maxGpuCoreTemp == null ? sample.gpuCoreTempC() : Math.max(maxGpuCoreTemp, sample.gpuCoreTempC());
                }
                if (sample.gpuHotspotTempC() != null) {
                    maxGpuHotspot = maxGpuHotspot == null ? sample.gpuHotspotTempC() : Math.max(maxGpuHotspot, sample.gpuHotspotTempC());
                }
                if (sample.gpuVramTempC() != null) {
                    maxGpuVram = maxGpuVram == null ? sample.gpuVramTempC() : Math.max(maxGpuVram, sample.gpuVramTempC());
                }

                if (sample.cpuTempC() != null && sample.cpuTempC() >= thermalCutoffC) {
                    abortedForSafety = true;
                    abortReason = String.format(Locale.ROOT,
                            "Tự động ngắt bảo vệ nhiệt: CPU chạm %.1f°C (ngưỡng %.0f°C)!",
                            sample.cpuTempC(), thermalCutoffC);
                    break;
                }
                if (sample.gpuCoreTempC() != null && sample.gpuCoreTempC() >= thermalCutoffC) {
                    abortedForSafety = true;
                    abortReason = String.format(Locale.ROOT,
                            "Tự động ngắt bảo vệ nhiệt: GPU chạm %.1f°C (ngưỡng %.0f°C)!",
                            sample.gpuCoreTempC(), thermalCutoffC);
                    break;
                }
                if (sample.gpuHotspotTempC() != null && sample.gpuHotspotTempC() >= thermalCutoffC + 8.0) {
                    abortedForSafety = true;
                    abortReason = String.format(Locale.ROOT,
                            "Tự động ngắt bảo vệ nhiệt: GPU Hotspot chạm %.1f°C!", sample.gpuHotspotTempC());
                    break;
                }
            }
        } finally {
            running.set(false);
            if (gpuStressProc != null) {
                try {
                    gpuStressProc.getOutputStream().write("STOP\n".getBytes());
                    gpuStressProc.getOutputStream().flush();
                    gpuStressProc.getOutputStream().close();
                } catch (IOException ignored) {
                }
                if (gpuStressProc.isAlive()) {
                    gpuStressProc.destroy();
                    try {
                        if (!gpuStressProc.waitFor(1500, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                            gpuStressProc.destroyForcibly();
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        gpuStressProc.destroyForcibly();
                    }
                }
            }
            if (sensorSession != null) {
                sensorSession.close();
            }
            for (Thread w : workers) {
                try {
                    w.join(1000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        List<StressModels.StressSample> sampleList = Collections.unmodifiableList(new ArrayList<>(samples));
        StressModels.MiningRiskAssessment miningRisk = analysisService.assessMiningRisk(gpus, sampleList);
        StressModels.PsuAssessment psuAssessment = analysisService.assessPsu(cpuInfo, gpus, sampleList, isLaptop);

        return new StressModels.StressSummary(
                abortedForSafety,
                abortReason,
                sampleList.size(),
                maxCpuTemp,
                maxGpuCoreTemp,
                maxGpuHotspot,
                maxGpuVram,
                cpuThrottled,
                ramVerifiedBytes.get() / (1024L * 1024L),
                ramErrors.get(),
                sampleList,
                miningRisk,
                psuAssessment
        );
    }

    private StressModels.StressSample buildSample(int elapsedSec, SensorSnapshot snap) {
        if (snap == null) {
            return new StressModels.StressSample(
                    elapsedSec, null, null, null, null, null, null,
                    null, null, null, null, null, null, null, null, false);
        }
        SensorSnapshot.GpuSensor gpu = selectPrimaryGpuSensor(snap);
        return new StressModels.StressSample(
                elapsedSec,
                snap.cpuPackageTempC() != null ? snap.cpuPackageTempC() : snap.cpuMaxCoreTempC(),
                snap.cpuAvgClockMhz(),
                snap.cpuPackagePowerW(),
                gpu != null ? gpu.coreTempC() : null,
                gpu != null ? gpu.hotspotTempC() : null,
                gpu != null ? gpu.vramTempC() : null,
                gpu != null ? gpu.coreClockMhz() : null,
                gpu != null ? gpu.fanRpm() : null,
                gpu != null ? gpu.fanPwmPct() : null,
                gpu != null ? gpu.powerW() : null,
                gpu != null ? gpu.loadPct() : null,
                snap.volt12V(),
                snap.volt5V(),
                snap.volt33V(),
                snap.cpuThermalThrottle()
        );
    }

    private SensorSnapshot.GpuSensor selectPrimaryGpuSensor(SensorSnapshot snap) {
        if (snap.gpus() == null || snap.gpus().isEmpty()) {
            return null;
        }
        return snap.gpus().stream()
                .sorted((a, b) -> Double.compare(
                        b.vramTotalMb() != null ? b.vramTotalMb() : 0.0,
                        a.vramTotalMb() != null ? a.vramTotalMb() : 0.0))
                .findFirst()
                .orElse(snap.gpus().get(0));
    }

    private static void runCpuBurnLoop(AtomicBoolean running) {
        double acc = 1.0001;
        long bits = 0x9E3779B97F4A7C15L;
        while (running.get()) {
            for (int i = 0; i < 4096; i++) {
                acc = Math.fma(acc, 1.0000001, Math.sin(acc) * Math.cos(acc));
                bits ^= (bits << 13);
                bits ^= (bits >>> 7);
                bits ^= (bits << 17);
            }
            if (acc > 1e10 || acc < -1e10) {
                acc = 1.0001 + (bits & 0xFF);
            }
        }
        if (acc == -999999.0) {
            System.out.print(bits);
        }
    }

    private static void runRamPatternLoop(
            AtomicBoolean running,
            AtomicLong verifiedBytes,
            AtomicInteger errors
    ) {
        long availPhys = new SystemInfo().getHardware().getMemory().getAvailable();
        long targetMb = Math.max(64L, Math.min(512L, (availPhys / (1024L * 1024L)) / 4L));
        long blockBytes = targetMb * 1024L * 1024L;
        long[] patterns = { 0xAAAAAAAAAAAAAAAAL, 0x5555555555555555L, 0x0F0F0F0F0F0F0F0FL };

        try (Memory mem = new Memory(blockBytes)) {
            int patIdx = 0;
            while (running.get()) {
                long pat = patterns[patIdx % patterns.length];
                for (long off = 0; off < blockBytes && running.get(); off += 8) {
                    mem.setLong(off, pat ^ off);
                }
                for (long off = 0; off < blockBytes && running.get(); off += 8) {
                    if (mem.getLong(off) != (pat ^ off)) {
                        errors.incrementAndGet();
                    }
                }
                verifiedBytes.addAndGet(blockBytes);
                patIdx++;
            }
        } catch (Throwable ignored) {
        }
    }
}
