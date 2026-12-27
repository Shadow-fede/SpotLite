package com.spotlite.gui;

import com.spotlite.lyrics.Lyrics;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongConsumer;

/**
 * Testo del brano con la riga corrente evidenziata e scorrimento automatico.
 *
 * Pensato per costare poco: la riga attiva si trova con una ricerca binaria, il componente si
 * ridisegna solo quando cambia riga (o durante lo scorrimento animato, che si ferma da solo) e
 * l'impaginazione (a capo delle righe lunghe) si ricalcola solo se cambiano testo o larghezza.
 */
public class LyricsView extends JComponent {

    private static final int PAD_X = 8;
    private static final int LINE_GAP = 18;
    private static final long FOLLOW_PAUSE_MS = 4000;
    private static final Color PAST = new Color(0xA6, 0xA6, 0xB8, 0x99);

    private Lyrics lyrics = Lyrics.NONE;
    private List<String> texts = List.of();
    private String message = "";
    private int active = -1;
    private int hover = -1;

    // Impaginazione: per ogni riga del testo, le righe visive (a capo) e la Y del suo inizio
    private final List<List<String>> wrapped = new ArrayList<>();
    private Font[] lineFont = new Font[0];
    private int[] lineTop = new int[0];
    private int[] lineHeight = new int[0];
    private int contentHeight;
    private int layoutWidth = -1;

    private double scrollY, targetY;
    private long userScrollUntil;
    private final Timer anim;
    private LongConsumer onSeek;

    private final Font font = Theme.font(Font.BOLD, 26);
    private final Font messageFont = Theme.font(Font.BOLD, 22);
    /** Segno delle pause strumentali e font che lo sa disegnare (quello dell'app su Windows non ha "♪"). */
    private static final String NOTE = "♪";
    private final Font noteFont = pickNoteFont(font);

    /** Altezza della sfumatura in alto e in basso: le righe entrano ed escono senza un taglio netto. */
    private static final int FADE = 56;
    private java.awt.image.BufferedImage buffer;

    public LyricsView() {
        setOpaque(false);
        anim = new Timer(16, e -> stepScroll());
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) {
                int h = lyrics.isSynced() ? lineAt(e.getY()) : -1;
                if (h != hover) {
                    hover = h;
                    setCursor(Cursor.getPredefinedCursor(h >= 0 ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
                    repaint();
                }
            }
            @Override public void mouseExited(MouseEvent e) {
                if (hover != -1) { hover = -1; repaint(); }
            }
            @Override public void mouseClicked(MouseEvent e) {
                int i = lyrics.isSynced() ? lineAt(e.getY()) : -1;
                if (i >= 0 && onSeek != null) {
                    userScrollUntil = 0;
                    onSeek.accept(lyrics.lines().get(i).timeMs());
                }
            }
            @Override public void mouseWheelMoved(MouseWheelEvent e) {
                userScrollUntil = System.currentTimeMillis() + FOLLOW_PAUSE_MS;
                double next = clampScroll(scrollY + e.getPreciseWheelRotation() * 60);
                scrollY = targetY = next;
                anim.stop();
                repaint();
            }
        };
        addMouseListener(ma);
        addMouseMotionListener(ma);
        addMouseWheelListener(ma);
    }

    public void setOnSeek(LongConsumer onSeek) { this.onSeek = onSeek; }

    private static Font pickNoteFont(Font base) {
        if (base.canDisplay('♪')) return base;
        for (String family : new String[]{"Segoe UI Symbol", "Segoe UI", "Arial Unicode MS", "DejaVu Sans", Font.DIALOG}) {
            Font f = new Font(family, base.getStyle(), base.getSize());
            if (f.canDisplay('♪')) return f;
        }
        return null; // nessun font adatto: la pausa resta una riga vuota
    }

    /** Mostra un messaggio al posto del testo (caricamento, non disponibile, ...). */
    public void showMessage(String msg) {
        this.lyrics = Lyrics.NONE;
        this.texts = List.of();
        this.message = msg == null ? "" : msg;
        resetScroll();
    }

    public void setLyrics(Lyrics l) {
        this.lyrics = l == null ? Lyrics.NONE : l;
        this.texts = lyrics.displayLines();
        this.message = "";
        resetScroll();
    }

    private void resetScroll() {
        active = -1;
        hover = -1;
        layoutWidth = -1;
        scrollY = targetY = 0;
        userScrollUntil = 0;
        anim.stop();
        repaint();
    }

    /** Da chiamare dal tick di avanzamento: ridisegna solo se cambia la riga attiva. */
    public void setPosition(long posMs) {
        if (!lyrics.isSynced()) return;
        int idx = lyrics.indexAt(posMs);
        if (idx == active) {
            // Finita la pausa dopo uno scorrimento manuale: torna sulla riga corrente
            if (userScrollUntil != 0 && System.currentTimeMillis() >= userScrollUntil) {
                userScrollUntil = 0;
                followActive();
            }
            return;
        }
        active = idx;
        followActive();
        repaint();
    }

    private void followActive() {
        if (System.currentTimeMillis() < userScrollUntil || lineTop.length == 0) return;
        int i = Math.max(0, active);
        if (i >= lineTop.length) return;
        // Riga attiva a circa un terzo dell'altezza visibile
        double want = lineTop[i] + lineHeight[i] / 2.0 - getHeight() * 0.36;
        targetY = clampScroll(want);
        if (Math.abs(targetY - scrollY) > 0.5 && !anim.isRunning()) anim.start();
    }

    private void stepScroll() {
        double d = targetY - scrollY;
        if (Math.abs(d) < 0.6) {
            scrollY = targetY;
            anim.stop();
        } else {
            scrollY += d * 0.18;
        }
        repaint();
    }

    private double clampScroll(double y) {
        double max = Math.max(0, contentHeight - getHeight() * 0.5);
        return Math.max(0, Math.min(max, y));
    }

    private void ensureLayout(Graphics2D g2) {
        int w = getWidth() - PAD_X * 2;
        if (w == layoutWidth && wrapped.size() == texts.size()) return;
        layoutWidth = w;
        wrapped.clear();
        lineFont = new Font[texts.size()];
        lineTop = new int[texts.size()];
        lineHeight = new int[texts.size()];
        int y = 24;
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i);
            lineFont[i] = Theme.fontFor(t, font);
            FontMetrics fm = g2.getFontMetrics(lineFont[i]);
            int lh = fm.getHeight();
            List<String> parts = wrap(t.isBlank() ? (lyrics.isSynced() ? NOTE : "") : t, fm, Math.max(120, w));
            wrapped.add(parts);
            lineTop[i] = y;
            int h = t.isBlank() && !lyrics.isSynced() ? lh / 2 : parts.size() * lh;
            lineHeight[i] = h;
            y += h + LINE_GAP;
        }
        contentHeight = y + 24;
        if (lyrics.isSynced() && active >= 0) {
            followActive();
            scrollY = targetY;
        }
    }

    private static List<String> wrap(String text, FontMetrics fm, int width) {
        List<String> out = new ArrayList<>();
        if (fm.stringWidth(text) <= width) {
            out.add(text);
            return out;
        }
        // BreakIterator va a capo anche nelle lingue senza spazi (giapponese, cinese)
        BreakIterator breaks = BreakIterator.getLineInstance();
        breaks.setText(text);
        StringBuilder line = new StringBuilder();
        int start = breaks.first();
        for (int end = breaks.next(); end != BreakIterator.DONE; start = end, end = breaks.next()) {
            String piece = text.substring(start, end);
            if (!line.isEmpty() && fm.stringWidth((line + piece).stripTrailing()) > width) {
                out.add(line.toString().stripTrailing());
                line.setLength(0);
            }
            line.append(piece);
        }
        if (!line.isEmpty()) out.add(line.toString().stripTrailing());
        return out;
    }

    private int lineAt(int mouseY) {
        double y = mouseY + scrollY;
        for (int i = 0; i < lineTop.length; i++) {
            if (y >= lineTop[i] - LINE_GAP / 2.0 && y < lineTop[i] + lineHeight[i] + LINE_GAP / 2.0) return i;
        }
        return -1;
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        Theme.hq(g2);
        int w = getWidth(), h = getHeight();
        if (!message.isEmpty() || texts.isEmpty()) {
            g2.setFont(messageFont);
            g2.setColor(Theme.TEXT_2);
            String m = message.isEmpty() ? "Testo non disponibile per questo brano" : message;
            FontMetrics fm = g2.getFontMetrics();
            int y = h / 2 - fm.getHeight();
            for (String part : wrap(m, fm, Math.max(120, w - PAD_X * 2))) {
                g2.drawString(part, Math.max(PAD_X, (w - fm.stringWidth(part)) / 2), y);
                y += fm.getHeight();
            }
            g2.dispose();
            return;
        }
        ensureLayout(g2);
        if (w <= 0 || h <= 0) {
            g2.dispose();
            return;
        }
        // Il testo si disegna su un'immagine trasparente, poi si sfumano i bordi alti e bassi
        // Alla risoluzione reale dello schermo (scala di Windows 125%, 150%...), altrimenti il testo sarebbe sfocato
        double sx = g2.getTransform().getScaleX(), sy = g2.getTransform().getScaleY();
        int bw = Math.max(1, (int) Math.ceil(w * sx)), bh = Math.max(1, (int) Math.ceil(h * sy));
        if (buffer == null || buffer.getWidth() != bw || buffer.getHeight() != bh) {
            buffer = new java.awt.image.BufferedImage(bw, bh, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        }
        Graphics2D b = buffer.createGraphics();
        b.setComposite(AlphaComposite.Clear);
        b.fillRect(0, 0, bw, bh);
        b.setComposite(AlphaComposite.SrcOver);
        b.scale(sx, sy);
        Theme.hq(b);
        b.setFont(font);
        FontMetrics fm = b.getFontMetrics();
        int lh = fm.getHeight();
        boolean synced = lyrics.isSynced();
        for (int i = 0; i < texts.size(); i++) {
            int top = (int) Math.round(lineTop[i] - scrollY);
            if (top + lineHeight[i] < -lh || top > h + lh) continue; // fuori dall'area visibile
            Color c;
            if (!synced) c = Theme.TEXT;
            else if (i == active) c = Theme.TEXT;
            else if (i == hover) c = Theme.TEXT_2;
            else if (i < active) c = PAST;
            else c = Theme.TEXT_3;
            b.setColor(c);
            b.setFont(lineFont[i]);
            fm = b.getFontMetrics();
            lh = fm.getHeight();
            int y = top + fm.getAscent();
            for (String part : wrapped.get(i)) {
                if (NOTE.equals(part)) {
                    if (noteFont != null) {
                        b.setFont(noteFont);
                        b.drawString(part, PAD_X, y);
                        b.setFont(lineFont[i]);
                    }
                } else {
                    b.drawString(part, PAD_X, y);
                }
                y += lh;
            }
        }
        int fade = Math.min(FADE, h / 4);
        if (fade > 0) {
            b.setComposite(AlphaComposite.DstIn);
            b.setPaint(new GradientPaint(0, 0, new Color(0, 0, 0, 0), 0, fade, Color.BLACK));
            b.fillRect(0, 0, w, fade);
            b.setPaint(new GradientPaint(0, h - fade, Color.BLACK, 0, h, new Color(0, 0, 0, 0)));
            b.fillRect(0, h - fade, w, fade);
        }
        b.dispose();
        g2.drawImage(buffer, 0, 0, w, h, null);
        g2.dispose();
    }
}
