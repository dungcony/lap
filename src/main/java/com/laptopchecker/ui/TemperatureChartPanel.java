package com.laptopchecker.ui;

import com.laptopchecker.model.StressModels;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

public final class TemperatureChartPanel extends JPanel {
    private final List<StressModels.StressSample> samples = new ArrayList<>();
    private double cutoffTempC = 98.0;

    public TemperatureChartPanel() {
        setPreferredSize(new Dimension(600, 210));
    }

    public void reset(double cutoffTempC) {
        this.cutoffTempC = cutoffTempC;
        samples.clear();
        repaint();
    }

    public void addSample(StressModels.StressSample sample) {
        samples.add(sample);
        if (samples.size() > 360) {
            samples.remove(0);
        }
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int w = getWidth();
        int h = getHeight();
        int padLeft = 46;
        int padRight = 18;
        int padTop = 24;
        int padBottom = 26;
        int plotW = Math.max(40, w - padLeft - padRight);
        int plotH = Math.max(40, h - padTop - padBottom);

        boolean dark = UiTheme.isDarkMode();
        g2.setColor(dark ? new Color(34, 38, 46) : new Color(248, 250, 252));
        g2.fillRect(padLeft, padTop, plotW, plotH);

        double minT = 20.0;
        double maxT = 110.0;

        g2.setFont(getFont().deriveFont(11f));
        for (int t = 20; t <= 110; t += 15) {
            int y = tempToY(t, padTop, plotH, minT, maxT);
            g2.setColor(dark ? new Color(58, 63, 75) : new Color(220, 225, 232));
            g2.drawLine(padLeft, y, padLeft + plotW, y);
            g2.setColor(dark ? new Color(175, 185, 200) : new Color(75, 85, 99));
            g2.drawString(t + "°C", 6, y + 4);
        }

        // Draw safety cutoff threshold dashed line.
        int cutoffY = tempToY(cutoffTempC, padTop, plotH, minT, maxT);
        g2.setColor(new Color(235, 75, 75));
        g2.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL, 0, new float[]{6f, 4f}, 0));
        g2.drawLine(padLeft, cutoffY, padLeft + plotW, cutoffY);
        g2.drawString("Ngưỡng ngắt " + Math.round(cutoffTempC) + "°C", padLeft + 8, cutoffY - 4);

        g2.setStroke(new BasicStroke(2.0f));
        drawSeries(g2, padLeft, padTop, plotW, plotH, minT, maxT, new Color(80, 175, 255), StressModels.StressSample::cpuTempC);
        drawSeries(g2, padLeft, padTop, plotW, plotH, minT, maxT, new Color(92, 214, 128), StressModels.StressSample::gpuCoreTempC);
        drawSeries(g2, padLeft, padTop, plotW, plotH, minT, maxT, new Color(250, 180, 60), StressModels.StressSample::gpuHotspotTempC);
        drawSeries(g2, padLeft, padTop, plotW, plotH, minT, maxT, new Color(235, 95, 185), StressModels.StressSample::gpuVramTempC);

        // Legend bar at top.
        g2.setFont(getFont().deriveFont(Font.BOLD, 11f));
        int lx = padLeft;
        lx = drawLegendItem(g2, lx, 14, new Color(80, 175, 255), "CPU");
        lx = drawLegendItem(g2, lx, 14, new Color(92, 214, 128), "GPU Core");
        lx = drawLegendItem(g2, lx, 14, new Color(250, 180, 60), "GPU Hotspot");
        drawLegendItem(g2, lx, 14, new Color(235, 95, 185), "GPU VRAM");

        g2.dispose();
    }

    private int drawLegendItem(Graphics2D g2, int x, int y, Color color, String label) {
        g2.setColor(color);
        g2.fillRect(x, y - 9, 12, 8);
        g2.setColor(UiTheme.isDarkMode() ? Color.LIGHT_GRAY : Color.DARK_GRAY);
        g2.drawString(label, x + 16, y - 1);
        return x + 28 + g2.getFontMetrics().stringWidth(label);
    }

    private void drawSeries(
            Graphics2D g2, int padLeft, int padTop, int plotW, int plotH,
            double minT, double maxT, Color color,
            Function<StressModels.StressSample, Double> extractor
    ) {
        if (samples.size() < 2) {
            return;
        }
        g2.setColor(color);
        int count = samples.size();
        Integer prevX = null;
        Integer prevY = null;
        for (int i = 0; i < count; i++) {
            Double val = extractor.apply(samples.get(i));
            if (val == null) {
                prevX = null;
                prevY = null;
                continue;
            }
            int x = padLeft + (int) Math.round((double) i / Math.max(1, count - 1) * plotW);
            int y = tempToY(val, padTop, plotH, minT, maxT);
            if (prevX != null) {
                g2.drawLine(prevX, prevY, x, y);
            }
            prevX = x;
            prevY = y;
        }
    }

    private int tempToY(double temp, int padTop, int plotH, double minT, double maxT) {
        double clamped = Math.max(minT, Math.min(maxT, temp));
        double norm = (clamped - minT) / (maxT - minT);
        return padTop + plotH - (int) Math.round(norm * plotH);
    }
}
