package com.laptopchecker.ui;

import com.laptopchecker.model.LockAndPaperworkInfo;
import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.SecurityAndPaperworkService;
import com.laptopchecker.service.SystemInfoService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.net.URI;

public final class PaperworkAndLockTab extends JPanel {
    private final SecurityAndPaperworkService service = new SecurityAndPaperworkService();
    private final SystemInfoService systemInfoService = new SystemInfoService();

    private final JButton scanButton = new JButton("Kiểm tra Giấy tờ & Khóa máy");
    private final JButton copyAndOpenWarrantyBtn = new JButton("Copy Serial & Mở trang Bảo hành/Cấu hình gốc");
    private final JLabel statusLabel = new JLabel("Nhấn nút để kiểm tra Serial, MDM/Intune, Autopilot, BitLocker, Computrace và BIOS Password.");

    private final DefaultTableModel infoModel = new DefaultTableModel(
            new Object[]{"Thông tin Giấy tờ / Model", "Chi tiết"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final DefaultTableModel lockModel = new DefaultTableModel(
            new Object[]{"Trạng thái", "Hạng mục khóa / Quản lý", "Kết quả", "Giải thích & Khuyến nghị"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final JTextArea notesArea = new JTextArea(4, 80);

    private SystemOverview cachedOverview;
    private LockAndPaperworkInfo currentResult;

    public PaperworkAndLockTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanButton.setFont(UiTheme.boldFont(scanButton));
        scanButton.addActionListener(e -> runInspection());
        copyAndOpenWarrantyBtn.setEnabled(false);
        copyAndOpenWarrantyBtn.addActionListener(e -> copySerialAndOpenBrowser());

        topBar.add(scanButton);
        topBar.add(copyAndOpenWarrantyBtn);
        topBar.add(statusLabel);
        add(topBar, BorderLayout.NORTH);

        JTable infoTable = new JTable(infoModel);
        infoTable.setRowHeight(25);
        infoTable.getColumnModel().getColumn(0).setPreferredWidth(220);
        infoTable.getColumnModel().getColumn(0).setMaxWidth(260);
        infoTable.getColumnModel().getColumn(1).setPreferredWidth(680);

        JTable lockTable = new JTable(lockModel);
        lockTable.setRowHeight(28);
        lockTable.getColumnModel().getColumn(0).setPreferredWidth(120);
        lockTable.getColumnModel().getColumn(0).setMaxWidth(150);
        lockTable.getColumnModel().getColumn(0).setCellRenderer(UiTheme.severityCellRenderer());
        lockTable.getColumnModel().getColumn(1).setPreferredWidth(200);
        lockTable.getColumnModel().getColumn(2).setPreferredWidth(220);
        lockTable.getColumnModel().getColumn(3).setPreferredWidth(460);

        JPanel topPanel = new JPanel(new BorderLayout());
        topPanel.setBorder(BorderFactory.createTitledBorder("Thông tin máy & Tra cứu Serial / Cấu hình gốc"));
        topPanel.add(new JScrollPane(infoTable), BorderLayout.CENTER);

        JPanel midPanel = new JPanel(new BorderLayout());
        midPanel.setBorder(BorderFactory.createTitledBorder("Cảnh báo Khóa máy, MDM / Intune, Autopilot & BIOS Password"));
        midPanel.add(new JScrollPane(lockTable), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, topPanel, midPanel);
        split.setResizeWeight(0.42);
        add(split, BorderLayout.CENTER);

        notesArea.setEditable(false);
        notesArea.setLineWrap(true);
        notesArea.setWrapStyleWord(true);
        JScrollPane noteScroll = new JScrollPane(notesArea);
        noteScroll.setBorder(BorderFactory.createTitledBorder("Cảnh báo chi tiết"));
        add(noteScroll, BorderLayout.SOUTH);
    }

    public void updateCachedOverview(SystemOverview overview) {
        this.cachedOverview = overview;
    }

    public void runInspection() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang kiểm tra SMBIOS, dsregcmd, Registry MDM/Autopilot, BitLocker, WMI BIOS...");

        new SwingWorker<LockAndPaperworkInfo, Void>() {
            @Override
            protected LockAndPaperworkInfo doInBackground() {
                SystemOverview ov = cachedOverview;
                if (ov == null) {
                    ov = systemInfoService.collectAll(null).overview();
                    cachedOverview = ov;
                }
                return service.inspect(ov);
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    currentResult = get();
                    renderResult(currentResult);
                    copyAndOpenWarrantyBtn.setEnabled(currentResult.warrantyUrl() != null && !currentResult.warrantyUrl().isBlank());
                    statusLabel.setText("Hoàn tất kiểm tra Giấy tờ & Khóa máy.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi kiểm tra: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void renderResult(LockAndPaperworkInfo info) {
        infoModel.setRowCount(0);
        lockModel.setRowCount(0);
        notesArea.setText("");

        infoModel.addRow(new Object[]{"Hãng sản xuất", info.manufacturer()});
        infoModel.addRow(new Object[]{"Model / SKU", info.model() + (info.sku().isBlank() ? "" : " (SKU: " + info.sku() + ")")});
        infoModel.addRow(new Object[]{"Serial Number / Service Tag", info.serialNumber().isBlank() ? "N/A" : info.serialNumber()});
        infoModel.addRow(new Object[]{"Khớp DB Offline",
                info.matchedLaptopName() + (info.matchedReleaseYear() != null ? " (Đời ~" + info.matchedReleaseYear() + ")" : "")});
        infoModel.addRow(new Object[]{"Dải cấu hình gốc tham khảo", info.expectedSpecSummary()});
        infoModel.addRow(new Object[]{"Tra nhanh Online", info.onlineWarrantyNote()});
        infoModel.addRow(new Object[]{"Link tra cứu hãng", info.warrantyUrl()});

        addLockRow(info.mdmIntune());
        addLockRow(info.autopilot());
        addLockRow(info.azureOrDomainJoin());
        addLockRow(info.computrace());
        addLockRow(info.bitlocker());
        addLockRow(info.biosPassword());

        if (info.rawNotes() != null && !info.rawNotes().isEmpty()) {
            for (String n : info.rawNotes()) {
                notesArea.append("• " + n + "\n");
            }
        } else {
            notesArea.setText("Không phát hiện khóa quản lý doanh nghiệp (MDM/Intune/Autopilot) trong Windows. Lưu ý vẫn kiểm tra thủ công BIOS Password khi khởi động lại nếu hãng không hỗ trợ WMI.");
        }
    }

    private void addLockRow(LockAndPaperworkInfo.LockItem item) {
        if (item == null) {
            return;
        }
        lockModel.addRow(new Object[]{item.severity(), item.name(), item.statusText(), item.detail()});
    }

    private void copySerialAndOpenBrowser() {
        if (currentResult == null) {
            return;
        }
        if (currentResult.serialNumber() != null && !currentResult.serialNumber().isBlank()) {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(currentResult.serialNumber()), null);
        }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI.create(currentResult.warrantyUrl()));
                statusLabel.setText("Đã copy Serial '" + currentResult.serialNumber() + "' và mở trang tra cứu hãng.");
            } else {
                JOptionPane.showMessageDialog(this,
                        "Serial đã copy: " + currentResult.serialNumber() + "\nLink: " + currentResult.warrantyUrl());
            }
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                    "Không tự mở được trình duyệt (" + ex.getMessage() + ").\nSerial đã copy: "
                            + currentResult.serialNumber() + "\nLink: " + currentResult.warrantyUrl());
        }
    }
}
