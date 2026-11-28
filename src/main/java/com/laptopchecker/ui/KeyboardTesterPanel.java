package com.laptopchecker.ui;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class KeyboardTesterPanel extends JPanel {
    private record KeyDef(String id, String label, int keyCode, int locationFilter, double xUnits, double yUnits, double wUnits) {
    }

    private final List<KeyDef> keys = buildLayout();
    private final Set<String> pressedNow = new HashSet<>();
    private final Set<String> testedKeys = new HashSet<>();
    private final JLabel statusLabel = new JLabel();
    private final JLabel lastKeyLabel = new JLabel("Phím vừa bấm: --");
    private final Canvas canvas = new Canvas();
    private KeyEventDispatcher dispatcher;

    public KeyboardTesterPanel() {
        setLayout(new BorderLayout(8, 8));
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 4));
        JButton resetBtn = new JButton("Đặt lại bàn phím");
        resetBtn.addActionListener(e -> {
            pressedNow.clear();
            testedKeys.clear();
            updateCount();
            canvas.repaint();
        });
        top.add(resetBtn);
        top.add(statusLabel);
        top.add(lastKeyLabel);
        add(top, BorderLayout.NORTH);

        add(canvas, BorderLayout.CENTER);

        JLabel note = new JLabel("Lưu ý: Phím Fn xử lý ở mức firmware EC nên không gửi mã phím tới Windows; hãy test Fn bằng tổ hợp Fn+F1..F12 hoặc tăng/giảm sáng.");
        add(note, BorderLayout.SOUTH);

        updateCount();
    }

    public void setActiveListening(boolean active) {
        KeyboardFocusManager kfm = KeyboardFocusManager.getCurrentKeyboardFocusManager();
        if (active && dispatcher == null) {
            dispatcher = e -> {
                if (!isShowing()) {
                    return false;
                }
                if (e.getID() == KeyEvent.KEY_PRESSED) {
                    handleKey(e, true);
                } else if (e.getID() == KeyEvent.KEY_RELEASED) {
                    handleKey(e, false);
                }
                return false;
            };
            kfm.addKeyEventDispatcher(dispatcher);
        } else if (!active && dispatcher != null) {
            kfm.removeKeyEventDispatcher(dispatcher);
            dispatcher = null;
        }
    }

    private void handleKey(KeyEvent e, boolean down) {
        int code = e.getKeyCode();
        int loc = e.getKeyLocation();
        String keyText = KeyEvent.getKeyText(code);
        lastKeyLabel.setText("Phím vừa bấm: " + keyText + " (Code " + code + ")");

        for (KeyDef k : keys) {
            if (k.keyCode() == code && (k.locationFilter() == 0 || k.locationFilter() == loc)) {
                if (down) {
                    pressedNow.add(k.id());
                    testedKeys.add(k.id());
                } else {
                    pressedNow.remove(k.id());
                    testedKeys.add(k.id());
                }
            }
        }
        updateCount();
        canvas.repaint();
    }

    private void updateCount() {
        statusLabel.setText("Đã kiểm tra: " + testedKeys.size() + " / " + keys.size() + " phím");
    }

    private final class Canvas extends JPanel {
        Canvas() {
            setPreferredSize(new Dimension(880, 270));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

            double totalUnitsW = 20.5;
            double totalUnitsH = 6.4;
            int pad = 8;
            double unitW = Math.max(20.0, (getWidth() - pad * 2.0) / totalUnitsW);
            double unitH = Math.max(20.0, (getHeight() - pad * 2.0) / totalUnitsH);
            double unit = Math.min(unitW, unitH);

            int offsetX = (int) Math.round((getWidth() - totalUnitsW * unit) / 2.0);
            int offsetY = (int) Math.round((getHeight() - totalUnitsH * unit) / 2.0);

            boolean dark = UiTheme.isDarkMode();
            g2.setFont(new Font(Font.SANS_SERIF, Font.BOLD, Math.max(9, (int) (unit * 0.25))));

            for (KeyDef k : keys) {
                int x = offsetX + (int) Math.round(k.xUnits() * unit) + 2;
                int y = offsetY + (int) Math.round(k.yUnits() * unit) + 2;
                int w = (int) Math.round(k.wUnits() * unit) - 4;
                int h = (int) Math.round(unit) - 4;

                Color fill;
                Color textCol;
                if (pressedNow.contains(k.id())) {
                    fill = new Color(56, 165, 255);
                    textCol = Color.WHITE;
                } else if (testedKeys.contains(k.id())) {
                    fill = dark ? new Color(46, 145, 85) : new Color(72, 185, 110);
                    textCol = Color.WHITE;
                } else {
                    fill = dark ? new Color(55, 60, 70) : new Color(235, 238, 242);
                    textCol = dark ? new Color(220, 225, 232) : new Color(35, 40, 50);
                }

                g2.setColor(fill);
                g2.fillRoundRect(x, y, w, h, 6, 6);
                g2.setColor(dark ? new Color(85, 92, 105) : new Color(180, 188, 200));
                g2.drawRoundRect(x, y, w, h, 6, 6);

                g2.setColor(textCol);
                int strW = g2.getFontMetrics().stringWidth(k.label());
                int tx = x + Math.max(2, (w - strW) / 2);
                int ty = y + (h + g2.getFontMetrics().getAscent()) / 2 - 2;
                g2.drawString(k.label(), tx, ty);
            }
            g2.dispose();
        }
    }

    private static List<KeyDef> buildLayout() {
        List<KeyDef> list = new ArrayList<>();
        int std = KeyEvent.KEY_LOCATION_STANDARD;
        int left = KeyEvent.KEY_LOCATION_LEFT;
        int right = KeyEvent.KEY_LOCATION_RIGHT;
        int num = KeyEvent.KEY_LOCATION_NUMPAD;

        // Function row
        add(list, "ESC", "Esc", KeyEvent.VK_ESCAPE, std, 0, 0, 1.0);
        int[] fKeys = {KeyEvent.VK_F1, KeyEvent.VK_F2, KeyEvent.VK_F3, KeyEvent.VK_F4,
                KeyEvent.VK_F5, KeyEvent.VK_F6, KeyEvent.VK_F7, KeyEvent.VK_F8,
                KeyEvent.VK_F9, KeyEvent.VK_F10, KeyEvent.VK_F11, KeyEvent.VK_F12};
        for (int i = 0; i < 12; i++) {
            double gap = (i >= 8 ? 0.5 : (i >= 4 ? 0.25 : 0));
            add(list, "F" + (i + 1), "F" + (i + 1), fKeys[i], std, 1.25 + i + gap, 0, 1.0);
        }
        add(list, "PRTSC", "PrtSc", KeyEvent.VK_PRINTSCREEN, std, 14.0, 0, 1.0);
        add(list, "DEL", "Del", KeyEvent.VK_DELETE, std, 15.0, 0, 1.0);

        // Number row
        double y1 = 1.2;
        add(list, "BACKQUOTE", "`", KeyEvent.VK_BACK_QUOTE, std, 0, y1, 1.0);
        String[] numLabels = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "0"};
        int[] numCodes = {KeyEvent.VK_1, KeyEvent.VK_2, KeyEvent.VK_3, KeyEvent.VK_4, KeyEvent.VK_5,
                KeyEvent.VK_6, KeyEvent.VK_7, KeyEvent.VK_8, KeyEvent.VK_9, KeyEvent.VK_0};
        for (int i = 0; i < 10; i++) {
            add(list, "N" + numLabels[i], numLabels[i], numCodes[i], std, 1.0 + i, y1, 1.0);
        }
        add(list, "MINUS", "-", KeyEvent.VK_MINUS, std, 11.0, y1, 1.0);
        add(list, "EQUALS", "=", KeyEvent.VK_EQUALS, std, 12.0, y1, 1.0);
        add(list, "BACKSPACE", "Back", KeyEvent.VK_BACK_SPACE, std, 13.0, y1, 2.0);
        add(list, "HOME", "Home", KeyEvent.VK_HOME, std, 15.3, y1, 1.0);

        // QWERTY row
        double y2 = 2.2;
        add(list, "TAB", "Tab", KeyEvent.VK_TAB, std, 0, y2, 1.5);
        String[] r2 = {"Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"};
        int[] c2 = {KeyEvent.VK_Q, KeyEvent.VK_W, KeyEvent.VK_E, KeyEvent.VK_R, KeyEvent.VK_T,
                KeyEvent.VK_Y, KeyEvent.VK_U, KeyEvent.VK_I, KeyEvent.VK_O, KeyEvent.VK_P};
        for (int i = 0; i < r2.length; i++) {
            add(list, r2[i], r2[i], c2[i], std, 1.5 + i, y2, 1.0);
        }
        add(list, "OBR", "[", KeyEvent.VK_OPEN_BRACKET, std, 11.5, y2, 1.0);
        add(list, "CBR", "]", KeyEvent.VK_CLOSE_BRACKET, std, 12.5, y2, 1.0);
        add(list, "BSL", "\\", KeyEvent.VK_BACK_SLASH, std, 13.5, y2, 1.5);
        add(list, "PGUP", "PgUp", KeyEvent.VK_PAGE_UP, std, 15.3, y2, 1.0);

        // ASDF row
        double y3 = 3.2;
        add(list, "CAPS", "Caps", KeyEvent.VK_CAPS_LOCK, std, 0, y3, 1.75);
        String[] r3 = {"A", "S", "D", "F", "G", "H", "J", "K", "L"};
        int[] c3 = {KeyEvent.VK_A, KeyEvent.VK_S, KeyEvent.VK_D, KeyEvent.VK_F, KeyEvent.VK_G,
                KeyEvent.VK_H, KeyEvent.VK_J, KeyEvent.VK_K, KeyEvent.VK_L};
        for (int i = 0; i < r3.length; i++) {
            add(list, r3[i], r3[i], c3[i], std, 1.75 + i, y3, 1.0);
        }
        add(list, "SEMI", ";", KeyEvent.VK_SEMICOLON, std, 10.75, y3, 1.0);
        add(list, "QUOTE", "'", KeyEvent.VK_QUOTE, std, 11.75, y3, 1.0);
        add(list, "ENTER", "Enter", KeyEvent.VK_ENTER, std, 12.75, y3, 2.25);
        add(list, "PGDN", "PgDn", KeyEvent.VK_PAGE_DOWN, std, 15.3, y3, 1.0);

        // ZXCV row
        double y4 = 4.2;
        add(list, "LSHIFT", "Shift", KeyEvent.VK_SHIFT, left, 0, y4, 2.25);
        String[] r4 = {"Z", "X", "C", "V", "B", "N", "M"};
        int[] c4 = {KeyEvent.VK_Z, KeyEvent.VK_X, KeyEvent.VK_C, KeyEvent.VK_V,
                KeyEvent.VK_B, KeyEvent.VK_N, KeyEvent.VK_M};
        for (int i = 0; i < r4.length; i++) {
            add(list, r4[i], r4[i], c4[i], std, 2.25 + i, y4, 1.0);
        }
        add(list, "COMMA", ",", KeyEvent.VK_COMMA, std, 9.25, y4, 1.0);
        add(list, "PERIOD", ".", KeyEvent.VK_PERIOD, std, 10.25, y4, 1.0);
        add(list, "SLASH", "/", KeyEvent.VK_SLASH, std, 11.25, y4, 1.0);
        add(list, "RSHIFT", "Shift", KeyEvent.VK_SHIFT, right, 12.25, y4, 1.75);
        add(list, "UP", "↑", KeyEvent.VK_UP, std, 14.0, y4, 1.0);
        add(list, "END", "End", KeyEvent.VK_END, std, 15.3, y4, 1.0);

        // Bottom row
        double y5 = 5.2;
        add(list, "LCTRL", "Ctrl", KeyEvent.VK_CONTROL, left, 0, y5, 1.25);
        add(list, "WIN", "Win", KeyEvent.VK_WINDOWS, left, 1.25, y5, 1.25);
        add(list, "LALT", "Alt", KeyEvent.VK_ALT, left, 2.5, y5, 1.25);
        add(list, "SPACE", "Space", KeyEvent.VK_SPACE, std, 3.75, y5, 5.75);
        add(list, "RALT", "Alt", KeyEvent.VK_ALT, right, 9.5, y5, 1.25);
        add(list, "RCTRL", "Ctrl", KeyEvent.VK_CONTROL, right, 10.75, y5, 1.25);
        add(list, "LEFT", "←", KeyEvent.VK_LEFT, std, 13.0, y5, 1.0);
        add(list, "DOWN", "↓", KeyEvent.VK_DOWN, std, 14.0, y5, 1.0);
        add(list, "RIGHT", "→", KeyEvent.VK_RIGHT, std, 15.0, y5, 1.0);

        // Numpad cluster
        double nx = 16.5;
        add(list, "NUMLOCK", "Num", KeyEvent.VK_NUM_LOCK, num, nx, y1, 1.0);
        add(list, "NUMDIV", "/", KeyEvent.VK_DIVIDE, num, nx + 1, y1, 1.0);
        add(list, "NUMMUL", "*", KeyEvent.VK_MULTIPLY, num, nx + 2, y1, 1.0);
        add(list, "NUMSUB", "-", KeyEvent.VK_SUBTRACT, num, nx + 3, y1, 1.0);

        add(list, "NUM7", "7", KeyEvent.VK_NUMPAD7, num, nx, y2, 1.0);
        add(list, "NUM8", "8", KeyEvent.VK_NUMPAD8, num, nx + 1, y2, 1.0);
        add(list, "NUM9", "9", KeyEvent.VK_NUMPAD9, num, nx + 2, y2, 1.0);
        add(list, "NUMADD", "+", KeyEvent.VK_ADD, num, nx + 3, y2, 1.0);

        add(list, "NUM4", "4", KeyEvent.VK_NUMPAD4, num, nx, y3, 1.0);
        add(list, "NUM5", "5", KeyEvent.VK_NUMPAD5, num, nx + 1, y3, 1.0);
        add(list, "NUM6", "6", KeyEvent.VK_NUMPAD6, num, nx + 2, y3, 1.0);

        add(list, "NUM1", "1", KeyEvent.VK_NUMPAD1, num, nx, y4, 1.0);
        add(list, "NUM2", "2", KeyEvent.VK_NUMPAD2, num, nx + 1, y4, 1.0);
        add(list, "NUM3", "3", KeyEvent.VK_NUMPAD3, num, nx + 2, y4, 1.0);
        add(list, "NUMENT", "Ent", KeyEvent.VK_ENTER, num, nx + 3, y4, 1.0);

        add(list, "NUM0", "0", KeyEvent.VK_NUMPAD0, num, nx, y5, 2.0);
        add(list, "NUMDOT", ".", KeyEvent.VK_DECIMAL, num, nx + 2, y5, 1.0);

        return list;
    }

    private static void add(List<KeyDef> list, String id, String label, int code, int loc, double x, double y, double w) {
        list.add(new KeyDef(id, label, code, loc, x, y, w));
    }
}
