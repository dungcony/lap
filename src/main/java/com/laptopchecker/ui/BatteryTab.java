package com.laptopchecker.ui;

import com.laptopchecker.model.BatteryInfo;
import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.BatteryService;
import oshi.SystemInfo;
import oshi.hardware.ComputerSystem;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.util.Locale;

public final class BatteryTab extends JPanel {
    private final BatteryService batteryService = new BatteryService();
    private volatile SystemOverview cachedOverview;

    private final JButton checkButton = new JButton("Kiểm tra Pin");
    private final JLabel statusLabel = new JLabel("Nhấn nút để đọc thông số pin (dung lượng thiết kế, dung lượng thực, số lần sạc).");
    private final JLabel verdictLabel = new JLabel("Chưa kiểm tra");
    private final JProgressBar healthBar = new JProgressBar(0, 100);
    private final JProgressBar chargeBar = new JProgressBar(0, 100);

    private final DefaultTableModel tableModel = new DefaultTableModel(
            new Object[]{"Thông số Pin", "Giá trị"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    public BatteryTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        checkButton.setFont(UiTheme.boldFont(checkButton));
        checkButton.addActionListener(e -> runBatteryCheck());
        topBar.add(checkButton);
        topBar.add(statusLabel);
        add(topBar, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout(10, 10));

        JPanel gauges = new JPanel(new GridLayout(3, 1, 6, 8));
        gauges.setBorder(BorderFactory.createTitledBorder("Tổng quan sức khỏe Pin"));
        verdictLabel.setFont(verdictLabel.getFont().deriveFont(Font.BOLD, 14f));
        healthBar.setStringPainted(true);
        healthBar.setString("Độ bền còn lại: -- %");
        chargeBar.setStringPainted(true);
        chargeBar.setString("Mức pin hiện tại: -- %");

        gauges.add(verdictLabel);
        gauges.add(healthBar);
        gauges.add(chargeBar);
        center.add(gauges, BorderLayout.NORTH);

        JTable table = new JTable(tableModel);
        table.setRowHeight(26);
        table.getColumnModel().getColumn(0).setPreferredWidth(250);
        table.getColumnModel().getColumn(1).setPreferredWidth(550);
        center.add(new JScrollPane(table), BorderLayout.CENTER);

        add(center, BorderLayout.CENTER);
    }

    public void updateCachedOverview(SystemOverview overview) {
        this.cachedOverview = overview;
    }

    public void runBatteryCheck() {
        checkButton.setEnabled(false);
        statusLabel.setText("Đang đọc dữ liệu pin từ WMI / OSHI / BatteryReport...");

        new SwingWorker<BatteryInfo, Void>() {
            private SystemOverview resolvedOverview;

            @Override
            protected BatteryInfo doInBackground() {
                resolvedOverview = cachedOverview;
                if (resolvedOverview == null) {
                    try {
                        ComputerSystem cs = new SystemInfo().getHardware().getComputerSystem();
                        resolvedOverview = new SystemOverview(
                                SystemOverview.DeviceType.LAPTOP,
                                cs.getManufacturer() != null ? cs.getManufacturer().trim() : "",
                                cs.getModel() != null ? cs.getModel().trim() : "",
                                "", "", "", "", "", "", "", "", 0L, false
                        );
                    } catch (Exception ignored) {
                    }
                }
                return batteryService.inspectBattery();
            }

            @Override
            protected void done() {
                checkButton.setEnabled(true);
                try {
                    BatteryInfo info = get();
                    renderBattery(info, resolvedOverview);
                    statusLabel.setText("Đã cập nhật thông tin pin.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi kiểm tra pin: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void renderBattery(BatteryInfo b, SystemOverview ov) {
        tableModel.setRowCount(0);
        var estOpt = (b.present() && b.wearPercent() < 0.0)
                ? BatteryService.estimateWearRangeFromModel(b, ov)
                : java.util.Optional.<BatteryService.EstimatedWearRange>empty();

        String headline = b.verdict();
        DiagnosticSeverity headlineSeverity = b.severity();
        if (estOpt.isPresent()) {
            var est = estOpt.get();
            headlineSeverity = est.minWearPct() >= 40.0 ? DiagnosticSeverity.FAIL
                    : (est.maxWearPct() >= 20.0 ? DiagnosticSeverity.WARN : b.severity());
            headline = String.format(Locale.ROOT,
                    "Mạch pin không báo Design Capacity — ước tính chai ~%.0f%%–%.0f%% theo pin gốc %s (%d–%d Wh).",
                    est.minWearPct(), est.maxWearPct(), est.modelName(), est.expectedWhMin(), est.expectedWhMax());
        }
        verdictLabel.setText("[" + headlineSeverity.labelVi() + "] " + headline);
        verdictLabel.setForeground(UiTheme.colorForSeverity(headlineSeverity));

        if (!b.present()) {
            healthBar.setValue(0);
            healthBar.setString("Không có pin (PC Desktop)");
            chargeBar.setValue(0);
            chargeBar.setString("N/A");
            tableModel.addRow(new Object[]{"Trạng thái", b.powerState()});
            tableModel.addRow(new Object[]{"Ghi chú", b.verdict()});
            return;
        }

        if (b.wearPercent() >= 0.0) {
            int healthLeft = (int) Math.max(0, Math.min(100, Math.round(100.0 - b.wearPercent())));
            healthBar.setValue(healthLeft);
            healthBar.setString(String.format(Locale.ROOT, "Dung lượng còn lại: %d%% (Chai %.1f%%)", healthLeft, b.wearPercent()));
        } else if (estOpt.isPresent()) {
            var est = estOpt.get();
            double avgWear = (est.minWearPct() + est.maxWearPct()) / 2.0;
            int estLeft = (int) Math.max(0, Math.min(100, Math.round(100.0 - avgWear)));
            healthBar.setValue(estLeft);
            healthBar.setString(String.format(Locale.ROOT,
                    "Ước tính còn ~%d%% (Chai ~%.0f%%–%.0f%% theo pin gốc %d–%d Wh)",
                    estLeft, est.minWearPct(), est.maxWearPct(), est.expectedWhMin(), est.expectedWhMax()));
        } else {
            healthBar.setValue(0);
            healthBar.setString("Không xác định độ chai (mạch pin không báo Design Capacity)");
        }

        int chargeVal = (int) Math.max(0, Math.min(100, Math.round(b.chargePercent())));
        chargeBar.setValue(chargeVal);
        chargeBar.setString(String.format(Locale.ROOT, "Mức sạc hiện tại: %.1f%% (%s)", b.chargePercent(), b.powerState()));

        tableModel.addRow(new Object[]{"Tên pin", b.name()});
        tableModel.addRow(new Object[]{"Nhà sản xuất / Hóa học",
                (b.manufacturer().isBlank() ? "N/A" : b.manufacturer()) + " | " + b.chemistry()});
        tableModel.addRow(new Object[]{"Dung lượng thiết kế (Design Capacity)",
                b.designCapacityMwh() > 0 ? b.designCapacityMwh() + " mWh" : "N/A (Mạch pin / WMI / BatteryReport trả về 0)"});
        tableModel.addRow(new Object[]{"Dung lượng sạc đầy thực tế (Full Charge)",
                b.fullChargeCapacityMwh() > 0 ? b.fullChargeCapacityMwh() + " mWh" : "N/A"});
        if (b.wearPercent() >= 0.0) {
            tableModel.addRow(new Object[]{"Độ chai pin (Wear Level)", String.format(Locale.ROOT, "%.1f%%", b.wearPercent())});
        } else if (estOpt.isPresent()) {
            var est = estOpt.get();
            tableModel.addRow(new Object[]{"Pin gốc tham chiếu theo model",
                    String.format(Locale.ROOT, "%d–%d Wh (%s)", est.expectedWhMin(), est.expectedWhMax(), est.modelName())});
            tableModel.addRow(new Object[]{"Độ chai ước tính (theo pin gốc)",
                    String.format(Locale.ROOT, "~%.1f%% – %.1f%% (Mạch pin không báo Design Capacity)", est.minWearPct(), est.maxWearPct())});
        } else {
            tableModel.addRow(new Object[]{"Độ chai pin (Wear Level)",
                    "N/A (Mạch pin thay thế/lô không báo Design Capacity — cần test thời lượng xả pin thực tế)"});
        }
        tableModel.addRow(new Object[]{"Số lần sạc (Cycle Count)",
                b.cycleCount() >= 0 ? String.valueOf(b.cycleCount()) : "Không hỗ trợ báo cáo từ mạch pin"});
        tableModel.addRow(new Object[]{"Dung lượng hiện còn", b.remainingCapacityMwh() + " mWh"});
        tableModel.addRow(new Object[]{"Điện áp hiện tại", b.voltageMv() > 0 ? b.voltageMv() + " mV" : "N/A"});
        tableModel.addRow(new Object[]{"Trạng thái nguồn", b.powerState()});
    }
}
