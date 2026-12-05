package com.spotlite.gui;

import com.spotlite.lyrics.Lyrics;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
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
        FontMetrics fm = g2.getFontMetrics(font);
        int lh = fm.getHeight();
        lineTop = new int[texts.size()];
        lineHeight = new int[texts.size()];
        int y = 24;
        for (int i = 0; i < texts.size(); i++) {
            String t = texts.get(i);
            List<String> parts = wrap(t.isBlank() ? (lyrics.isSynced() ? "♪" : "") : t, fm, Math.max(120, w));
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
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (fm.stringWidth(candidate) <= width || line.isEmpty()) {
                line.setLength(0);
                line.append(candidate);
            } else {
                out.add(line.toString());
                line.setLength(0);
                line.append(word);
            }
        }
        if (!line.isEmpty()) out.add(line.toString());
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
        g2.setFont(font);
        FontMetrics fm = g2.getFontMetrics();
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
            g2.setColor(c);
            int y = top + fm.getAscent();
            for (String part : wrapped.get(i)) {
                g2.drawString(part, PAD_X, y);
                y += lh;
            }
        }
        g2.dispose();
    }
}
