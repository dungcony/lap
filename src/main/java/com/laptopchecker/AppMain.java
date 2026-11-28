package com.laptopchecker;

import com.laptopchecker.ui.MainFrame;
import com.laptopchecker.ui.UiTheme;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import java.awt.Font;

public final class AppMain {
    private AppMain() {
    }

    public static void main(String[] args) {
        System.setProperty("flatlaf.useWindowDecorations", "true");
        SwingUtilities.invokeLater(() -> {
            UiTheme.initTheme(true);
            Font baseFont = UIManager.getFont("Label.font");
            if (baseFont != null) {
                Font preferred = new Font("Segoe UI", Font.PLAIN, Math.max(13, baseFont.getSize()));
                UIManager.put("defaultFont", preferred);
            }
            MainFrame frame = new MainFrame();
            frame.setVisible(true);
        });
    }
}
