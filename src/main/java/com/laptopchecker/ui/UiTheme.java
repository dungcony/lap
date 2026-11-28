package com.laptopchecker.ui;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;
import com.formdev.flatlaf.FlatLightLaf;
import com.laptopchecker.model.DiagnosticSeverity;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Window;

public final class UiTheme {
    private static boolean darkMode = true;

    private UiTheme() {
    }

    public static void initTheme(boolean dark) {
        darkMode = dark;
        if (dark) {
            FlatDarkLaf.setup();
        } else {
            FlatLightLaf.setup();
        }
        UIManager.put("Button.arc", 8);
        UIManager.put("Component.arc", 8);
        UIManager.put("ProgressBar.arc", 8);
        UIManager.put("TextComponent.arc", 8);
    }

    public static boolean isDarkMode() {
        return darkMode;
    }

    public static void toggleTheme(Window rootWindow) {
        initTheme(!darkMode);
        FlatLaf.updateUI();
        if (rootWindow != null) {
            SwingUtilities.updateComponentTreeUI(rootWindow);
        }
    }

    public static Color colorForSeverity(DiagnosticSeverity severity) {
        if (severity == null) {
            return new Color(130, 140, 155);
        }
        return switch (severity) {
            case PASS -> darkMode ? new Color(76, 195, 115) : new Color(25, 135, 65);
            case WARN -> darkMode ? new Color(245, 185, 66) : new Color(185, 115, 0);
            case FAIL -> darkMode ? new Color(242, 95, 92) : new Color(195, 40, 40);
            case INFO -> darkMode ? new Color(90, 170, 250) : new Color(25, 105, 195);
            case UNKNOWN -> new Color(145, 155, 170);
        };
    }

    public static JPanel createSectionPanel(String title) {
        JPanel panel = new JPanel();
        panel.setBorder(BorderFactory.createTitledBorder(title));
        return panel;
    }

    public static Font boldFont(Component c) {
        return c.getFont().deriveFont(Font.BOLD);
    }

    public static DefaultTableCellRenderer severityCellRenderer() {
        return new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(
                    JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
                Component comp = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (comp instanceof JLabel lbl) {
                    lbl.setFont(lbl.getFont().deriveFont(Font.BOLD));
                    if (value instanceof DiagnosticSeverity sev) {
                        lbl.setText(sev.labelVi());
                        if (!isSelected) {
                            lbl.setForeground(colorForSeverity(sev));
                        }
                    } else if (value != null && !isSelected) {
                        String text = value.toString();
                        for (DiagnosticSeverity s : DiagnosticSeverity.values()) {
                            if (s.labelVi().equals(text) || s.name().equals(text)) {
                                lbl.setForeground(colorForSeverity(s));
                                break;
                            }
                        }
                    }
                }
                return comp;
            }
        };
    }
}
