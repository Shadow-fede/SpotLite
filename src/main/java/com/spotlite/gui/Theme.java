package com.spotlite.gui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.*;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Design system di SpotLite Desktop (stessa palette dell'app Android).
 */
public final class Theme {
    private Theme() {}

    // Superfici
    public static final Color BG = new Color(0x0B0B10);
    public static final Color SIDEBAR = new Color(0x101017);
    public static final Color SURFACE = new Color(0x15151C);
    public static final Color SURFACE_HIGH = new Color(0x1E1E28);
    public static final Color SURFACE_HIGHEST = new Color(0x292935);
    public static final Color OUTLINE = new Color(0x2E2E3B);
    public static final Color ROW_HOVER = new Color(255, 255, 255, 14);
    public static final Color ROW_SELECTED = new Color(30, 215, 96, 34);

    // Accenti
    public static final Color ACCENT = new Color(0x1ED760);
    public static final Color ACCENT_HOVER = new Color(0x3BE477);
    public static final Color ACCENT_DIM = new Color(30, 215, 96, 46);
    public static final Color ON_ACCENT = new Color(0x04140A);
    public static final Color WARNING = new Color(0xFFB74D);
    public static final Color ERROR = new Color(0xFF5C6C);
    public static final Color INFO = new Color(0x7AA2FF);

    // Testo
    public static final Color TEXT = new Color(0xF4F4F8);
    public static final Color TEXT_2 = new Color(0xA6A6B8);
    public static final Color TEXT_3 = new Color(0x6E6E80);

    private static final String FAMILY = pickFamily();

    public static final Font DISPLAY = font(Font.BOLD, 34);
    public static final Font H1 = font(Font.BOLD, 26);
    public static final Font H2 = font(Font.BOLD, 19);
    public static final Font H3 = font(Font.BOLD, 15);
    public static final Font BODY = font(Font.PLAIN, 13);
    public static final Font BODY_BOLD = font(Font.BOLD, 13);
    public static final Font SMALL = font(Font.PLAIN, 12);
    public static final Font SMALL_BOLD = font(Font.BOLD, 12);
    public static final Font CAPTION = font(Font.BOLD, 10);
    public static final Font MONO = new Font(Font.MONOSPACED, Font.PLAIN, 12);

    public static Font font(int style, float size) {
        return new Font(FAMILY, style, Math.round(size));
    }

    /** base se sa disegnare tutto il testo, altrimenti il font logico Dialog (che copre kanji, hangul, ...). */
    public static Font fontFor(String text, Font base) {
        if (text == null || base.canDisplayUpTo(text) == -1) return base;
        return new Font(Font.DIALOG, base.getStyle(), base.getSize());
    }

    private static String pickFamily() {
        try {
            Set<String> available = new HashSet<>(Arrays.asList(
                    GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
            for (String f : new String[]{"Segoe UI Variable Text", "Segoe UI", "Inter", "SF Pro Text", "Helvetica Neue", "Ubuntu", "Cantarell", "DejaVu Sans"}) {
                if (available.contains(f)) return f;
            }
        } catch (Throwable ignored) {}
        return Font.SANS_SERIF;
    }

    public static void applyGlobal() {
        System.setProperty("awt.useSystemAAFontSettings", "lcd");
        System.setProperty("swing.aatext", "true");
        try {
            UIManager.setLookAndFeel(UIManager.getCrossPlatformLookAndFeelClassName());
        } catch (Exception ignored) {}

        UIManager.put("Panel.background", BG);
        UIManager.put("Viewport.background", BG);
        UIManager.put("ScrollPane.background", BG);
        UIManager.put("ScrollPane.border", BorderFactory.createEmptyBorder());
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Label.font", BODY);
        UIManager.put("Button.font", BODY_BOLD);
        UIManager.put("TextField.background", SURFACE_HIGH);
        UIManager.put("TextField.foreground", TEXT);
        UIManager.put("TextField.caretForeground", ACCENT);
        UIManager.put("TextField.selectionBackground", ACCENT_DIM);
        UIManager.put("TextField.selectionForeground", TEXT);
        UIManager.put("TextField.font", BODY);
        UIManager.put("TextField.border", new EmptyBorder(8, 12, 8, 12));
        UIManager.put("TextArea.background", SURFACE);
        UIManager.put("TextArea.foreground", TEXT);
        UIManager.put("CheckBox.background", SURFACE);
        UIManager.put("CheckBox.foreground", TEXT);
        UIManager.put("CheckBox.font", BODY);
        UIManager.put("ComboBox.background", SURFACE_HIGH);
        UIManager.put("ComboBox.foreground", TEXT);
        UIManager.put("ComboBox.selectionBackground", ACCENT_DIM);
        UIManager.put("ComboBox.selectionForeground", TEXT);
        UIManager.put("ComboBox.font", BODY);
        UIManager.put("Table.background", BG);
        UIManager.put("Table.foreground", TEXT);
        UIManager.put("Table.selectionBackground", ROW_SELECTED);
        UIManager.put("Table.selectionForeground", TEXT);
        UIManager.put("Table.font", BODY);
        UIManager.put("TableHeader.background", BG);
        UIManager.put("TableHeader.foreground", TEXT_3);
        UIManager.put("TableHeader.font", CAPTION);
        UIManager.put("List.background", BG);
        UIManager.put("List.foreground", TEXT);
        UIManager.put("PopupMenu.background", SURFACE_HIGH);
        UIManager.put("PopupMenu.border", BorderFactory.createLineBorder(OUTLINE));
        UIManager.put("MenuItem.background", SURFACE_HIGH);
        UIManager.put("MenuItem.foreground", TEXT);
        UIManager.put("MenuItem.selectionBackground", SURFACE_HIGHEST);
        UIManager.put("MenuItem.selectionForeground", TEXT);
        UIManager.put("MenuItem.font", BODY);
        UIManager.put("MenuItem.acceleratorForeground", TEXT_3);
        UIManager.put("Separator.foreground", OUTLINE);
        UIManager.put("Separator.background", SURFACE_HIGH);
        UIManager.put("ToolTip.background", SURFACE_HIGHEST);
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.font", SMALL);
        UIManager.put("ToolTip.border", new EmptyBorder(5, 8, 5, 8));
        UIManager.put("OptionPane.background", SURFACE);
        UIManager.put("OptionPane.messageForeground", TEXT);
        UIManager.put("OptionPane.messageFont", BODY);
        UIManager.put("OptionPane.buttonFont", BODY_BOLD);
        UIManager.put("Button.background", SURFACE_HIGHEST);
        UIManager.put("Button.foreground", TEXT);
        UIManager.put("Button.select", SURFACE_HIGH);
        UIManager.put("Button.focus", new Color(0, 0, 0, 0));
        UIManager.put("ProgressBar.foreground", ACCENT);
        UIManager.put("ProgressBar.background", SURFACE_HIGH);
    }

    /** Scrollbar sottile e scura. */
    public static void styleScrollPane(JScrollPane sp) {
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setViewportBorder(BorderFactory.createEmptyBorder());
        sp.getViewport().setOpaque(false);
        sp.setOpaque(false);
        sp.getVerticalScrollBar().setUI(new SlimScrollBarUI());
        sp.getHorizontalScrollBar().setUI(new SlimScrollBarUI());
        sp.getVerticalScrollBar().setPreferredSize(new Dimension(10, 0));
        sp.getHorizontalScrollBar().setPreferredSize(new Dimension(0, 10));
        sp.getVerticalScrollBar().setUnitIncrement(18);
        sp.getVerticalScrollBar().setOpaque(false);
        sp.getHorizontalScrollBar().setOpaque(false);
    }

    public static JScrollPane scroll(Component c) {
        JScrollPane sp = new JScrollPane(c);
        styleScrollPane(sp);
        return sp;
    }

    static final class SlimScrollBarUI extends BasicScrollBarUI {
        @Override protected void configureScrollBarColors() {
            thumbColor = new Color(255, 255, 255, 46);
            trackColor = new Color(0, 0, 0, 0);
        }

        @Override protected JButton createDecreaseButton(int o) { return zero(); }
        @Override protected JButton createIncreaseButton(int o) { return zero(); }

        private static JButton zero() {
            JButton b = new JButton();
            b.setPreferredSize(new Dimension(0, 0));
            b.setMinimumSize(new Dimension(0, 0));
            b.setMaximumSize(new Dimension(0, 0));
            return b;
        }

        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) {}

        @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isThumbRollover() ? new Color(255, 255, 255, 90) : thumbColor);
            int arc = Math.min(r.width, r.height) - 4;
            g2.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, arc, arc);
            g2.dispose();
        }
    }

    public static Color mix(Color a, Color b, double t) {
        t = Math.max(0, Math.min(1, t));
        return new Color(
                (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t),
                (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t),
                (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t),
                (int) Math.round(a.getAlpha() + (b.getAlpha() - a.getAlpha()) * t));
    }

    public static Color alpha(Color c, int alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), Math.max(0, Math.min(255, alpha)));
    }

    /** Formato m:ss (h:mm:ss oltre l'ora). */
    public static String formatDuration(long seconds) {
        seconds = Math.max(0, seconds);
        long h = seconds / 3600, m = (seconds % 3600) / 60, s = seconds % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) : String.format(Locale.ROOT, "%d:%02d", m, s);
    }

    public static void hq(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    }
}
