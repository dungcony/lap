package com.laptopchecker.ui;

import com.laptopchecker.model.SystemOverview;
import com.laptopchecker.service.SystemInfoService;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.WindowConstants;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public final class MainFrame extends JFrame {
    private final JLabel headerSummaryLabel = new JLabel("Thiết bị: Đang chờ quét tổng quan...");
    private final JLabel adminBadgeLabel = new JLabel();
    private final JButton themeToggleBtn = new JButton("Chế độ Sáng");

    private final StressAndMiningTab stressTab = new StressAndMiningTab();
    private final StorageTab storageTab = new StorageTab();
    private final BatteryTab batteryTab = new BatteryTab();
    private final DisplayTab displayTab = new DisplayTab();
    private final PeripheralsTab peripheralsTab = new PeripheralsTab();
    private final PaperworkAndLockTab paperworkTab = new PaperworkAndLockTab();
    private final DriverTab driverTab = new DriverTab();
    private final OverviewTab overviewTab;

    public MainFrame() {
        super("Laptop & PC Checker — Kiểm tra phần cứng, Anti-Fake, Stress & Khóa máy");
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1120, 740));
        setSize(1240, 820);
        setLocationRelativeTo(null);

        this.overviewTab = new OverviewTab(this::onOverviewScanned);

        JPanel root = new JPanel(new BorderLayout(0, 0));
        root.add(buildHeaderBar(), BorderLayout.NORTH);

        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(tabs.getFont().deriveFont(Font.BOLD, 13f));
        tabs.addTab("1. Tổng quan & Tương thích", overviewTab);
        tabs.addTab("2. Ổ cứng / SSD", storageTab);
        tabs.addTab("3. Pin", batteryTab);
        tabs.addTab("4. CPU/GPU/RAM & Stress", stressTab);
        tabs.addTab("5. Màn hình", displayTab);
        tabs.addTab("6. Ngoại vi", peripheralsTab);
        tabs.addTab("7. Giấy tờ & Khóa máy", paperworkTab);
        tabs.addTab("8. Driver (Kiểm tra & Cài)", driverTab);

        tabs.addChangeListener(e -> {
            boolean periActive = tabs.getSelectedComponent() == peripheralsTab;
            if (!periActive) {
                peripheralsTab.setKeyboardActive(false);
            }
        });

        root.add(tabs, BorderLayout.CENTER);
        setContentPane(root);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                stressTab.stopIfRunning();
                peripheralsTab.cleanup();
            }
        });
    }

    private JPanel buildHeaderBar() {
        JPanel header = new JPanel(new BorderLayout(10, 6));
        header.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        JLabel title = new JLabel("Laptop & PC Checker");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 16f));
        left.add(title);
        left.add(headerSummaryLabel);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        adminBadgeLabel.setFont(UiTheme.boldFont(adminBadgeLabel));
        right.add(adminBadgeLabel);

        themeToggleBtn.addActionListener(e -> {
            UiTheme.toggleTheme(this);
            themeToggleBtn.setText(UiTheme.isDarkMode() ? "Chế độ Sáng" : "Chế độ Tối");
        });
        right.add(themeToggleBtn);

        header.add(left, BorderLayout.WEST);
        header.add(right, BorderLayout.EAST);
        return header;
    }

    private void onOverviewScanned(SystemInfoService.HardwareSnapshotBundle bundle) {
        if (bundle == null) {
            return;
        }
        SystemOverview ov = bundle.overview();
        headerSummaryLabel.setText(String.format("[%s] %s %s | SN: %s",
                ov.deviceType().labelVi(),
                ov.manufacturer(),
                ov.model(),
                ov.serialNumber().isBlank() ? "N/A" : ov.serialNumber()));

        if (ov.runningAsAdmin()) {
            adminBadgeLabel.setText("Admin (UAC): ĐÃ BẬT");
            adminBadgeLabel.setForeground(new Color(76, 195, 115));
        } else {
            adminBadgeLabel.setText("Chưa có quyền Admin (một số cảm biến/SMART có thể hạn chế)");
            adminBadgeLabel.setForeground(new Color(245, 185, 66));
        }

        batteryTab.updateCachedOverview(ov);
        stressTab.updateCachedSystemBundle(bundle);
        paperworkTab.updateCachedOverview(ov);
        driverTab.updateCachedOverview(ov);
    }
}
