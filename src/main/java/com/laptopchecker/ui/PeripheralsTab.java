package com.laptopchecker.ui;

import com.laptopchecker.model.PeripheralModels;
import com.laptopchecker.service.PeripheralService;

import javax.swing.BorderFactory;
import javax.swing.DefaultCellEditor;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.table.DefaultTableModel;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.image.BufferedImage;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PeripheralsTab extends JPanel {
    private final PeripheralService peripheralService = new PeripheralService();

    private final JButton scanButton = new JButton("Quét Thiết bị, Wi-Fi & Driver");
    private final JLabel statusLabel = new JLabel("Nhấn nút để kiểm tra trạng thái driver và sử dụng các bài test tương tác.");
    private final JLabel wifiLabel = new JLabel("Wi-Fi: Chưa quét");

    private final DefaultTableModel deviceTableModel = new DefaultTableModel(
            new Object[]{"Đánh giá", "Nhóm", "Tên thiết bị", "Trạng thái Device Manager", "Hardware ID"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };

    private final DefaultTableModel checklistModel = new DefaultTableModel(
            new Object[]{"Ngoại vi", "Kết quả", "Ghi chú"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return column >= 1;
        }
    };

    private final KeyboardTesterPanel keyboardPanel = new KeyboardTesterPanel();

    private volatile byte[] recordedMicAudio;
    private final AtomicBoolean micCancelled = new AtomicBoolean(false);
    private PeripheralService.CameraStreamSession cameraSession;
    private Timer usbPollTimer;
    private Set<String> lastUsbSnapshot = new LinkedHashSet<>();

    public PeripheralsTab() {
        setLayout(new BorderLayout(10, 10));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        scanButton.setFont(UiTheme.boldFont(scanButton));
        scanButton.addActionListener(e -> scanPeripherals());
        topBar.add(scanButton);
        topBar.add(statusLabel);
        topBar.add(wifiLabel);
        add(topBar, BorderLayout.NORTH);

        JTable deviceTable = new JTable(deviceTableModel);
        deviceTable.setRowHeight(24);
        deviceTable.getColumnModel().getColumn(0).setPreferredWidth(100);
        deviceTable.getColumnModel().getColumn(0).setCellRenderer(UiTheme.severityCellRenderer());
        deviceTable.getColumnModel().getColumn(1).setPreferredWidth(120);
        deviceTable.getColumnModel().getColumn(2).setPreferredWidth(320);

        JScrollPane devScroll = new JScrollPane(deviceTable);
        devScroll.setBorder(BorderFactory.createTitledBorder("Trạng thái thiết bị & Driver (Device Manager)"));
        devScroll.setPreferredSize(new Dimension(900, 150));

        JTabbedPane interactiveTabs = new JTabbedPane();
        interactiveTabs.addTab("Bàn phím", keyboardPanel);
        interactiveTabs.addTab("Touchpad & Chuột", buildTouchpadPanel());
        interactiveTabs.addTab("Loa & Micro", buildAudioPanel());
        interactiveTabs.addTab("Webcam", buildWebcamPanel());
        interactiveTabs.addTab("Cổng USB (Plug & Detect)", buildUsbPanel());
        interactiveTabs.addChangeListener(e -> {
            boolean kbSelected = interactiveTabs.getSelectedComponent() == keyboardPanel;
            keyboardPanel.setActiveListening(kbSelected);
        });

        checklistModel.addRow(new Object[]{"Bàn phím (không liệt/kẹt phím)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Touchpad / Chuột trái-phải / Cuộn", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Loa (Kênh Trái & Phải rõ, không rè)", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Micro thu âm", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Webcam", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Các cổng USB trên thân máy", "Chưa kiểm tra", ""});
        checklistModel.addRow(new Object[]{"Wi-Fi & Bluetooth", "Chưa kiểm tra", ""});

        JTable checkTable = new JTable(checklistModel);
        checkTable.setRowHeight(24);
        JComboBox<String> editor = new JComboBox<>(new String[]{"Chưa kiểm tra", "ĐẠT", "CẢNH BÁO", "LỖI"});
        checkTable.getColumnModel().getColumn(1).setCellEditor(new DefaultCellEditor(editor));
        JScrollPane checkScroll = new JScrollPane(checkTable);
        checkScroll.setBorder(BorderFactory.createTitledBorder("Bảng tổng hợp Đạt/Lỗi ngoại vi"));
        checkScroll.setPreferredSize(new Dimension(900, 130));

        JSplitPane upperSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, devScroll, interactiveTabs);
        upperSplit.setResizeWeight(0.28);

        JSplitPane mainSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, upperSplit, checkScroll);
        mainSplit.setResizeWeight(0.75);
        add(mainSplit, BorderLayout.CENTER);
    }

    public void setKeyboardActive(boolean active) {
        keyboardPanel.setActiveListening(active);
    }

    public void cleanup() {
        keyboardPanel.setActiveListening(false);
        micCancelled.set(true);
        stopCamera();
        stopUsbMonitor();
    }

    public void scanPeripherals() {
        scanButton.setEnabled(false);
        statusLabel.setText("Đang quét PnP devices, Wi-Fi và USB controllers...");
        new SwingWorker<PeripheralModels.PeripheralScanResult, Void>() {
            @Override
            protected PeripheralModels.PeripheralScanResult doInBackground() {
                return peripheralService.scanPeripherals();
            }

            @Override
            protected void done() {
                scanButton.setEnabled(true);
                try {
                    PeripheralModels.PeripheralScanResult res = get();
                    deviceTableModel.setRowCount(0);
                    for (PeripheralModels.PnpDeviceStatus d : res.devices()) {
                        deviceTableModel.addRow(new Object[]{
                                d.severity(), d.category(), d.name(), d.status(), d.driverVersion()
                        });
                    }
                    PeripheralModels.WifiStatus w = res.wifi();
                    if (w.adapterPresent()) {
                        wifiLabel.setText(String.format("Wi-Fi: %s | %s | Sóng: %s%% | %s",
                                w.adapterName(),
                                w.radioType().isBlank() ? w.state() : w.radioType(),
                                w.signalPercent() != null ? w.signalPercent() : "--",
                                w.ssid().isBlank() ? w.state() : "SSID: " + w.ssid()));
                    } else {
                        wifiLabel.setText("Wi-Fi: " + w.state());
                    }
                    statusLabel.setText("Đã quét " + res.devices().size() + " thiết bị ngoại vi.");
                } catch (Exception ex) {
                    statusLabel.setText("Lỗi quét ngoại vi: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private JPanel buildTouchpadPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        final int[] leftCount = {0};
        final int[] rightCount = {0};
        final int[] midCount = {0};
        final int[] scrollSum = {0};
        final List<Point> trail = new ArrayList<>();

        JLabel stats = new JLabel("Chuột Trái: 0 | Chuột Phải: 0 | Chuột Giữa: 0 | Cuộn: 0");
        JButton resetBtn = new JButton("Xóa vết & Đặt lại");

        JPanel pad = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(UiTheme.isDarkMode() ? new Color(36, 40, 48) : new Color(245, 247, 250));
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(new Color(70, 175, 255));
                g2.setStroke(new BasicStroke(2.2f));
                for (int i = 1; i < trail.size(); i++) {
                    Point p1 = trail.get(i - 1);
                    Point p2 = trail.get(i);
                    if (p1 != null && p2 != null) {
                        g2.drawLine(p1.x, p1.y, p2.x, p2.y);
                    }
                }
                g2.setColor(Color.GRAY);
                g2.drawString("Rê touchpad/chuột, nhấn trái/phải/giữa và cuộn 2 ngón tại vùng này", 14, 22);
                g2.dispose();
            }
        };

        Runnable updateStats = () -> stats.setText(String.format(
                "Chuột Trái: %d | Chuột Phải: %d | Chuột Giữa: %d | Cuộn (Wheel): %d",
                leftCount[0], rightCount[0], midCount[0], scrollSum[0]));

        pad.addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                trail.add(e.getPoint());
                if (trail.size() > 300) trail.remove(0);
                pad.repaint();
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                trail.add(e.getPoint());
                if (trail.size() > 300) trail.remove(0);
                pad.repaint();
            }
        });
        pad.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e)) leftCount[0]++;
                else if (SwingUtilities.isRightMouseButton(e)) rightCount[0]++;
                else if (SwingUtilities.isMiddleMouseButton(e)) midCount[0]++;
                updateStats.run();
            }
        });
        pad.addMouseWheelListener(e -> {
            scrollSum[0] += e.getWheelRotation();
            updateStats.run();
        });

        resetBtn.addActionListener(e -> {
            leftCount[0] = rightCount[0] = midCount[0] = scrollSum[0] = 0;
            trail.clear();
            updateStats.run();
            pad.repaint();
        });

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        top.add(resetBtn);
        top.add(stats);
        panel.add(top, BorderLayout.NORTH);
        panel.add(pad, BorderLayout.CENTER);
        return panel;
    }

    private JPanel buildAudioPanel() {
        JPanel panel = new JPanel(new BorderLayout(10, 10));
        panel.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel speakerBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        speakerBox.setBorder(BorderFactory.createTitledBorder("Kiểm tra Loa (Âm thanh trái / phải / stereo)"));
        JButton leftBtn = new JButton("Phát Loa Trái");
        JButton rightBtn = new JButton("Phát Loa Phải");
        JButton stereoBtn = new JButton("Phát Cả 2 Loa");
        JLabel spkStatus = new JLabel("Sẵn sàng");

        leftBtn.addActionListener(e -> playTone(PeripheralService.SpeakerChannel.LEFT, spkStatus));
        rightBtn.addActionListener(e -> playTone(PeripheralService.SpeakerChannel.RIGHT, spkStatus));
        stereoBtn.addActionListener(e -> playTone(PeripheralService.SpeakerChannel.STEREO, spkStatus));
        speakerBox.add(leftBtn);
        speakerBox.add(rightBtn);
        speakerBox.add(stereoBtn);
        speakerBox.add(spkStatus);

        JPanel micBox = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 8));
        micBox.setBorder(BorderFactory.createTitledBorder("Kiểm tra Micro (Thu âm 5 giây & Nghe lại)"));
        JButton recBtn = new JButton("Thu âm Mic (5s)");
        JButton playRecBtn = new JButton("Nghe lại bản thu");
        playRecBtn.setEnabled(false);
        JProgressBar vuMeter = new JProgressBar(0, 100);
        vuMeter.setStringPainted(true);
        vuMeter.setString("Mức âm lượng Mic: 0%");
        JLabel micStatus = new JLabel("Nhấn Thu âm và nói thử vào micro.");

        recBtn.addActionListener(e -> {
            recBtn.setEnabled(false);
            playRecBtn.setEnabled(false);
            micCancelled.set(false);
            micStatus.setText("Đang thu âm trong 5 giây...");
            new SwingWorker<byte[], Void>() {
                @Override
                protected byte[] doInBackground() throws Exception {
                    return peripheralService.recordMicrophone(5000, micCancelled,
                            level -> SwingUtilities.invokeLater(() -> {
                                vuMeter.setValue(level);
                                vuMeter.setString("Âm lượng Mic: " + level + "%");
                            }));
                }

                @Override
                protected void done() {
                    recBtn.setEnabled(true);
                    try {
                        recordedMicAudio = get();
                        playRecBtn.setEnabled(recordedMicAudio != null && recordedMicAudio.length > 0);
                        micStatus.setText("Đã thu xong (" + (recordedMicAudio != null ? recordedMicAudio.length / 1024 : 0) + " KB). Bấm 'Nghe lại bản thu'.");
                    } catch (Exception ex) {
                        micStatus.setText("Lỗi Micro: " + ex.getMessage());
                    }
                }
            }.execute();
        });

        playRecBtn.addActionListener(e -> {
            byte[] data = recordedMicAudio;
            if (data == null || data.length == 0) return;
            playRecBtn.setEnabled(false);
            micStatus.setText("Đang phát lại bản thu...");
            new SwingWorker<Void, Void>() {
                @Override
                protected Void doInBackground() throws Exception {
                    peripheralService.playbackRecordedMic(data);
                    return null;
                }

                @Override
                protected void done() {
                    playRecBtn.setEnabled(true);
                    micStatus.setText("Phát lại hoàn tất.");
                }
            }.execute();
        });

        micBox.add(recBtn);
        micBox.add(playRecBtn);
        micBox.add(vuMeter);
        micBox.add(micStatus);

        JPanel stack = new JPanel(new BorderLayout(8, 8));
        stack.add(speakerBox, BorderLayout.NORTH);
        stack.add(micBox, BorderLayout.CENTER);
        panel.add(stack, BorderLayout.NORTH);
        return panel;
    }

    private void playTone(PeripheralService.SpeakerChannel ch, JLabel statusLbl) {
        statusLbl.setText("Đang phát âm thanh kênh " + ch + "...");
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                peripheralService.playSpeakerTestTone(ch);
                return null;
            }

            @Override
            protected void done() {
                try {
                    get();
                    statusLbl.setText("Đã phát xong kênh " + ch + ".");
                } catch (Exception ex) {
                    statusLbl.setText("Lỗi phát âm thanh: " + ex.getMessage());
                }
            }
        }.execute();
    }

    private JPanel buildWebcamPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JComboBox<PeripheralModels.CameraDevice> camCombo = new JComboBox<>();
        JButton refreshCamBtn = new JButton("Tìm Camera");
        JButton startCamBtn = new JButton("Bật Preview");
        JButton stopCamBtn = new JButton("Tắt Preview");
        stopCamBtn.setEnabled(false);
        JLabel camStatus = new JLabel("Nhấn 'Tìm Camera' rồi 'Bật Preview'.");
        JLabel videoView = new JLabel("Chưa bật Webcam", SwingConstants.CENTER);
        videoView.setPreferredSize(new Dimension(480, 220));
        videoView.setBorder(BorderFactory.createLineBorder(Color.GRAY));

        refreshCamBtn.addActionListener(e -> {
            camStatus.setText("Đang quét camera...");
            new SwingWorker<List<PeripheralModels.CameraDevice>, Void>() {
                @Override
                protected List<PeripheralModels.CameraDevice> doInBackground() {
                    return peripheralService.listCameras();
                }

                @Override
                protected void done() {
                    try {
                        List<PeripheralModels.CameraDevice> cams = get();
                        camCombo.removeAllItems();
                        for (PeripheralModels.CameraDevice c : cams) {
                            camCombo.addItem(c);
                        }
                        camStatus.setText(cams.isEmpty() ? "Không tìm thấy camera nào." : "Tìm thấy " + cams.size() + " camera.");
                    } catch (Exception ex) {
                        camStatus.setText("Lỗi tìm camera: " + ex.getMessage());
                    }
                }
            }.execute();
        });

        startCamBtn.addActionListener(e -> {
            PeripheralModels.CameraDevice dev = (PeripheralModels.CameraDevice) camCombo.getSelectedItem();
            if (dev == null) {
                JOptionPane.showMessageDialog(panel, "Hãy bấm 'Tìm Camera' trước.");
                return;
            }
            stopCamera();
            startCamBtn.setEnabled(false);
            stopCamBtn.setEnabled(true);
            camStatus.setText("Đang mở " + dev + "...");
            cameraSession = peripheralService.startCameraStream(
                    dev.index(),
                    img -> SwingUtilities.invokeLater(() -> {
                        int vw = Math.max(160, videoView.getWidth());
                        int vh = Math.max(120, videoView.getHeight());
                        double scale = Math.min((double) vw / img.getWidth(), (double) vh / img.getHeight());
                        int dw = Math.max(1, (int) (img.getWidth() * scale));
                        int dh = Math.max(1, (int) (img.getHeight() * scale));
                        Image scaled = img.getScaledInstance(dw, dh, Image.SCALE_FAST);
                        videoView.setText("");
                        videoView.setIcon(new ImageIcon(scaled));
                        camStatus.setText("Đang phát: " + dev.name() + " (" + img.getWidth() + "x" + img.getHeight() + ")");
                    }),
                    err -> SwingUtilities.invokeLater(() -> {
                        camStatus.setText(err);
                        startCamBtn.setEnabled(true);
                        stopCamBtn.setEnabled(false);
                    })
            );
        });

        stopCamBtn.addActionListener(e -> {
            stopCamera();
            startCamBtn.setEnabled(true);
            stopCamBtn.setEnabled(false);
            videoView.setIcon(null);
            videoView.setText("Đã tắt Webcam");
            camStatus.setText("Đã tắt preview.");
        });

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        top.add(refreshCamBtn);
        top.add(camCombo);
        top.add(startCamBtn);
        top.add(stopCamBtn);
        top.add(camStatus);

        panel.add(top, BorderLayout.NORTH);
        panel.add(videoView, BorderLayout.CENTER);
        return panel;
    }

    private void stopCamera() {
        if (cameraSession != null) {
            cameraSession.close();
            cameraSession = null;
        }
    }

    private JPanel buildUsbPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JButton startBtn = new JButton("Bắt đầu theo dõi Plug & Detect USB");
        JButton stopBtn = new JButton("Dừng theo dõi");
        stopBtn.setEnabled(false);
        JLabel infoLbl = new JLabel("Cắm thử USB/chuột lần lượt vào từng cổng vật lý trên máy để xác nhận cổng hoạt động.");
        JTextArea logArea = new JTextArea(10, 70);
        logArea.setEditable(false);

        DateTimeFormatter tf = DateTimeFormatter.ofPattern("HH:mm:ss");

        startBtn.addActionListener(e -> {
            stopUsbMonitor();
            lastUsbSnapshot = peripheralService.snapshotConnectedUsbDevices();
            logArea.append("[" + LocalTime.now().format(tf) + "] Bắt đầu theo dõi (" + lastUsbSnapshot.size() + " thiết bị USB đang gắn sẵn).\n");
            for (String item : lastUsbSnapshot) {
                logArea.append("   • Hiện có: " + item + "\n");
            }

            usbPollTimer = new Timer(1200, evt -> {
                Set<String> current = peripheralService.snapshotConnectedUsbDevices();
                String now = LocalTime.now().format(tf);
                for (String dev : current) {
                    if (!lastUsbSnapshot.contains(dev)) {
                        logArea.append("[" + now + "] [+ ĐÃ CẮM] " + dev + "\n");
                    }
                }
                for (String dev : lastUsbSnapshot) {
                    if (!current.contains(dev)) {
                        logArea.append("[" + now + "] [- ĐÃ RÚT] " + dev + "\n");
                    }
                }
                lastUsbSnapshot = current;
                logArea.setCaretPosition(logArea.getDocument().getLength());
            });
            usbPollTimer.start();
            startBtn.setEnabled(false);
            stopBtn.setEnabled(true);
        });

        stopBtn.addActionListener(e -> {
            stopUsbMonitor();
            startBtn.setEnabled(true);
            stopBtn.setEnabled(false);
            logArea.append("[" + LocalTime.now().format(tf) + "] Đã dừng theo dõi USB.\n");
        });

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        top.add(startBtn);
        top.add(stopBtn);
        top.add(infoLbl);

        panel.add(top, BorderLayout.NORTH);
        panel.add(new JScrollPane(logArea), BorderLayout.CENTER);
        return panel;
    }

    private void stopUsbMonitor() {
        if (usbPollTimer != null) {
            usbPollTimer.stop();
            usbPollTimer = null;
        }
    }
}
