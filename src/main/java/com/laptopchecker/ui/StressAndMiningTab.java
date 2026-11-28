package com.laptopchecker.ui;

import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.StressModels;
import com.laptopchecker.service.HardwareAnalysisService;
import com.laptopchecker.service.SensorHelperService;
import com.laptopchecker.service.StressTestService;
import com.laptopchecker.service.SystemInfoService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class StressAndMiningTab extends JPanel {
    private final StressTestService stressService = new StressTestService();
    private final SystemInfoService systemInfoService = new SystemInfoService();
    private final HardwareAnalysisService analysisService = new HardwareAnalysisService();

    private final JComboBox<StressModels.StressTarget> targetCombo = new JComboBox<>(StressModels.StressTarget.values());
    private final JComboBox<DurationItem> durationCombo = new JComboBox<>(new DurationItem[]{
            new DurationItem("30 giây", 30),
            new DurationItem("60 giây (Mặc định)", 60),
            new DurationItem("120 giây (Đầy đủ)", 120),
            new DurationItem("3 phút", 180),
            new DurationItem("5 phút", 300)
    });
    private final JSpinner cutoffSpinner = new JSpinner(new SpinnerNumberModel(98, 85, 100, 1));
    private final JButton startButton = new JButton("Bắt đầu Stress Test");
    private final JButton stopButton = new JButton("Dừng ngay");
    private final JButton refreshSensorsButton = new JButton("Đọc cảm biến Idle");
    private final JProgressBar progressBar = new JProgressBar(0, 100);

    private final JLabel cpuLiveLabel = new JLabel("CPU: -- °C | -- MHz | -- W");
    private final JLabel gpuLiveLabel = new JLabel("GPU: Core -- °C | Hotspot -- °C | VRAM -- °C | Quạt -- RPM (--%)");
    private final JLabel psuLiveLabel = new JLabel("Nguồn (Rail): +12V: -- | +5V: -- | +3.3V: -- | Throttle: --");

    private final TemperatureChartPanel chartPanel = new TemperatureChartPanel();
    private final JTextArea miningArea = new JTextArea(7, 45);
    private final JTextArea psuAndSpecArea = new JTextArea(7, 45);

    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private volatile boolean isRunning = false;
    private SystemInfoService.HardwareSnapshotBundle cachedBundle;

    public StressAndMiningTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel controlBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        durationCombo.setSelectedIndex(1);
        startButton.setFont(UiTheme.boldFont(startButton));
        stopButton.setEnabled(false);
        startButton.addActionListener(e -> startStress());
        stopButton.addActionListener(e -> cancelled.set(true));
        refreshSensorsButton.addActionListener(e -> refreshIdleSnapshot());

        progressBar.setStringPainted(true);
        progressBar.setString("Sẵn sàng");

        controlBar.add(new JLabel("Bài test:"));
        controlBar.add(targetCombo);
        controlBar.add(new JLabel("Thời gian:"));
        controlBar.add(durationCombo);
        controlBar.add(new JLabel("Ngắt an toàn (°C):"));
        controlBar.add(cutoffSpinner);
        controlBar.add(startButton);
        controlBar.add(stopButton);
        controlBar.add(refreshSensorsButton);
        controlBar.add(progressBar);
        add(controlBar, BorderLayout.NORTH);

        JPanel centerPanel = new JPanel(new BorderLayout(8, 8));
        JPanel telemetryStrip = new JPanel(new GridLayout(3, 1, 4, 4));
        telemetryStrip.setBorder(BorderFactory.createTitledBorder("Thông số cảm biến thời gian thực"));
        Font mono = new Font(Font.SANS_SERIF, Font.BOLD, 13);
        cpuLiveLabel.setFont(mono);
        gpuLiveLabel.setFont(mono);
        psuLiveLabel.setFont(mono);
        telemetryStrip.add(cpuLiveLabel);
        telemetryStrip.add(gpuLiveLabel);
        telemetryStrip.add(psuLiveLabel);
        centerPanel.add(telemetryStrip, BorderLayout.NORTH);

        JPanel chartContainer = new JPanel(new BorderLayout());
        chartContainer.setBorder(BorderFactory.createTitledBorder("Biểu đồ nhiệt độ CPU / GPU Core / Hotspot / VRAM"));
        chartContainer.add(chartPanel, BorderLayout.CENTER);
        centerPanel.add(chartContainer, BorderLayout.CENTER);
        add(centerPanel, BorderLayout.CENTER);

        miningArea.setEditable(false);
        miningArea.setLineWrap(true);
        miningArea.setWrapStyleWord(true);
        psuAndSpecArea.setEditable(false);
        psuAndSpecArea.setLineWrap(true);
        psuAndSpecArea.setWrapStyleWord(true);

        JScrollPane leftScroll = new JScrollPane(miningArea);
        leftScroll.setBorder(BorderFactory.createTitledBorder("Đánh giá rủi ro Card từng đào coin"));
        JScrollPane rightScroll = new JScrollPane(psuAndSpecArea);
        rightScroll.setBorder(BorderFactory.createTitledBorder("Đánh giá Nguồn (PSU), Throttling & GPU Fake"));

        JSplitPane bottomSplit = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftScroll, rightScroll);
        bottomSplit.setResizeWeight(0.5);
        add(bottomSplit, BorderLayout.SOUTH);
    }

    public void updateCachedSystemBundle(SystemInfoService.HardwareSnapshotBundle bundle) {
        this.cachedBundle = bundle;
        if (bundle != null && bundle.sensors() != null) {
            updateIdleDisplay(bundle.sensors(), bundle.gpus());
        }
    }

    public void stopIfRunning() {
        cancelled.set(true);
    }

    private void refreshIdleSnapshot() {
        refreshSensorsButton.setEnabled(false);
        new SwingWorker<SystemInfoService.HardwareSnapshotBundle, Void>() {
            @Override
            protected SystemInfoService.HardwareSnapshotBundle doInBackground() {
                SensorSnapshot snap = new SensorHelperService().readOnce();
                return systemInfoService.collectAll(snap);
            }

            @Override
            protected void done() {
                refreshSensorsButton.setEnabled(true);
                try {
                    cachedBundle = get();
                    updateIdleDisplay(cachedBundle.sensors(), cachedBundle.gpus());
                } catch (Exception ex) {
                    psuAndSpecArea.setText("Lỗi đọc cảm biến: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void updateIdleDisplay(SensorSnapshot snap, List<GpuInfo> gpus) {
        if (snap != null) {
            Double cpuT = snap.cpuPackageTempC() != null ? snap.cpuPackageTempC() : snap.cpuMaxCoreTempC();
            cpuLiveLabel.setText(String.format(Locale.ROOT, "CPU (Idle): %s | %s | %s",
                    fmt(cpuT, "°C"), fmt(snap.cpuAvgClockMhz(), "MHz"), fmt(snap.cpuPackagePowerW(), "W")));

            SensorSnapshot.GpuSensor g = (snap.gpus() != null && !snap.gpus().isEmpty()) ? snap.gpus().get(0) : null;
            if (g != null) {
                gpuLiveLabel.setText(String.format(Locale.ROOT,
                        "GPU (%s): Core %s | Hotspot %s | VRAM %s | Quạt %s (%s)",
                        g.name(), fmt(g.coreTempC(), "°C"), fmt(g.hotspotTempC(), "°C"),
                        fmt(g.vramTempC(), "°C"), fmt(g.fanRpm(), "RPM"), fmt(g.fanPwmPct(), "%")));
            }
            psuLiveLabel.setText(String.format(Locale.ROOT,
                    "Nguồn (Rail): +12V: %s | +5V: %s | +3.3V: %s",
                    fmt(snap.volt12V(), "V"), fmt(snap.volt5V(), "V"), fmt(snap.volt33V(), "V")));
        }

        if (gpus != null) {
            boolean isLaptop = cachedBundle != null && cachedBundle.overview() != null
                    && cachedBundle.overview().deviceType() == com.laptopchecker.model.SystemOverview.DeviceType.LAPTOP;
            StringBuilder sb = new StringBuilder();
            if (snap != null && snap.warnings() != null && !snap.warnings().isEmpty()) {
                for (String w : snap.warnings()) {
                    sb.append("[THÔNG TIN] Cảm biến: ").append(w).append("\n\n");
                }
            }
            analysisService.analyzeGpuFakeAndSpecs(gpus, isLaptop).forEach(f ->
                    sb.append("[").append(f.severity().labelVi()).append("] ")
                            .append(f.title()).append("\n  ").append(f.detail()).append("\n\n"));
            psuAndSpecArea.setText(sb.toString());
        }
    }

    private void startStress() {
        if (isRunning) {
            return;
        }
        StressModels.StressTarget target = (StressModels.StressTarget) targetCombo.getSelectedItem();
        DurationItem dur = (DurationItem) durationCombo.getSelectedItem();
        if (target == null || dur == null) {
            return;
        }
        double cutoff = ((Number) cutoffSpinner.getValue()).doubleValue();

        cancelled.set(false);
        isRunning = true;
        startButton.setEnabled(false);
        refreshSensorsButton.setEnabled(false);
        stopButton.setEnabled(true);
        chartPanel.reset(cutoff);
        progressBar.setValue(0);
        progressBar.setString("Đang chuẩn bị stress test...");
        miningArea.setText("Đang chạy stress test để thu thập dữ liệu nhiệt độ & quạt GPU...\n");

        new SwingWorker<StressModels.StressSummary, Void>() {
            @Override
            protected StressModels.StressSummary doInBackground() {
                SystemInfoService.HardwareSnapshotBundle bundle = cachedBundle;
                if (bundle == null) {
                    bundle = systemInfoService.collectAll(null);
                    cachedBundle = bundle;
                }
                CpuInfo cpu = bundle.cpu();
                List<GpuInfo> gpus = bundle.gpus();
                boolean isLaptop = bundle.overview() != null
                        && bundle.overview().deviceType() == com.laptopchecker.model.SystemOverview.DeviceType.LAPTOP;

                return stressService.runStressTest(
                        target,
                        dur.seconds(),
                        cutoff,
                        cpu,
                        gpus,
                        isLaptop,
                        cancelled,
                        sample -> SwingUtilities.invokeLater(() -> {
                            chartPanel.addSample(sample);
                            int pct = (int) Math.min(100, Math.round(sample.elapsedSec() * 100.0 / dur.seconds()));
                            progressBar.setValue(pct);
                            progressBar.setString(sample.elapsedSec() + "s / " + dur.seconds() + "s");
                            renderSample(sample);
                        })
                );
            }

            @Override
            protected void done() {
                isRunning = false;
                startButton.setEnabled(true);
                refreshSensorsButton.setEnabled(true);
                stopButton.setEnabled(false);

                try {
                    StressModels.StressSummary summary = get();
                    if (summary.abortedForSafety()) {
                        progressBar.setString("ĐÃ NGẮT BẢO VỆ NHIỆT!");
                    } else if (cancelled.get()) {
                        progressBar.setString("Đã dừng theo yêu cầu");
                    } else {
                        progressBar.setValue(100);
                        progressBar.setString("Hoàn tất Stress Test");
                    }
                    renderSummary(summary);
                } catch (Exception ex) {
                    progressBar.setString("Lỗi Stress Test");
                    psuAndSpecArea.setText("Lỗi chạy stress test: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void renderSample(StressModels.StressSample s) {
        cpuLiveLabel.setText(String.format(Locale.ROOT,
                "CPU (%ds): %s | Clock %s | Power %s | Throttle: %s",
                s.elapsedSec(), fmt(s.cpuTempC(), "°C"), fmt(s.cpuClockMhz(), "MHz"),
                fmt(s.cpuPowerW(), "W"), s.thermalThrottle() ? "CÓ (QUÁ NHIỆT)" : "Không"));

        gpuLiveLabel.setText(String.format(Locale.ROOT,
                "GPU: Load %s | Core %s | Hotspot %s | VRAM %s | Clock %s | Quạt %s (%s)",
                fmt(s.gpuLoadPct(), "%"), fmt(s.gpuCoreTempC(), "°C"), fmt(s.gpuHotspotTempC(), "°C"),
                fmt(s.gpuVramTempC(), "°C"), fmt(s.gpuCoreClockMhz(), "MHz"),
                fmt(s.gpuFanRpm(), "RPM"), fmt(s.gpuFanPwmPct(), "%")));

        psuLiveLabel.setText(String.format(Locale.ROOT,
                "Nguồn (Rail): +12V: %s | +5V: %s | +3.3V: %s | GPU Power: %s",
                fmt(s.volt12V(), "V"), fmt(s.volt5V(), "V"), fmt(s.volt33V(), "V"), fmt(s.gpuPowerW(), "W")));
    }

    private void renderSummary(StressModels.StressSummary summary) {
        StressModels.MiningRiskAssessment mr = summary.miningRisk();
        StringBuilder mSb = new StringBuilder();
        mSb.append("Card: ").append(mr.gpuName()).append("\n");
        mSb.append("Mức độ rủi ro từng đào coin: [").append(mr.severity().labelVi()).append("] ")
                .append(mr.riskLevelVi()).append("\n\n");
        for (String ind : mr.indicators()) {
            mSb.append("• ").append(ind).append("\n");
        }
        miningArea.setText(mSb.toString());

        StressModels.PsuAssessment psu = summary.psuAssessment();
        StringBuilder pSb = new StringBuilder();
        if (summary.abortedForSafety()) {
            pSb.append("!!! ").append(summary.abortReason()).append("\n\n");
        }
        pSb.append(String.format(Locale.ROOT,
                "Tóm tắt Stress (%ds): Max CPU: %s | Max GPU Core: %s | Max Hotspot: %s | Max VRAM: %s\n",
                summary.durationSec(), fmt(summary.maxCpuTempC(), "°C"),
                fmt(summary.maxGpuCoreTempC(), "°C"), fmt(summary.maxGpuHotspotTempC(), "°C"),
                fmt(summary.maxGpuVramTempC(), "°C")));
        pSb.append(String.format("Throttling CPU: %s | RAM Stress đã kiểm chứng: %d MB (Lỗi bit: %d)\n\n",
                summary.cpuThrottled() ? "CÓ" : "Không", summary.ramVerifiedMb(), summary.ramErrors()));
        pSb.append("Đánh giá Nguồn (PSU): [").append(psu.severity().labelVi()).append("] ").append(psu.summary()).append("\n");
        for (String n : psu.notes()) {
            pSb.append("• ").append(n).append("\n");
        }
        if (cachedBundle != null) {
            pSb.append("\nKiểm tra GPU Fake:\n");
            analysisService.analyzeGpuFakeAndSpecs(cachedBundle.gpus(), false).forEach(f ->
                    pSb.append("• [").append(f.severity().labelVi()).append("] ")
                            .append(f.title()).append(" — ").append(f.detail()).append("\n"));
        }
        psuAndSpecArea.setText(pSb.toString());
    }

    private static String fmt(Double val, String unit) {
        if (val == null) {
            return "-- " + unit;
        }
        if ("%".equals(unit) || "RPM".equals(unit) || "MHz".equals(unit)) {
            return Math.round(val) + " " + unit;
        }
        return String.format(Locale.ROOT, "%.1f %s", val, unit);
    }

    private record DurationItem(String label, int seconds) {
        @Override
        public String toString() {
            return label;
        }
    }
}
