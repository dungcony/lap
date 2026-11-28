package com.laptopchecker.ui;

import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.FakeCapacityResult;
import com.laptopchecker.model.SensorSnapshot;
import com.laptopchecker.model.StorageBenchmarkResult;
import com.laptopchecker.model.StorageDriveInfo;
import com.laptopchecker.service.SensorHelperService;
import com.laptopchecker.service.StorageService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class StorageTab extends JPanel {
    private final StorageService storageService = new StorageService();

    private final JButton scanButton = new JButton("Quét Ổ cứng & SMART");
    private final JLabel statusLabel = new JLabel("Nhấn nút để đọc thông số SMART, TBW, số giờ bật và phát hiện bất thường.");

    private final DefaultTableModel driveTableModel = new DefaultTableModel(
            new Object[]{"Đánh giá", "Ổ / Phân vùng", "Model", "Giao thức", "Dung lượng", "SMART", "Giờ chạy", "Đã ghi (TBW)", "Tuổi thọ", "Nhiệt độ", "Chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final JComboBox<DriveChoice> benchmarkDriveCombo = new JComboBox<>();
    private final JComboBox<SizeChoice> benchmarkSizeCombo = new JComboBox<>(new SizeChoice[]{
            new SizeChoice("512 MB (Nhanh)", 512L * 1024 * 1024),
            new SizeChoice("1 GB (Khuyên dùng)", 1024L * 1024 * 1024),
            new SizeChoice("2 GB (Chính xác cao)", 2L * 1024 * 1024 * 1024)
    });
    private final JButton benchmarkButton = new JButton("Test Tốc độ (So sánh NSX)");
    private final JLabel benchmarkResultLabel = new JLabel("Chưa chạy benchmark.");

    private final JComboBox<DriveChoice> fakeDriveCombo = new JComboBox<>();
    private final JComboBox<SizeChoice> fakeSizeCombo = new JComboBox<>(new SizeChoice[]{
            new SizeChoice("5 GB (Kiểm chứng nhanh)", 5L * 1024 * 1024 * 1024),
            new SizeChoice("20 GB", 20L * 1024 * 1024 * 1024),
            new SizeChoice("50 GB", 50L * 1024 * 1024 * 1024),
            new SizeChoice("Toàn bộ vùng trống an toàn", -1L)
    });
    private final JButton fakeCheckButton = new JButton("Deep Fake-Capacity Check");
    private final JButton cancelFakeButton = new JButton("Hủy");
    private final JProgressBar fakeProgress = new JProgressBar(0, 100);
    private final JTextArea logArea = new JTextArea(5, 80);

    private List<StorageDriveInfo> currentDrives = new ArrayList<>();
    private final AtomicBoolean fakeCheckCancelled = new AtomicBoolean(false);

    public StorageTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanButton.setFont(UiTheme.boldFont(scanButton));
        scanButton.addActionListener(e -> scanDrives());
        topBar.add(scanButton);
        topBar.add(statusLabel);
        add(topBar, BorderLayout.NORTH);

        JTable driveTable = new JTable(driveTableModel);
        driveTable.setRowHeight(26);
        driveTable.getColumnModel().getColumn(0).setPreferredWidth(110);
        driveTable.getColumnModel().getColumn(0).setCellRenderer(UiTheme.severityCellRenderer());
        driveTable.getColumnModel().getColumn(1).setPreferredWidth(110);
        driveTable.getColumnModel().getColumn(2).setPreferredWidth(220);
        driveTable.getColumnModel().getColumn(3).setPreferredWidth(120);
        driveTable.getColumnModel().getColumn(10).setPreferredWidth(260);
        JScrollPane tableScroll = new JScrollPane(driveTable);
        tableScroll.setBorder(BorderFactory.createTitledBorder("Danh sách Ổ cứng & SMART"));
        add(tableScroll, BorderLayout.CENTER);

        JPanel bottomPanel = new JPanel(new BorderLayout(8, 8));
        JPanel actionsGrid = new JPanel(new GridLayout(2, 1, 8, 8));

        JPanel benchPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        benchPanel.setBorder(BorderFactory.createTitledBorder("Kiểm tra hao hụt tốc độ Đọc/Ghi (Uncached)"));
        benchmarkSizeCombo.setSelectedIndex(1);
        benchmarkButton.addActionListener(e -> runBenchmark());
        benchPanel.add(new JLabel("Ổ đĩa:"));
        benchPanel.add(benchmarkDriveCombo);
        benchPanel.add(new JLabel("Dung lượng test:"));
        benchPanel.add(benchmarkSizeCombo);
        benchPanel.add(benchmarkButton);
        benchPanel.add(benchmarkResultLabel);

        JPanel fakePanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));
        fakePanel.setBorder(BorderFactory.createTitledBorder("Phát hiện ổ FAKE dung lượng (Kiểu H2testw - ghi & đọc đối chiếu sector)"));
        fakeCheckButton.addActionListener(e -> runFakeCapacityCheck());
        cancelFakeButton.setEnabled(false);
        cancelFakeButton.addActionListener(e -> fakeCheckCancelled.set(true));
        fakeProgress.setStringPainted(true);
        fakeProgress.setString("Sẵn sàng");

        fakePanel.add(new JLabel("Ổ đĩa:"));
        fakePanel.add(fakeDriveCombo);
        fakePanel.add(new JLabel("Mức kiểm chứng:"));
        fakePanel.add(fakeSizeCombo);
        fakePanel.add(fakeCheckButton);
        fakePanel.add(cancelFakeButton);
        fakePanel.add(fakeProgress);

        actionsGrid.add(benchPanel);
        actionsGrid.add(fakePanel);
        bottomPanel.add(actionsGrid, BorderLayout.NORTH);

        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Nhật ký kiểm tra ổ cứng"));
        bottomPanel.add(logScroll, BorderLayout.CENTER);

        add(bottomPanel, BorderLayout.SOUTH);
    }

    public void scanDrives() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang quét danh sách ổ đĩa và đọc dữ liệu SMART...");

        new SwingWorker<List<StorageDriveInfo>, Void>() {
            @Override
            protected List<StorageDriveInfo> doInBackground() {
                SensorSnapshot sensors = new SensorHelperService().readOnce();
                return storageService.scanDrives(sensors);
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    currentDrives = get();
                    renderDrives(currentDrives);
                    statusLabel.setText("Tìm thấy " + currentDrives.size() + " ổ đĩa.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi quét ổ cứng: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void renderDrives(List<StorageDriveInfo> drives) {
        driveTableModel.setRowCount(0);
        benchmarkDriveCombo.removeAllItems();
        fakeDriveCombo.removeAllItems();

        for (StorageDriveInfo d : drives) {
            String smartStr = d.smartPassed() == null ? "N/A" : (d.smartPassed() ? "PASSED" : "FAILED");
            String hoursStr = d.powerOnHours() != null ? d.powerOnHours() + " giờ" : "N/A";
            String tbwStr = d.totalWrittenGb() != null
                    ? (d.totalWrittenGb() >= 1000.0
                    ? String.format(Locale.ROOT, "%.2f TB", d.totalWrittenGb() / 1000.0)
                    : String.format(Locale.ROOT, "%.1f GB", d.totalWrittenGb()))
                    : "N/A";
            String lifeStr = d.healthRemainingPct() != null ? d.healthRemainingPct() + "%" : "N/A";
            String tempStr = d.temperatureC() != null ? d.temperatureC() + "°C" : "N/A";

            driveTableModel.addRow(new Object[]{
                    d.severity(),
                    d.mountLetter().isBlank() ? d.deviceId() : d.mountLetter(),
                    d.model(),
                    d.protocolProfile(),
                    String.format(Locale.ROOT, "%.1f GB (%.1f GiB)", d.reportedGb(), d.reportedGiB()),
                    smartStr,
                    hoursStr,
                    tbwStr,
                    lifeStr,
                    tempStr,
                    d.verdict()
            });

            if (!d.mountLetter().isBlank()) {
                DriveChoice choice = new DriveChoice(d);
                benchmarkDriveCombo.addItem(choice);
                fakeDriveCombo.addItem(choice);
            }
        }

        if (benchmarkDriveCombo.getItemCount() == 0 && !drives.isEmpty()) {
            DriveChoice choice = new DriveChoice(drives.get(0));
            benchmarkDriveCombo.addItem(choice);
            fakeDriveCombo.addItem(choice);
        }
    }

    private void runBenchmark() {
        DriveChoice driveChoice = (DriveChoice) benchmarkDriveCombo.getSelectedItem();
        SizeChoice sizeChoice = (SizeChoice) benchmarkSizeCombo.getSelectedItem();
        if (driveChoice == null || sizeChoice == null) {
            JOptionPane.showMessageDialog(this, "Hãy bấm 'Quét Ổ cứng & SMART' trước.");
            return;
        }

        benchmarkButton.setEnabled(false);
        benchmarkResultLabel.setText("Đang đo tốc độ ghi/đọc uncached...");
        appendLog("Bắt đầu benchmark tốc độ trên " + driveChoice + " (" + sizeChoice.label() + ")...");

        new SwingWorker<StorageBenchmarkResult, Void>() {
            @Override
            protected StorageBenchmarkResult doInBackground() throws Exception {
                return storageService.runQuickSpeedBenchmark(driveChoice.drive(), sizeChoice.bytes());
            }

            @Override
            protected void done() {
                benchmarkButton.setEnabled(true);
                try {
                    StorageBenchmarkResult res = get();
                    benchmarkResultLabel.setForeground(UiTheme.colorForSeverity(res.severity()));
                    benchmarkResultLabel.setText(String.format(Locale.ROOT,
                            "[%s] Đọc: %.1f MB/s | Ghi: %.1f MB/s (Chuẩn: %.0f/%.0f MB/s)",
                            res.severity().labelVi(), res.seqReadMbPerSec(), res.seqWriteMbPerSec(),
                            res.expectedTypicalReadMb(), res.expectedTypicalWriteMb()));
                    appendLog(res.summary() + " [Mốc tối thiểu: Đọc " + res.expectedMinReadMb()
                            + " MB/s, Ghi " + res.expectedMinWriteMb() + " MB/s]");
                } catch (Exception ex) {
                    benchmarkResultLabel.setForeground(UiTheme.colorForSeverity(DiagnosticSeverity.FAIL));
                    benchmarkResultLabel.setText("Lỗi benchmark: " + ex.getMessage());
                    appendLog("Lỗi benchmark: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void runFakeCapacityCheck() {
        DriveChoice driveChoice = (DriveChoice) fakeDriveCombo.getSelectedItem();
        SizeChoice sizeChoice = (SizeChoice) fakeSizeCombo.getSelectedItem();
        if (driveChoice == null || sizeChoice == null) {
            JOptionPane.showMessageDialog(this, "Hãy bấm 'Quét Ổ cứng & SMART' trước.");
            return;
        }

        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Deep Fake-Capacity Check sẽ tạo file kiểm chứng vào vùng trống của ổ " + driveChoice
                        + " rồi xóa sạch sau khi xong.\nViệc này sẽ ghi dữ liệu thật lên NAND (tăng nhẹ TBW). Tiếp tục?",
                "Xác nhận kiểm chứng dung lượng thật",
                JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        fakeCheckCancelled.set(false);
        fakeCheckButton.setEnabled(false);
        cancelFakeButton.setEnabled(true);
        fakeProgress.setValue(0);
        fakeProgress.setString("Đang khởi tạo...");
        appendLog("Bắt đầu Deep Fake-Capacity Check trên " + driveChoice + " (" + sizeChoice.label() + ")...");

        new SwingWorker<FakeCapacityResult, Void>() {
            @Override
            protected FakeCapacityResult doInBackground() throws Exception {
                return storageService.runDeepFakeCapacityCheck(
                        driveChoice.drive(),
                        sizeChoice.bytes(),
                        fakeCheckCancelled,
                        (msg, pct) -> SwingUtilities.invokeLater(() -> {
                            fakeProgress.setValue(pct);
                            fakeProgress.setString(msg + " (" + pct + "%)");
                        })
                );
            }

            @Override
            protected void done() {
                fakeCheckButton.setEnabled(true);
                cancelFakeButton.setEnabled(false);
                try {
                    FakeCapacityResult res = get();
                    fakeProgress.setValue(res.completedWithoutError() ? 100 : fakeProgress.getValue());
                    fakeProgress.setString(res.fakeDetected() ? "PHÁT HIỆN FAKE!" : (res.completedWithoutError() ? "ĐẠT 100%" : "Đã dừng"));
                    appendLog(res.detailMessage());
                    if (res.fakeDetected()) {
                        JOptionPane.showMessageDialog(StorageTab.this, res.detailMessage(),
                                "CẢNH BÁO Ổ FAKE DUNG LƯỢNG", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    fakeProgress.setString("Lỗi kiểm tra");
                    appendLog("Lỗi Deep Fake-Capacity Check: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void appendLog(String line) {
        logArea.append(line + "\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    private record DriveChoice(StorageDriveInfo drive) {
        @Override
        public String toString() {
            String mount = drive.mountLetter().isBlank() ? drive.deviceId() : drive.mountLetter();
            return String.format(Locale.ROOT, "%s - %s (%.0f GB)", mount, drive.model(), drive.reportedGb());
        }
    }

    private record SizeChoice(String label, long bytes) {
        @Override
        public String toString() {
            return label;
        }
    }
}
