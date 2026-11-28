package com.laptopchecker.ui;

import com.laptopchecker.model.DisplayInfo;
import com.laptopchecker.service.DisplayService;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JWindow;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Locale;

public final class DisplayTab extends JPanel {
    private enum TestPattern {
        RED("Đỏ (Kiểm tra điểm chết sáng/tối)", Color.RED),
        GREEN("Xanh lá (Kiểm tra điểm chết)", Color.GREEN),
        BLUE("Xanh dương (Kiểm tra điểm chết)", Color.BLUE),
        BLACK("Đen hoàn toàn (Kiểm tra hở sáng & điểm sáng)", Color.BLACK),
        WHITE("Trắng hoàn toàn (Kiểm tra ám màu, ố vàng & điểm chết)", Color.WHITE),
        GRAY50("Xám 50% (Kiểm tra burn-in / lưu ảnh & độ đều màu)", new Color(128, 128, 128)),
        GRADIENT("Dải màu Gradient (Kiểm tra độ mịn chuyển sắc)", Color.DARK_GRAY),
        GRID("Lưới kẻ & Chữ sắc nét (Kiểm tra độ nét / scale)", Color.BLACK);

        final String description;
        final Color solidColor;

        TestPattern(String description, Color solidColor) {
            this.description = description;
            this.solidColor = solidColor;
        }
    }

    private final DisplayService displayService = new DisplayService();
    private final JButton scanButton = new JButton("Đọc thông số Màn hình (EDID)");
    private final JLabel statusLabel = new JLabel("Nhấn nút để đọc thông số panel màn hình và sử dụng các bài test toàn màn hình.");

    private final DefaultTableModel infoTableModel = new DefaultTableModel(
            new Object[]{"Màn hình", "Model Panel (EDID)", "Hãng Panel", "Năm/Tuần SX", "Độ phân giải & Hz", "Bit màu", "Kích thước", "Độ sáng"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final DefaultTableModel checklistModel = new DefaultTableModel(
            new Object[]{"Hạng mục kiểm tra bằng mắt", "Kết quả", "Ghi chú thực tế"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return column >= 1;
        }
    };

    public DisplayTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanButton.setFont(UiTheme.boldFont(scanButton));
        scanButton.addActionListener(e -> scanDisplays());
        topBar.add(scanButton);
        topBar.add(statusLabel);
        add(topBar, BorderLayout.NORTH);

        JTable infoTable = new JTable(infoTableModel);
        infoTable.setRowHeight(26);
        JScrollPane infoScroll = new JScrollPane(infoTable);
        infoScroll.setBorder(BorderFactory.createTitledBorder("Thông số kỹ thuật Màn hình (EDID / DisplayMode)"));

        JPanel testButtonsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
        testButtonsPanel.setBorder(BorderFactory.createTitledBorder("Kiểm tra toàn màn hình (ESC để thoát, Space / Click để chuyển màu, H để ẩn hướng dẫn)"));

        JButton cycleBtn = new JButton("Chạy tuần tự tất cả bài test");
        cycleBtn.setFont(UiTheme.boldFont(cycleBtn));
        cycleBtn.addActionListener(e -> openFullscreenTest(0));
        testButtonsPanel.add(cycleBtn);

        TestPattern[] patterns = TestPattern.values();
        String[] shortNames = {"Đỏ", "Xanh lá", "Xanh dương", "Đen (Hở sáng)", "Trắng (Ám màu)", "Xám 50% (Burn-in)", "Gradient", "Lưới kẻ"};
        for (int i = 0; i < patterns.length; i++) {
            int idx = i;
            JButton btn = new JButton(shortNames[i]);
            btn.addActionListener(e -> openFullscreenTest(idx));
            testButtonsPanel.add(btn);
        }

        checklistModel.addRow(new Object[]{"Điểm chết / Điểm kẹt màu (Dead/Stuck Pixels)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Ám màu / Ố vàng / Loang màu (Color Tint)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Hở sáng viền (Backlight Bleed - nền Đen)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Burn-in / Lưu ảnh (nền Xám 50%)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Độ sáng tối đa & Phím tăng giảm sáng", "Chưa kiểm tra", ""});

        JTable checkTable = new JTable(checklistModel);
        checkTable.setRowHeight(28);
        JComboBox<String> statusEditor = new JComboBox<>(new String[]{"Chưa kiểm tra", "ĐẠT", "CẢNH BÁO", "LỖI"});
        checkTable.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(statusEditor));
        checkTable.getColumnModel().getColumn(0).setPreferredWidth(320);
        checkTable.getColumnModel().getColumn(1).setPreferredWidth(140);
        checkTable.getColumnModel().getColumn(2).setPreferredWidth(420);

        JPanel checkPanel = new JPanel(new BorderLayout(8, 8));
        checkPanel.setBorder(BorderFactory.createTitledBorder("Đánh giá trực quan người kiểm tra"));
        checkPanel.add(testButtonsPanel, BorderLayout.NORTH);
        checkPanel.add(new JScrollPane(checkTable), BorderLayout.CENTER);

        JPanel centerWrap = new JPanel(new BorderLayout(8, 8));
        centerWrap.add(infoScroll, BorderLayout.NORTH);
        centerWrap.add(checkPanel, BorderLayout.CENTER);
        infoScroll.setPreferredSize(new java.awt.Dimension(800, 140));
        add(centerWrap, BorderLayout.CENTER);
    }

    public void scanDisplays() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang đọc thông số EDID màn hình...");
        new SwingWorker<List<DisplayInfo>, Void>() {
            @Override
            protected List<DisplayInfo> doInBackground() {
                return displayService.inspectDisplays();
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    List<DisplayInfo> list = get();
                    infoTableModel.setRowCount(0);
                    for (DisplayInfo d : list) {
                        infoTableModel.addRow(new Object[]{
                                d.deviceName(),
                                d.panelModel(),
                                d.manufacturerCode(),
                                d.manufactureYear() > 0 ? d.manufactureYear() + " (Tuần " + d.manufactureWeek() + ")" : "N/A",
                                d.resolutionFormatted(),
                                d.bitDepth() + "-bit",
                                d.diagonalInches() > 0
                                        ? String.format(Locale.ROOT, "%.1f\" (%dx%d cm)", d.diagonalInches(), d.physicalWidthCm(), d.physicalHeightCm())
                                        : "N/A",
                                d.currentBrightnessPct() != null ? d.currentBrightnessPct() + "%" : "N/A"
                        });
                    }
                    statusLabel.setText("Tìm thấy " + list.size() + " màn hình.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi đọc thông số màn hình: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private void openFullscreenTest(int initialIndex) {
        GraphicsDevice gd = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice();
        Rectangle bounds = gd.getDefaultConfiguration().getBounds();

        JWindow win = new JWindow(SwingUtilities.getWindowAncestor(this));
        win.setAlwaysOnTop(true);
        win.setBounds(bounds);

        final int[] index = { initialIndex };
        final boolean[] showOverlay = { true };
        TestPattern[] patterns = TestPattern.values();

        JPanel canvas = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                TestPattern p = patterns[index[0]];
                int w = getWidth();
                int h = getHeight();

                if (p == TestPattern.GRADIENT) {
                    int rowH = h / 4;
                    g2.setPaint(new GradientPaint(0, 0, Color.BLACK, w, 0, Color.WHITE));
                    g2.fillRect(0, 0, w, rowH);
                    g2.setPaint(new GradientPaint(0, 0, Color.BLACK, w, 0, Color.RED));
                    g2.fillRect(0, rowH, w, rowH);
                    g2.setPaint(new GradientPaint(0, 0, Color.BLACK, w, 0, Color.GREEN));
                    g2.fillRect(0, rowH * 2, w, rowH);
                    g2.setPaint(new GradientPaint(0, 0, Color.BLACK, w, 0, Color.BLUE));
                    g2.fillRect(0, rowH * 3, w, h - rowH * 3);
                } else if (p == TestPattern.GRID) {
                    g2.setColor(Color.BLACK);
                    g2.fillRect(0, 0, w, h);
                    g2.setColor(new Color(90, 90, 90));
                    for (int x = 0; x < w; x += 40) g2.drawLine(x, 0, x, h);
                    for (int y = 0; y < h; y += 40) g2.drawLine(0, y, w, y);
                    g2.setColor(Color.WHITE);
                    g2.drawRect(0, 0, w - 1, h - 1);
                    g2.drawLine(0, 0, w, h);
                    g2.drawLine(w, 0, 0, h);
                    g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 18));
                    g2.drawString("KIỂM TRA ĐỘ SẮC NÉT VĂN BẢN & CĂN LỀ - 1234567890", 40, h / 2 - 12);
                } else {
                    g2.setColor(p.solidColor);
                    g2.fillRect(0, 0, w, h);
                }

                if (showOverlay[0]) {
                    g2.setColor(new Color(0, 0, 0, 165));
                    g2.fillRoundRect(16, 16, 520, 48, 10, 10);
                    g2.setColor(Color.WHITE);
                    g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 13));
                    g2.drawString((index[0] + 1) + "/" + patterns.length + ": " + p.description, 28, 36);
                    g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
                    g2.drawString("Click / Space / Phải: Tiếp | Trái: Lùi | H: Ẩn/Hiện thanh này | ESC: Thoát", 28, 54);
                }
                g2.dispose();
            }
        };

        canvas.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (SwingUtilities.isRightMouseButton(e)) {
                    win.dispose();
                } else {
                    index[0] = (index[0] + 1) % patterns.length;
                    canvas.repaint();
                }
            }
        });

        bindKey(canvas, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "close", win::dispose);
        bindKey(canvas, KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, 0), "next", () -> {
            index[0] = (index[0] + 1) % patterns.length;
            canvas.repaint();
        });
        bindKey(canvas, KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, 0), "nextArrow", () -> {
            index[0] = (index[0] + 1) % patterns.length;
            canvas.repaint();
        });
        bindKey(canvas, KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, 0), "prevArrow", () -> {
            index[0] = (index[0] - 1 + patterns.length) % patterns.length;
            canvas.repaint();
        });
        bindKey(canvas, KeyStroke.getKeyStroke(KeyEvent.VK_H, 0), "toggleHint", () -> {
            showOverlay[0] = !showOverlay[0];
            canvas.repaint();
        });

        win.setContentPane(canvas);
        win.setVisible(true);
        canvas.requestFocusInWindow();
    }

    private static void bindKey(JComponent comp, KeyStroke ks, String name, Runnable action) {
        comp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
        comp.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }
}
