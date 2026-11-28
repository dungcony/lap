package com.laptopchecker.ui;

import com.laptopchecker.model.DiagnosticSeverity;
import com.laptopchecker.model.DriverModels.CatalogDriverCandidate;
import com.laptopchecker.model.DriverModels.DriverDeviceItem;
import com.laptopchecker.model.DriverModels.DriverInstallResult;
import com.laptopchecker.model.DriverModels.DriverIssueType;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.DriverService;
import com.laptopchecker.service.SystemInfoService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class DriverTab extends JPanel {
    private final DriverService driverService = new DriverService();
    private final SystemInfoService systemInfoService = new SystemInfoService();

    private final JButton scanBtn = new JButton("Quét Driver toàn máy");
    private final JButton rescanHardwareBtn = new JButton("Quét lại phần cứng (PnP)");
    private final JCheckBox onlyIssuesCheck = new JCheckBox("Chỉ hiện driver thiếu / lỗi / sai chuẩn", false);
    private final JLabel summaryLabel = new JLabel("Nhấn 'Quét Driver toàn máy' để kiểm tra driver thiếu, lỗi hoặc đang dùng driver mặc định.");

    private final DefaultTableModel tableModel = new DefaultTableModel(
            new Object[]{"Trạng thái", "Phân loại", "Tên thiết bị", "Chip / Hãng (Giải mã)", "Driver hiện tại", "Hardware ID", "Chẩn đoán"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable deviceTable = new JTable(tableModel);

    private final JButton wuSearchBtn = new JButton("1. Kiểm tra Windows Update");
    private final JButton wuInstallBtn = new JButton("Tải & Cài qua Windows Update");

    private final JButton catalogSearchBtn = new JButton("2. Tìm gói .cab trên Microsoft Catalog");
    private final JComboBox<CatalogDriverCandidate> catalogCombo = new JComboBox<>();
    private final JButton catalogInstallBtn = new JButton("Tải & Cài gói .cab đã chọn");

    private final JButton installUsbBtn = new JButton("3. Cài từ thư mục / file .inf (USB)");
    private final JButton openVendorBtn = new JButton("Copy Hardware ID & Mở trang tải Hãng");

    private final JTextArea logArea = new JTextArea(6, 80);

    private List<DriverDeviceItem> allDevices = List.of();
    private List<DriverDeviceItem> displayedDevices = new ArrayList<>();
    private SystemOverview cachedOverview;

    public DriverTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanBtn.setFont(UiTheme.boldFont(scanBtn));
        scanBtn.addActionListener(e -> scanDrivers());
        rescanHardwareBtn.addActionListener(e -> runHardwareRescan());
        onlyIssuesCheck.addActionListener(e -> refreshFilteredTable());

        topBar.add(scanBtn);
        topBar.add(rescanHardwareBtn);
        topBar.add(onlyIssuesCheck);
        topBar.add(summaryLabel);
        add(topBar, BorderLayout.NORTH);

        deviceTable.setRowHeight(26);
        deviceTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        deviceTable.getColumnModel().getColumn(0).setPreferredWidth(110);
        deviceTable.getColumnModel().getColumn(0).setMaxWidth(140);
        deviceTable.getColumnModel().getColumn(0).setCellRenderer(UiTheme.severityCellRenderer());
        deviceTable.getColumnModel().getColumn(1).setPreferredWidth(155);
        deviceTable.getColumnModel().getColumn(2).setPreferredWidth(210);
        deviceTable.getColumnModel().getColumn(3).setPreferredWidth(180);
        deviceTable.getColumnModel().getColumn(4).setPreferredWidth(160);
        deviceTable.getColumnModel().getColumn(5).setPreferredWidth(210);
        deviceTable.getColumnModel().getColumn(6).setPreferredWidth(340);

        JScrollPane tableScroll = new JScrollPane(deviceTable);
        tableScroll.setBorder(BorderFactory.createTitledBorder("Danh sách Thiết bị & Trạng thái Driver"));

        JPanel installPanel = new JPanel(new GridLayout(3, 1, 6, 6));
        installPanel.setBorder(BorderFactory.createTitledBorder("Cài đặt / Sửa Driver (3 lớp dự phòng khi Windows Update không có)"));

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        wuSearchBtn.addActionListener(e -> runWindowsUpdate(false));
        wuInstallBtn.addActionListener(e -> runWindowsUpdate(true));
        row1.add(wuSearchBtn);
        row1.add(wuInstallBtn);
        row1.add(new JLabel("(Dùng Windows Update COM API chính chủ Microsoft)"));

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        catalogSearchBtn.addActionListener(e -> searchCatalogForSelected());
        catalogInstallBtn.setEnabled(false);
        catalogInstallBtn.addActionListener(e -> installSelectedCatalogCab());
        catalogCombo.setPrototypeDisplayValue(new CatalogDriverCandidate(
                "0", "NVIDIA Display Driver Update (Sample Very Long Name)", "Windows 11", "Drivers", "2026", "1.0", "100 MB", 0));
        row2.add(catalogSearchBtn);
        row2.add(catalogCombo);
        row2.add(catalogInstallBtn);

        JPanel row3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        installUsbBtn.addActionListener(e -> installFromLocalFolder());
        openVendorBtn.addActionListener(e -> openVendorWebsite());
        row3.add(installUsbBtn);
        row3.add(openVendorBtn);
        row3.add(new JLabel("(Chọn thiết bị ở bảng trên trước khi tìm trên Catalog hoặc mở trang Hãng)"));

        installPanel.add(row1);
        installPanel.add(row2);
        installPanel.add(row3);

        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setWrapStyleWord(true);
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createTitledBorder("Nhật ký kiểm tra & cài đặt driver"));

        JPanel bottomPanel = new JPanel(new BorderLayout(8, 8));
        bottomPanel.add(installPanel, BorderLayout.NORTH);
        bottomPanel.add(logScroll, BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, tableScroll, bottomPanel);
        split.setResizeWeight(0.58);
        add(split, BorderLayout.CENTER);
    }

    public void updateCachedOverview(SystemOverview overview) {
        this.cachedOverview = overview;
    }

    public void scanDrivers() {
        scanBtn.setEnabled(false);
        summaryLabel.setText("Đang quét toàn bộ thiết bị PnP & chữ ký driver...");
        new SwingWorker<List<DriverDeviceItem>, Void>() {
            @Override
            protected List<DriverDeviceItem> doInBackground() {
                return driverService.scanAllDrivers();
            }

            @Override
            protected void done() {
                scanBtn.setEnabled(true);
                try {
                    allDevices = get();
                    refreshFilteredTable();
                    long missingCount = allDevices.stream()
                            .filter(d -> d.issueType() == DriverIssueType.MISSING_DRIVER)
                            .count();
                    long brokenCount = allDevices.stream()
                            .filter(d -> d.issueType() == DriverIssueType.BROKEN_DRIVER)
                            .count();
                    long genericCount = allDevices.stream()
                            .filter(d -> d.issueType() == DriverIssueType.GENERIC_OR_WRONG_DRIVER)
                            .count();

                    summaryLabel.setText(String.format(
                            "Tổng %d thiết bị | Thiếu driver: %d | Lỗi: %d | Driver mặc định/sai chuẩn: %d",
                            allDevices.size(), missingCount, brokenCount, genericCount));
                    if (missingCount + brokenCount + genericCount > 0) {
                        appendLog("Phát hiện " + (missingCount + brokenCount + genericCount)
                                + " thiết bị cần chú ý (đã xếp lên đầu bảng).");
                    } else {
                        appendLog("Tất cả thiết bị đã có driver hoạt động bình thường.");
                    }
                } catch (Exception ex) {
                    summaryLabel.setText("Lỗi quét driver: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void refreshFilteredTable() {
        tableModel.setRowCount(0);
        displayedDevices = new ArrayList<>();
        boolean onlyIssues = onlyIssuesCheck.isSelected();

        for (DriverDeviceItem d : allDevices) {
            if (onlyIssues && d.issueType() == DriverIssueType.OK) {
                continue;
            }
            displayedDevices.add(d);
            String driverInfo = d.driverVersion().isBlank()
                    ? "(Chưa có driver)"
                    : String.format("%s v%s (%s)", d.driverProvider(), d.driverVersion(), d.driverDate());

            tableModel.addRow(new Object[]{
                    d.severity(),
                    d.issueType(),
                    d.name(),
                    d.decodedVendorChip(),
                    driverInfo,
                    d.primaryHardwareId(),
                    d.diagnosisDetail()
            });
        }
    }

    private DriverDeviceItem getSelectedDevice() {
        int row = deviceTable.getSelectedRow();
        if (row < 0 || row >= displayedDevices.size()) {
            return null;
        }
        return displayedDevices.get(row);
    }

    private void runHardwareRescan() {
        rescanHardwareBtn.setEnabled(false);
        appendLog("Đang chạy pnputil /scan-devices...");
        new SwingWorker<DriverInstallResult, Void>() {
            @Override
            protected DriverInstallResult doInBackground() {
                return driverService.rescanWindowsHardware();
            }

            @Override
            protected void done() {
                rescanHardwareBtn.setEnabled(true);
                try {
                    DriverInstallResult res = get();
                    appendLog(res.summary());
                    if (res.success()) {
                        scanDrivers();
                    }
                } catch (Exception ex) {
                    appendLog("Lỗi scan-devices: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void runWindowsUpdate(boolean install) {
        if (install) {
            int confirm = JOptionPane.showConfirmDialog(
                    this,
                    "App sẽ tìm và cài các driver có sẵn trên Windows Update lên máy này.\nTiếp tục?",
                    "Xác nhận cài driver qua Windows Update",
                    JOptionPane.YES_NO_OPTION);
            if (confirm != JOptionPane.YES_OPTION) return;
        }
        wuSearchBtn.setEnabled(false);
        wuInstallBtn.setEnabled(false);
        appendLog(install ? "Đang tải & cài driver qua Windows Update..." : "Đang kiểm tra driver trên Windows Update...");

        new SwingWorker<DriverInstallResult, Void>() {
            @Override
            protected DriverInstallResult doInBackground() {
                return driverService.searchAndInstallViaWindowsUpdate(install);
            }

            @Override
            protected void done() {
                wuSearchBtn.setEnabled(true);
                wuInstallBtn.setEnabled(true);
                try {
                    DriverInstallResult res = get();
                    appendLog(res.summary());
                    if (res.rebootRequired()) {
                        JOptionPane.showMessageDialog(DriverTab.this,
                                "Đã cài xong driver từ Windows Update. Máy cần khởi động lại để hoàn tất.",
                                "Cần khởi động lại", JOptionPane.INFORMATION_MESSAGE);
                    }
                    if (install && res.success()) {
                        scanDrivers();
                    }
                } catch (Exception ex) {
                    appendLog("Lỗi Windows Update: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void searchCatalogForSelected() {
        DriverDeviceItem item = getSelectedDevice();
        if (item == null) {
            JOptionPane.showMessageDialog(this, "Hãy chọn 1 thiết bị trong bảng trên trước.");
            return;
        }
        catalogSearchBtn.setEnabled(false);
        catalogInstallBtn.setEnabled(false);
        catalogCombo.removeAllItems();
        appendLog("Đang tìm trên Microsoft Update Catalog cho '" + item.name() + "' (" + item.primaryHardwareId() + ")...");

        new SwingWorker<List<CatalogDriverCandidate>, Void>() {
            @Override
            protected List<CatalogDriverCandidate> doInBackground() throws Exception {
                return driverService.searchMicrosoftCatalog(item);
            }

            @Override
            protected void done() {
                catalogSearchBtn.setEnabled(true);
                try {
                    List<CatalogDriverCandidate> list = get();
                    if (list.isEmpty()) {
                        appendLog("Microsoft Update Catalog không có gói driver khớp cho Hardware ID này. Hãy dùng nút 'Mở trang tải Hãng' bên dưới.");
                    } else {
                        for (CatalogDriverCandidate c : list) {
                            catalogCombo.addItem(c);
                        }
                        catalogInstallBtn.setEnabled(true);
                        appendLog("Tìm thấy " + list.size() + " gói driver trên Microsoft Update Catalog. Chọn phiên bản phù hợp rồi bấm 'Tải & Cài'.");
                    }
                } catch (Exception ex) {
                    appendLog("Lỗi truy vấn Microsoft Update Catalog (kiểm tra kết nối mạng): " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void installSelectedCatalogCab() {
        CatalogDriverCandidate cand = (CatalogDriverCandidate) catalogCombo.getSelectedItem();
        if (cand == null) {
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(
                this,
                "Tải gói driver chính chủ Microsoft:\n" + cand + "\nvà cài đặt vào máy qua pnputil?",
                "Xác nhận cài đặt driver từ Microsoft Catalog",
                JOptionPane.YES_NO_OPTION);
        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        catalogSearchBtn.setEnabled(false);
        catalogInstallBtn.setEnabled(false);
        new SwingWorker<DriverInstallResult, Void>() {
            @Override
            protected DriverInstallResult doInBackground() {
                return driverService.installFromMicrosoftCatalog(cand,
                        msg -> SwingUtilities.invokeLater(() -> appendLog(msg)));
            }

            @Override
            protected void done() {
                catalogSearchBtn.setEnabled(true);
                catalogInstallBtn.setEnabled(true);
                try {
                    DriverInstallResult res = get();
                    appendLog(res.summary());
                    if (!res.rawOutput().isBlank()) {
                        appendLog(res.rawOutput());
                    }
                    if (res.rebootRequired()) {
                        JOptionPane.showMessageDialog(DriverTab.this, res.summary(),
                                "Cần khởi động lại", JOptionPane.INFORMATION_MESSAGE);
                    }
                    if (res.success()) {
                        scanDrivers();
                    }
                } catch (Exception ex) {
                    appendLog("Lỗi cài đặt .cab: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void installFromLocalFolder() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Chọn thư mục chứa driver giải nén hoặc file .inf (trên USB / ổ đĩa)");
        chooser.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File selected = chooser.getSelectedFile();
        if (selected == null) {
            return;
        }

        installUsbBtn.setEnabled(false);
        Path targetPath = selected.toPath();
        appendLog("Đang cài đặt driver từ: " + targetPath + "...");

        new SwingWorker<DriverInstallResult, Void>() {
            @Override
            protected DriverInstallResult doInBackground() {
                return driverService.installFromLocalFolder(targetPath);
            }

            @Override
            protected void done() {
                installUsbBtn.setEnabled(true);
                try {
                    DriverInstallResult res = get();
                    appendLog(res.summary());
                    if (!res.rawOutput().isBlank()) {
                        appendLog(res.rawOutput());
                    }
                    if (res.rebootRequired()) {
                        JOptionPane.showMessageDialog(DriverTab.this, res.summary(),
                                "Cần khởi động lại", JOptionPane.INFORMATION_MESSAGE);
                    }
                    if (res.success()) {
                        scanDrivers();
                    }
                } catch (Exception ex) {
                    appendLog("Lỗi cài driver local: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void openVendorWebsite() {
        DriverDeviceItem item = getSelectedDevice();
        if (item != null && !item.primaryHardwareId().isBlank()) {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(item.primaryHardwareId()), null);
        }
        SystemOverview ov = cachedOverview;
        if (ov == null) {
            ov = systemInfoService.collectAll(null).overview();
            cachedOverview = ov;
        }
        String url = DriverService.buildVendorDriverUrl(item, ov);
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(url));
                appendLog("Đã copy Hardware ID" + (item != null ? " (" + item.primaryHardwareId() + ")" : "")
                        + " và mở trang tải driver: " + url);
            } else {
                JOptionPane.showMessageDialog(this, "Mở link sau để tải driver:\n" + url);
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this, "Không mở được trình duyệt (" + ex.getMessage() + ").\nLink: " + url);
        }
    }

    private void appendLog(String msg) {
        logArea.append(msg + "\n");
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }
}
