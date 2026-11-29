package com.laptopchecker.ui;

import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.CpuInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.Finding;
import com.laptopchecker.model.GpuInfo;
import com.laptopchecker.model.RamModuleInfo;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.StorageDriveInfo;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.BatteryService;
import com.laptopchecker.service.HardwareAnalysisService;
import com.laptopchecker.service.SensorHelperService;
import com.laptopchecker.service.StorageService;
import com.laptopchecker.service.SystemInfoService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public final class OverviewTab extends JPanel {
    private final SystemInfoService systemInfoService = new SystemInfoService();
    private final StorageService storageService = new StorageService();
    private final BatteryService batteryService = new BatteryService();
    private final HardwareAnalysisService analysisService = new HardwareAnalysisService();

    private final JButton scanButton = new JButton("Quét tổng quan & Đối chiếu cấu hình");
    private final JLabel statusLabel = new JLabel("Nhấn nút để thu thập thông số phần cứng và kiểm tra tương thích.");

    private final DefaultTableModel specTableModel = new DefaultTableModel(
            new Object[]{"Thành phần", "Thông số chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final DefaultTableModel findingsTableModel = new DefaultTableModel(
            new Object[]{"Mức độ", "Hạng mục", "Kết luận", "Chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final Consumer<SystemInfoService.HardwareSnapshotBundle> onSystemScanned;

    public OverviewTab(Consumer<SystemInfoService.HardwareSnapshotBundle> onSystemScanned) {
        this.onSystemScanned = onSystemScanned;
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanButton.setFont(UiTheme.boldFont(scanButton));
        scanButton.addActionListener(e -> runScan());
        topBar.add(scanButton);
        topBar.add(statusLabel);
        add(topBar, BorderLayout.NORTH);

        JTable specTable = new JTable(specTableModel);
        specTable.setRowHeight(25);
        specTable.getColumnModel().getColumn(0).setPreferredWidth(190);
        specTable.getColumnModel().getColumn(0).setMaxWidth(240);
        specTable.getColumnModel().getColumn(1).setPreferredWidth(700);

        JTable findingsTable = new JTable(findingsTableModel);
        findingsTable.setRowHeight(26);
        findingsTable.getColumnModel().getColumn(0).setPreferredWidth(120);
        findingsTable.getColumnModel().getColumn(0).setMaxWidth(150);
        findingsTable.getColumnModel().getColumn(0).setCellRenderer(UiTheme.severityCellRenderer());
        findingsTable.getColumnModel().getColumn(1).setPreferredWidth(150);
        findingsTable.getColumnModel().getColumn(2).setPreferredWidth(260);
        findingsTable.getColumnModel().getColumn(3).setPreferredWidth(440);

        JPanel specPanel = new JPanel(new BorderLayout());
        specPanel.setBorder(BorderFactory.createTitledBorder("Cấu hình phần cứng thực tế"));
        specPanel.add(new JScrollPane(specTable), BorderLayout.CENTER);

        JPanel findingsPanel = new JPanel(new BorderLayout());
        findingsPanel.setBorder(BorderFactory.createTitledBorder("Kiểm tra Fake, Đối chiếu Model & Tương thích linh kiện"));
        findingsPanel.add(new JScrollPane(findingsTable), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, specPanel, findingsPanel);
        split.setResizeWeight(0.48);
        add(split, BorderLayout.CENTER);
    }

    public void runScan() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang đọc thông số SMBIOS, CPU, GPU, RAM, Ổ cứng, Pin...");

        new SwingWorker<ScanPayload, Void>() {
            @Override
            protected ScanPayload doInBackground() {
                SensorSnapshot sensors = new SensorHelperService().readOnce();
                SystemInfoService.HardwareSnapshotBundle bundle = systemInfoService.collectAll(sensors);
                List<StorageDriveInfo> drives = storageService.scanDrives(sensors);
                BatteryInfo battery = batteryService.inspectBattery();

                boolean isLaptop = bundle.overview().deviceType() == SystemOverview.DeviceType.LAPTOP;
                List<Finding> findings = new java.util.ArrayList<>();
                findings.addAll(analysisService.analyzeGpuFakeAndSpecs(bundle.gpus(), isLaptop));
                findings.addAll(analysisService.analyzeSystemCompatibilityAndBaseline(
                        bundle.overview(), bundle.cpu(), bundle.ramModules(), bundle.gpus(), drives, battery));
                for (StorageDriveInfo d : drives) {
                    if (d.severity() == DiagnosticSeverity.FAIL || d.severity() == DiagnosticSeverity.WARN) {
                        findings.add(new Finding(d.severity(), "Ổ cứng", d.model(), d.verdict()));
                    }
                }
                if (battery != null && battery.present()
                        && (battery.severity() == DiagnosticSeverity.FAIL || battery.severity() == DiagnosticSeverity.WARN)) {
                    findings.add(new Finding(battery.severity(), "Pin", battery.name(), battery.verdict()));
                }
                if (sensors != null && sensors.warnings() != null) {
                    for (String w : sensors.warnings()) {
                        findings.add(new Finding(DiagnosticSeverity.INFO, "Cảm biến", "Thông báo driver cảm biến", w));
                    }
                }
                return new ScanPayload(bundle, drives, battery, findings);
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    ScanPayload payload = get();
                    populateTables(payload);
                    if (onSystemScanned != null) {
                        onSystemScanned.accept(payload.bundle());
                    }
                    statusLabel.setText("Hoàn tất quét tổng quan.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi khi quét tổng quan: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void populateTables(ScanPayload payload) {
        specTableModel.setRowCount(0);
        findingsTableModel.setRowCount(0);

        SystemOverview ov = payload.bundle().overview();
        CpuInfo cpu = payload.bundle().cpu();
        List<RamModuleInfo> rams = payload.bundle().ramModules();
        List<GpuInfo> gpus = payload.bundle().gpus();

        specTableModel.addRow(new Object[]{"Loại thiết bị", ov.deviceType().labelVi()});
        specTableModel.addRow(new Object[]{"Hãng / Model / SKU",
                String.format("%s | %s | SKU: %s", ov.manufacturer(), ov.model(), ov.sku().isBlank() ? "N/A" : ov.sku())});
        specTableModel.addRow(new Object[]{"Serial Number", ov.serialNumber().isBlank() ? "N/A" : ov.serialNumber()});
        String mbDesc = (ov.motherboardManufacturer() + " " + ov.motherboardModel()).trim();
        specTableModel.addRow(new Object[]{"Bo mạch chủ (Mainboard)",
                mbDesc.isBlank() ? "N/A (OEM ẩn trong SMBIOS)" : mbDesc});
        specTableModel.addRow(new Object[]{"BIOS / Hệ điều hành",
                String.format("BIOS %s (%s) | %s (Build %s)", ov.biosVersion(), ov.biosDate(), ov.osName(), ov.osBuild())});
        String clockDesc;
        if (cpu.maxClockMhz() > cpu.baseClockMhz() + 50) {
            clockDesc = String.format(Locale.ROOT, "Base %d MHz, Max %d MHz", cpu.baseClockMhz(), cpu.maxClockMhz());
        } else if (cpu.baseClockMhz() > 0) {
            clockDesc = String.format(Locale.ROOT, "Xung cơ bản %d MHz (Boost động xem tab Stress)", cpu.baseClockMhz());
        } else {
            clockDesc = "Xung nhịp: N/A";
        }
        specTableModel.addRow(new Object[]{"CPU",
                String.format(Locale.ROOT, "%s (%d nhân / %d luồng, %s)",
                        cpu.name(), cpu.physicalCores(), cpu.logicalCores(), clockDesc)});

        double totalRamGb = rams.stream().mapToDouble(RamModuleInfo::capacityGb).sum();
        StringBuilder ramDesc = new StringBuilder(String.format(Locale.ROOT, "Tổng %.0f GB (%d thanh): ", totalRamGb, rams.size()));
        for (int i = 0; i < rams.size(); i++) {
            RamModuleInfo r = rams.get(i);
            if (i > 0) ramDesc.append(" ; ");
            ramDesc.append(String.format(Locale.ROOT, "[%s] %.0fGB %s %dMHz (Chạy %dMHz, %s %s)",
                    r.slot().isBlank() ? "Slot" + (i + 1) : r.slot(),
                    r.capacityGb(), r.memoryType(), r.ratedSpeedMhz(), r.configuredSpeedMhz(),
                    r.manufacturer(), r.partNumber()));
        }
        specTableModel.addRow(new Object[]{"RAM", ramDesc.toString()});

        for (int i = 0; i < gpus.size(); i++) {
            GpuInfo g = gpus.get(i);
            String gpuTypeTag = g.discreteGpu() ? "GPU rời" : "iGPU";
            specTableModel.addRow(new Object[]{"GPU #" + (i + 1),
                    String.format("%s (%s) | VRAM: %d MB | PCI: %s | Driver: %s | VBIOS: %s",
                            g.name(), gpuTypeTag, g.dedicatedVramMb(), g.pciIdFormatted(),
                            g.driverVersion().isBlank() ? "N/A" : g.driverVersion(),
                            g.vbiosVersion().isBlank() ? "N/A" : g.vbiosVersion())});
        }

        for (int i = 0; i < payload.drives().size(); i++) {
            StorageDriveInfo d = payload.drives().get(i);
            specTableModel.addRow(new Object[]{"Ổ cứng #" + (i + 1),
                    String.format(Locale.ROOT, "%s [%s] %.0f GB (%s) - %s",
                            d.model(), d.mountLetter().isBlank() ? d.deviceId() : d.mountLetter(),
                            d.reportedGb(), d.busType(),
                            d.smartPassed() == null ? "SMART N/A" : (d.smartPassed() ? "SMART OK" : "SMART FAIL"))});
        }

        BatteryInfo bat = payload.battery();
        String batText;
        if (!bat.present()) {
            batText = "Không có pin (PC Desktop)";
        } else if (bat.designCapacityMwh() > 0 && bat.wearPercent() >= 0.0) {
            batText = String.format(Locale.ROOT, "%s | Thực tế %d/%d mWh (Chai %.1f%%, %s lần sạc)",
                    bat.name(), bat.fullChargeCapacityMwh(), bat.designCapacityMwh(),
                    bat.wearPercent(), bat.cycleCount() >= 0 ? bat.cycleCount() : "N/A");
        } else {
            var estOpt = BatteryService.estimateWearRangeFromModel(bat, ov);
            if (estOpt.isPresent()) {
                var est = estOpt.get();
                batText = String.format(Locale.ROOT,
                        "%s | Thực tế %d mWh / Gốc model %d–%d Wh (Ước tính chai ~%.0f%%–%.0f%%, %s lần sạc)",
                        bat.name(), bat.fullChargeCapacityMwh(),
                        est.expectedWhMin(), est.expectedWhMax(),
                        est.minWearPct(), est.maxWearPct(),
                        bat.cycleCount() >= 0 ? bat.cycleCount() : "N/A");
            } else {
                batText = String.format(Locale.ROOT, "%s | Thực tế %d mWh / Thiết kế: N/A (Độ chai: N/A, %s lần sạc)",
                        bat.name(), bat.fullChargeCapacityMwh(),
                        bat.cycleCount() >= 0 ? bat.cycleCount() : "N/A");
            }
        }
        specTableModel.addRow(new Object[]{"Pin", batText});

        for (Finding f : payload.findings()) {
            findingsTableModel.addRow(new Object[]{f.severity(), f.category(), f.title(), f.detail()});
        }
    }

    private record ScanPayload(
            SystemInfoService.HardwareSnapshotBundle bundle,
            List<StorageDriveInfo> drives,
            BatteryInfo battery,
            List<Finding> findings
    ) {
    }
}
