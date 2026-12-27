package com.spotlite.gui;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.function.DoubleConsumer;

/**
 * Componenti Swing personalizzati del nuovo design di SpotLite Desktop.
 */
public final class Ui {
    private Ui() {}

    // -------------------------------------------------------------------------------------
    // Pannelli
    // -------------------------------------------------------------------------------------

    /** Pannello con angoli arrotondati (non opaco) e bordo opzionale. */
    public static class RoundedPanel extends JPanel {
        private final int radius;
        private Color border;

        public RoundedPanel(LayoutManager lm, Color bg, int radius) {
            super(lm);
            this.radius = radius;
            setBackground(bg);
            setOpaque(false);
        }

        public RoundedPanel setBorderColor(Color c) {
            this.border = c;
            return this;
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            g2.setColor(getBackground());
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), radius, radius));
            if (border != null) {
                g2.setColor(border);
                g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, radius, radius));
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    public static JPanel transparent(LayoutManager lm) {
        JPanel p = new JPanel(lm);
        p.setOpaque(false);
        return p;
    }

    /** Permette al componente di restringersi (es. testo con "…") quando lo spazio non basta. */
    public static <T extends JComponent> T shrinkable(T c) {
        c.setMinimumSize(new Dimension(0, c.getPreferredSize().height));
        return c;
    }

    /** Paragrafo di testo che va a capo in base alla larghezza disponibile. */
    public static JTextArea paragraph(String text, Font font, Color color) {
        JTextArea t = new JTextArea(text);
        t.setFont(font);
        t.setForeground(color);
        t.setOpaque(false);
        t.setEditable(false);
        t.setFocusable(false);
        t.setLineWrap(true);
        t.setWrapStyleWord(true);
        t.setBorder(null);
        t.setHighlighter(null);
        return t;
    }

    public static JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(Theme.fontFor(text, font));
        l.addPropertyChangeListener("text", e -> l.setFont(Theme.fontFor(l.getText(), font)));
        l.setForeground(color);
        return l;
    }

    /** Etichetta in maiuscoletto per le sezioni. */
    public static JLabel overline(String text) {
        JLabel l = label(text.toUpperCase(), Theme.CAPTION, Theme.TEXT_3);
        l.setBorder(new EmptyBorder(0, 0, 2, 0));
        return l;
    }

    // -------------------------------------------------------------------------------------
    // Pulsanti
    // -------------------------------------------------------------------------------------

    /** Pulsante solo icona, trasparente con hover circolare; può avere stato "attivo" (accento + punto). */
    public static class IconButton extends JButton {
        private final Icons.Type type;
        private final int iconSize;
        private Icons.Type altType;
        private boolean active;
        private boolean showDot = true;
        private boolean hover;
        private Color normalColor = Theme.TEXT_2;

        public IconButton(Icons.Type type, int size, int iconSize, String tooltip) {
            this.type = type;
            this.iconSize = iconSize;
            setPreferredSize(new Dimension(size, size));
            setMinimumSize(new Dimension(size, size));
            setMaximumSize(new Dimension(size, size));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText(tooltip);
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        public void setActive(boolean a) { if (a != active) { active = a; repaint(); } }
        public void setAltType(Icons.Type t) { if (t != altType) { altType = t; repaint(); } }
        public void setShowDot(boolean s) { showDot = s; }
        public void setNormalColor(Color c) { normalColor = c; repaint(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int w = getWidth(), h = getHeight();
            if (hover && isEnabled()) {
                g2.setColor(new Color(255, 255, 255, 18));
                int d = Math.min(w, h);
                g2.fill(new Ellipse2D.Float((w - d) / 2f, (h - d) / 2f, d, d));
            }
            Color c = !isEnabled() ? Theme.TEXT_3 : active ? Theme.ACCENT : (hover ? Theme.TEXT : normalColor);
            g2.translate((w - iconSize) / 2.0, (h - iconSize) / 2.0 - (active && showDot ? 2 : 0));
            g2.scale(iconSize / 24.0, iconSize / 24.0);
            g2.setColor(c);
            Icons.paint(g2, altType != null ? altType : type, c);
            g2.dispose();
            if (active && showDot) {
                Graphics2D g3 = (Graphics2D) g.create();
                Theme.hq(g3);
                g3.setColor(Theme.ACCENT);
                g3.fill(new Ellipse2D.Float(w / 2f - 2, (h + iconSize) / 2f, 4, 4));
                g3.dispose();
            }
        }
    }

    /** Pulsante play/pausa circolare. */
    public static class PlayButton extends JButton {
        private boolean playing;
        private boolean hover;
        private final boolean accent;

        public PlayButton(int size, boolean accent) {
            this.accent = accent;
            setPreferredSize(new Dimension(size, size));
            setMinimumSize(new Dimension(size, size));
            setMaximumSize(new Dimension(size, size));
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setToolTipText("Riproduci / Pausa (Spazio)");
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        public void setPlaying(boolean p) { if (p != playing) { playing = p; repaint(); } }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int d = Math.min(getWidth(), getHeight());
            float grow = hover ? 0 : 1.5f;
            Color bg = accent ? (hover ? Theme.ACCENT_HOVER : Theme.ACCENT) : Theme.TEXT;
            g2.setColor(bg);
            g2.fill(new Ellipse2D.Float((getWidth() - d) / 2f + grow, (getHeight() - d) / 2f + grow, d - grow * 2, d - grow * 2));
            int icon = (int) (d * 0.46);
            g2.translate((getWidth() - icon) / 2.0 + (playing ? 0 : d * 0.02), (getHeight() - icon) / 2.0);
            g2.scale(icon / 24.0, icon / 24.0);
            Color fg = accent ? Theme.ON_ACCENT : Theme.BG;
            g2.setColor(fg);
            Icons.paint(g2, playing ? Icons.Type.PAUSE : Icons.Type.PLAY, fg);
            g2.dispose();
        }
    }

    public enum PillStyle { PRIMARY, SECONDARY, GHOST, DANGER }

    /** Pulsante a pillola con icona opzionale. */
    public static class PillButton extends JButton {
        private final PillStyle style;
        private final Icons.Type iconType;
        private boolean hover;

        public PillButton(String text, Icons.Type icon, PillStyle style) {
            super(text);
            this.style = style;
            this.iconType = icon;
            setFont(Theme.BODY_BOLD);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setOpaque(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setBorder(new EmptyBorder(9, icon != null ? 38 : 18, 9, 18));
            setForeground(switch (style) {
                case PRIMARY -> Theme.ON_ACCENT;
                case DANGER -> Theme.ERROR;
                default -> Theme.TEXT;
            });
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int w = getWidth(), h = getHeight();
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, w - 1, h - 1, h, h);
            boolean en = isEnabled();
            switch (style) {
                case PRIMARY -> {
                    g2.setColor(!en ? Theme.SURFACE_HIGHEST : hover ? Theme.ACCENT_HOVER : Theme.ACCENT);
                    g2.fill(shape);
                }
                case SECONDARY -> {
                    g2.setColor(hover && en ? Theme.SURFACE_HIGHEST : Theme.SURFACE_HIGH);
                    g2.fill(shape);
                    g2.setColor(Theme.OUTLINE);
                    g2.draw(shape);
                }
                case GHOST -> {
                    if (hover && en) {
                        g2.setColor(new Color(255, 255, 255, 16));
                        g2.fill(shape);
                    }
                }
                case DANGER -> {
                    g2.setColor(hover && en ? new Color(255, 92, 108, 40) : new Color(255, 92, 108, 18));
                    g2.fill(shape);
                    g2.setColor(new Color(255, 92, 108, 90));
                    g2.draw(shape);
                }
            }
            if (iconType != null) {
                int is = 16;
                Graphics2D gi = (Graphics2D) g2.create();
                gi.translate(16, (h - is) / 2.0);
                gi.scale(is / 24.0, is / 24.0);
                Color c = en ? getForeground() : Theme.TEXT_3;
                gi.setColor(c);
                Icons.paint(gi, iconType, c);
                gi.dispose();
            }
            g2.dispose();
            super.paintComponent(g);
        }

        @Override
        public void setEnabled(boolean b) {
            super.setEnabled(b);
            setForeground(switch (style) {
                case PRIMARY -> b ? Theme.ON_ACCENT : Theme.TEXT_3;
                case DANGER -> b ? Theme.ERROR : Theme.TEXT_3;
                default -> b ? Theme.TEXT : Theme.TEXT_3;
            });
        }
    }

    // -------------------------------------------------------------------------------------
    // Copertina
    // -------------------------------------------------------------------------------------

    /** Copertina con angoli arrotondati; segnaposto con gradiente e nota musicale se assente. */
    public static class CoverView extends JComponent {
        private BufferedImage image;
        private String url = "";
        private final int radius;
        private boolean liked;
        private boolean shadow;
        private Runnable onLoaded;

        public CoverView(int size, int radius) {
            this.radius = radius;
            setPreferredSize(new Dimension(size, size));
            setMinimumSize(new Dimension(size, size));
        }

        public void setShadow(boolean s) { shadow = s; }

        public void setOnLoaded(Runnable r) { onLoaded = r; }

        public BufferedImage getImage() { return image; }

        public void setLiked(boolean liked) {
            this.liked = liked;
            this.url = "";
            this.image = null;
            repaint();
        }

        public void setUrl(String newUrl) {
            String u = newUrl == null ? "" : newUrl;
            liked = false;
            if (u.equals(url) && (image != null || u.isBlank())) return;
            url = u;
            image = ImageCache.get().peek(u);
            repaint();
            if (image == null && !u.isBlank()) {
                ImageCache.get().load(u, img -> {
                    if (u.equals(url)) {
                        image = img;
                        repaint();
                        if (onLoaded != null) onLoaded.run();
                    }
                });
            } else if (onLoaded != null) {
                onLoaded.run();
            }
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int pad = shadow ? 14 : 0;
            int d = Math.min(getWidth(), getHeight()) - pad * 2;
            int x = (getWidth() - d) / 2, y = pad / 2;
            if (shadow) {
                for (int i = 10; i > 0; i--) {
                    g2.setColor(new Color(0, 0, 0, 7));
                    g2.fill(new RoundRectangle2D.Float(x - i, y - i + 8, d + i * 2, d + i * 2, radius + i * 2, radius + i * 2));
                }
            }
            RoundRectangle2D clip = new RoundRectangle2D.Float(x, y, d, d, radius, radius);
            g2.setClip(clip);
            if (image != null) {
                int iw = image.getWidth(), ih = image.getHeight();
                double s = Math.max((double) d / iw, (double) d / ih);
                int dw = (int) Math.ceil(iw * s), dh = (int) Math.ceil(ih * s);
                g2.drawImage(image, x + (d - dw) / 2, y + (d - dh) / 2, dw, dh, null);
            } else {
                Color a = liked ? new Color(0x4B2BD6) : Theme.SURFACE_HIGHEST;
                Color b = liked ? new Color(0x1ED760) : Theme.SURFACE_HIGH;
                g2.setPaint(new GradientPaint(x, y, a, x + d, y + d, b));
                g2.fillRect(x, y, d, d);
                int is = (int) (d * (liked ? 0.38 : 0.42));
                Graphics2D gi = (Graphics2D) g2.create();
                gi.translate(x + (d - is) / 2.0, y + (d - is) / 2.0);
                gi.scale(is / 24.0, is / 24.0);
                Color ic = liked ? Color.WHITE : Theme.TEXT_3;
                gi.setColor(ic);
                Icons.paint(gi, liked ? Icons.Type.HEART : Icons.Type.MUSIC, ic);
                gi.dispose();
            }
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------------------
    // Barra di avanzamento / volume
    // -------------------------------------------------------------------------------------

    /**
     * Slider orizzontale personalizzato. Durante il trascinamento il valore mostrato è quello
     * dell'utente (gli aggiornamenti esterni vengono ignorati) e il callback onCommit viene
     * invocato una sola volta al rilascio: niente salti a 0:00 durante o dopo il seek.
     */
    public static class SeekBar extends JComponent {
        private double value;
        private boolean dragging;
        private boolean hover;
        private DoubleConsumer onCommit;
        private DoubleConsumer onDrag;
        private final int trackHeight;

        public SeekBar(int trackHeight) {
            this.trackHeight = trackHeight;
            setPreferredSize(new Dimension(200, 18));
            setMinimumSize(new Dimension(40, 18));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent e) {
                    if (!isEnabled()) return;
                    dragging = true;
                    value = fractionAt(e.getX());
                    if (onDrag != null) onDrag.accept(value);
                    repaint();
                }

                @Override public void mouseDragged(MouseEvent e) {
                    if (!dragging) return;
                    value = fractionAt(e.getX());
                    if (onDrag != null) onDrag.accept(value);
                    repaint();
                }

                @Override public void mouseReleased(MouseEvent e) {
                    if (!dragging) return;
                    value = fractionAt(e.getX());
                    dragging = false;
                    repaint();
                    if (onCommit != null) onCommit.accept(value);
                }

                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
            addMouseWheelListener(e -> {
                if (!isEnabled() || onCommit == null) return;
                value = Math.max(0, Math.min(1, value - e.getWheelRotation() * 0.05));
                repaint();
                onCommit.accept(value);
            });
        }

        public void setOnCommit(DoubleConsumer c) { onCommit = c; }
        public void setOnDrag(DoubleConsumer c) { onDrag = c; }
        public boolean isDragging() { return dragging; }
        public double getValue() { return value; }

        /** Aggiornamento dal modello: ignorato mentre l'utente trascina. */
        public void setValue(double v) {
            if (dragging) return;
            double nv = Math.max(0, Math.min(1, v));
            if (Math.abs(nv - value) > 0.0005) {
                value = nv;
                repaint();
            }
        }

        private double fractionAt(int x) {
            int pad = 7;
            return Math.max(0, Math.min(1, (x - pad) / (double) Math.max(1, getWidth() - pad * 2)));
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int pad = 7;
            int w = getWidth() - pad * 2;
            int cy = getHeight() / 2;
            float th = trackHeight;
            g2.setColor(new Color(255, 255, 255, 38));
            g2.fill(new RoundRectangle2D.Float(pad, cy - th / 2, w, th, th, th));
            boolean emph = (hover || dragging) && isEnabled();
            g2.setColor(!isEnabled() ? Theme.TEXT_3 : emph ? Theme.ACCENT : Theme.TEXT);
            float fw = (float) (w * value);
            g2.fill(new RoundRectangle2D.Float(pad, cy - th / 2, Math.max(th, fw), th, th, th));
            if (emph) {
                float r = 6.5f;
                g2.setColor(Color.WHITE);
                g2.fill(new Ellipse2D.Float(pad + fw - r, cy - r, r * 2, r * 2));
            }
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------------------
    // Campi di testo
    // -------------------------------------------------------------------------------------

    /** Campo di testo arrotondato con segnaposto e icona opzionale. */
    public static class TextInput extends JTextField {
        private final String placeholder;
        private final Icons.Type icon;
        private final int radius;

        public TextInput(String placeholder, Icons.Type icon, boolean pill) {
            this.placeholder = placeholder;
            this.icon = icon;
            this.radius = pill ? 999 : 12;
            setOpaque(false);
            setFont(Theme.BODY);
            setForeground(Theme.TEXT);
            setCaretColor(Theme.ACCENT);
            setSelectionColor(Theme.ACCENT_DIM);
            setBorder(new EmptyBorder(10, icon != null ? 40 : 14, 10, 14));
            addFocusListener(new FocusAdapter() {
                @Override public void focusGained(FocusEvent e) { repaint(); }
                @Override public void focusLost(FocusEvent e) { repaint(); }
            });
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int r = Math.min(radius, getHeight());
            RoundRectangle2D shape = new RoundRectangle2D.Float(0.5f, 0.5f, getWidth() - 1, getHeight() - 1, r, r);
            g2.setColor(Theme.SURFACE_HIGH);
            g2.fill(shape);
            g2.setColor(hasFocus() ? Theme.alpha(Theme.ACCENT, 170) : Theme.OUTLINE);
            g2.draw(shape);
            if (icon != null) {
                Graphics2D gi = (Graphics2D) g2.create();
                int is = 18;
                gi.translate(14, (getHeight() - is) / 2.0);
                gi.scale(is / 24.0, is / 24.0);
                Color c = hasFocus() ? Theme.TEXT : Theme.TEXT_2;
                gi.setColor(c);
                Icons.paint(gi, icon, c);
                gi.dispose();
            }
            g2.dispose();
            super.paintComponent(g);
            if (getText().isEmpty() && placeholder != null) {
                Graphics2D gp = (Graphics2D) g.create();
                Theme.hq(gp);
                gp.setColor(Theme.TEXT_3);
                gp.setFont(getFont());
                Insets in = getInsets();
                FontMetrics fm = gp.getFontMetrics();
                gp.drawString(placeholder, in.left, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                gp.dispose();
            }
        }
    }

    // -------------------------------------------------------------------------------------
    // Navigazione
    // -------------------------------------------------------------------------------------

    /** Voce della barra laterale. */
    public static class NavItem extends JComponent {
        private final Icons.Type icon;
        private final String text;
        private boolean selected;
        private boolean hover;

        public NavItem(Icons.Type icon, String text, Runnable onClick) {
            this.icon = icon;
            this.text = text;
            setPreferredSize(new Dimension(200, 40));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                @Override public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                @Override public void mouseClicked(MouseEvent e) { onClick.run(); }
            });
        }

        public void setSelected(boolean s) { selected = s; repaint(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            if (selected || hover) {
                g2.setColor(selected ? Theme.SURFACE_HIGH : new Color(255, 255, 255, 10));
                g2.fill(new RoundRectangle2D.Float(0, 2, getWidth(), getHeight() - 4, 10, 10));
            }
            if (selected) {
                g2.setColor(Theme.ACCENT);
                g2.fill(new RoundRectangle2D.Float(0, 10, 3.5f, getHeight() - 20, 3.5f, 3.5f));
            }
            Color c = selected ? Theme.TEXT : hover ? Theme.TEXT : Theme.TEXT_2;
            Graphics2D gi = (Graphics2D) g2.create();
            int is = 20;
            gi.translate(14, (getHeight() - is) / 2.0);
            gi.scale(is / 24.0, is / 24.0);
            Color ic = selected ? Theme.ACCENT : c;
            gi.setColor(ic);
            Icons.paint(gi, icon, ic);
            gi.dispose();
            g2.setFont(selected ? Theme.BODY_BOLD : Theme.BODY);
            g2.setColor(c);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(text, 46, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------------------
    // Contenitore scorrevole verticale (larghezza = viewport, niente scroll orizzontale)
    // -------------------------------------------------------------------------------------

    public static class VerticalScrollPanel extends JPanel implements Scrollable {
        public VerticalScrollPanel(LayoutManager lm) {
            super(lm);
            setOpaque(false);
        }

        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 18; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return r.height - 40; }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() {
            return getParent() instanceof JViewport vp && vp.getHeight() > getPreferredSize().height;
        }
    }

    // -------------------------------------------------------------------------------------
    // Interruttore
    // -------------------------------------------------------------------------------------

    public static class ToggleSwitch extends JComponent {
        private boolean selected;
        private float knob;
        private final Timer anim = new Timer(15, e -> step());

        public ToggleSwitch(boolean initial) {
            selected = initial;
            knob = initial ? 1f : 0f;
            setPreferredSize(new Dimension(44, 24));
            setMinimumSize(new Dimension(44, 24));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { setSelected(!selected); }
            });
        }

        public boolean isSelected() { return selected; }

        public void setSelected(boolean s) {
            selected = s;
            anim.start();
        }

        private void step() {
            float target = selected ? 1f : 0f;
            knob += (target - knob) * 0.35f;
            if (Math.abs(target - knob) < 0.02f) { knob = target; anim.stop(); }
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int w = 44, h = 24, y = (getHeight() - h) / 2;
            g2.setColor(Theme.mix(Theme.SURFACE_HIGHEST, Theme.ACCENT, knob));
            g2.fill(new RoundRectangle2D.Float(0, y, w, h, h, h));
            float d = h - 6;
            g2.setColor(Color.WHITE);
            g2.fill(new Ellipse2D.Float(3 + knob * (w - d - 6), y + 3, d, d));
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------------------
    // Controllo segmentato
    // -------------------------------------------------------------------------------------

    public static class Segmented extends JComponent {
        private final String[] options;
        private int selected;
        private int hover = -1;

        public Segmented(String[] options, int selected) {
            this.options = options;
            this.selected = Math.max(0, selected);
            setFont(Theme.SMALL_BOLD);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { int i = indexAt(e.getX()); if (i >= 0) { Segmented.this.selected = i; repaint(); } }
                @Override public void mouseMoved(MouseEvent e) { int i = indexAt(e.getX()); if (i != hover) { hover = i; repaint(); } }
                @Override public void mouseExited(MouseEvent e) { hover = -1; repaint(); }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }

        private int segW() { return 74; }

        private int indexAt(int x) {
            int i = (x - 3) / segW();
            return i >= 0 && i < options.length ? i : -1;
        }

        public String getSelected() { return options[selected]; }

        public void setSelected(String value) {
            for (int i = 0; i < options.length; i++) if (options[i].equals(value)) selected = i;
            repaint();
        }

        @Override public Dimension getPreferredSize() { return new Dimension(segW() * options.length + 6, 36); }
        @Override public Dimension getMinimumSize() { return getPreferredSize(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int h = 36;
            g2.setColor(Theme.SURFACE_HIGH);
            g2.fill(new RoundRectangle2D.Float(0, 0, getPreferredSize().width, h, h, h));
            g2.setColor(Theme.OUTLINE);
            g2.draw(new RoundRectangle2D.Float(0.5f, 0.5f, getPreferredSize().width - 1, h - 1, h, h));
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            for (int i = 0; i < options.length; i++) {
                int x = 3 + i * segW();
                if (i == selected || i == hover) {
                    g2.setColor(i == selected ? Theme.ACCENT : new Color(255, 255, 255, 16));
                    g2.fill(new RoundRectangle2D.Float(x, 3, segW(), h - 6, h - 6, h - 6));
                }
                g2.setColor(i == selected ? Theme.ON_ACCENT : Theme.TEXT_2);
                g2.drawString(options[i], x + (segW() - fm.stringWidth(options[i])) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
            }
            g2.dispose();
        }
    }

    // -------------------------------------------------------------------------------------
    // Card statistiche
    // -------------------------------------------------------------------------------------

    public static class StatCard extends RoundedPanel {
        private final JLabel value;
        private final JLabel caption;

        public StatCard(Icons.Type icon, Color accent, String title, String initialValue, String captionText) {
            super(new BorderLayout(0, 6), Theme.SURFACE, 18);
            setBorderColor(Theme.OUTLINE);
            setBorder(new EmptyBorder(16, 18, 16, 18));

            JPanel top = transparent(new BorderLayout(8, 0));
            top.add(new JLabel(Icons.of(icon, 18, accent)), BorderLayout.WEST);
            top.add(shrinkable(label(title, Theme.SMALL_BOLD, Theme.TEXT_2)), BorderLayout.CENTER);

            value = shrinkable(label(initialValue, Theme.font(Font.BOLD, 28), Theme.TEXT));
            caption = shrinkable(label(captionText, Theme.SMALL, Theme.TEXT_3));

            add(top, BorderLayout.NORTH);
            add(value, BorderLayout.CENTER);
            add(caption, BorderLayout.SOUTH);
        }

        public void setValue(String v) { value.setText(v); }
        public void setCaption(String c) { caption.setText(c); }
    }

    // -------------------------------------------------------------------------------------
    // Pillola di stato
    // -------------------------------------------------------------------------------------

    public static class StatusPill extends JComponent {
        private String text = "";
        private Color color = Theme.TEXT_2;

        public StatusPill() {
            setFont(Theme.SMALL_BOLD);
        }

        public void set(String text, Color color) {
            this.text = text == null ? "" : text;
            this.color = color;
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics fm = getFontMetrics(getFont());
            return new Dimension(fm.stringWidth(text) + 34, Math.max(22, fm.getHeight() + 10));
        }

        @Override
        public Dimension getMinimumSize() { return getPreferredSize(); }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            int h = getHeight();
            g2.setColor(Theme.alpha(color, 30));
            g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), h, h, h));
            g2.setColor(color);
            g2.fill(new Ellipse2D.Float(12, h / 2f - 4, 8, 8));
            g2.setFont(getFont());
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(text, 26, (h - fm.getHeight()) / 2 + fm.getAscent());
            g2.dispose();
        }
    }
}
