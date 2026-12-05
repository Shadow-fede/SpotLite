package com.spotlite.gui;

import javax.swing.*;
import java.awt.*;
import java.awt.geom.*;

/**
 * Icone vettoriali disegnate in Java2D (nitide a qualsiasi scala, nessuna dipendenza dai font emoji).
 * Ogni icona è definita su una griglia 24×24.
 */
public final class Icons {
    private Icons() {}

    public enum Type {
        PLAY, PAUSE, NEXT, PREV, SHUFFLE, REPEAT, REPEAT_ONE, VOLUME, VOLUME_MUTE, DEVICES, NOW_PLAYING, LIBRARY,
        SEARCH, WRAPPED, SETTINGS, REFRESH, CLOSE, MUSIC, HEART, USER, LOGOUT, EXTERNAL, COMPUTER, PHONE, SPEAKER,
        CPU, MEMORY, LOG, CHECK, CHEVRON_LEFT, CHEVRON_RIGHT, LOGO, QUEUE, LYRICS
    }

    public static Icon of(Type type, int size, Color color) {
        return new VectorIcon(type, size, color);
    }

    public static final class VectorIcon implements Icon {
        private final Type type;
        private final int size;
        private Color color;

        VectorIcon(Type type, int size, Color color) {
            this.type = type;
            this.size = size;
            this.color = color;
        }

        public void setColor(Color c) { this.color = c; }

        @Override public int getIconWidth() { return size; }
        @Override public int getIconHeight() { return size; }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            Theme.hq(g2);
            g2.translate(x, y);
            g2.scale(size / 24.0, size / 24.0);
            g2.setColor(color);
            paint(g2, type, color);
            g2.dispose();
        }
    }

    private static Stroke stroke(float w) {
        return new BasicStroke(w, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
    }

    public static void paint(Graphics2D g, Type t, Color color) {
        switch (t) {
            case PLAY -> {
                Path2D p = new Path2D.Double();
                p.moveTo(7.5, 4.8); p.lineTo(19.2, 12); p.lineTo(7.5, 19.2); p.closePath();
                g.setStroke(stroke(1.6f)); g.fill(p); g.draw(p);
            }
            case PAUSE -> {
                g.fill(new RoundRectangle2D.Double(6, 4.5, 4.2, 15, 1.6, 1.6));
                g.fill(new RoundRectangle2D.Double(13.8, 4.5, 4.2, 15, 1.6, 1.6));
            }
            case NEXT -> {
                Path2D p = new Path2D.Double();
                p.moveTo(5.5, 5.5); p.lineTo(15, 12); p.lineTo(5.5, 18.5); p.closePath();
                g.setStroke(stroke(1.4f)); g.fill(p); g.draw(p);
                g.fill(new RoundRectangle2D.Double(16, 5, 2.6, 14, 1.2, 1.2));
            }
            case PREV -> {
                Path2D p = new Path2D.Double();
                p.moveTo(18.5, 5.5); p.lineTo(9, 12); p.lineTo(18.5, 18.5); p.closePath();
                g.setStroke(stroke(1.4f)); g.fill(p); g.draw(p);
                g.fill(new RoundRectangle2D.Double(5.4, 5, 2.6, 14, 1.2, 1.2));
            }
            case SHUFFLE -> {
                g.setStroke(stroke(1.9f));
                Path2D a = new Path2D.Double();
                a.moveTo(3.5, 7); a.lineTo(7, 7); a.curveTo(11, 7, 12.5, 17, 16.5, 17); a.lineTo(19.5, 17);
                Path2D b = new Path2D.Double();
                b.moveTo(3.5, 17); b.lineTo(7, 17); b.curveTo(9, 17, 10, 14.5, 11, 12.5);
                Path2D b2 = new Path2D.Double();
                b2.moveTo(13, 11.2); b2.curveTo(14, 9, 15, 7, 16.5, 7); b2.lineTo(19.5, 7);
                g.draw(a); g.draw(b); g.draw(b2);
                g.draw(arrowHead(19.5, 7, 0)); g.draw(arrowHead(19.5, 17, 0));
            }
            case REPEAT, REPEAT_ONE -> {
                g.setStroke(stroke(1.9f));
                Path2D p = new Path2D.Double();
                p.moveTo(5, 11); p.lineTo(5, 9.5); p.curveTo(5, 8, 6, 7, 7.5, 7); p.lineTo(19, 7);
                Path2D q = new Path2D.Double();
                q.moveTo(19, 13); q.lineTo(19, 14.5); q.curveTo(19, 16, 18, 17, 16.5, 17); q.lineTo(5, 17);
                g.draw(p); g.draw(q);
                g.draw(arrowHead(19, 7, 0)); g.draw(arrowHead(5, 17, Math.PI));
                if (t == Type.REPEAT_ONE) {
                    g.fill(new Ellipse2D.Double(9, 8.2, 7.6, 7.6));
                    g.setColor(Theme.BG);
                    g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 7));
                    FontMetrics fm = g.getFontMetrics();
                    g.drawString("1", (float) (12.8 - fm.stringWidth("1") / 2.0), 14.5f);
                    g.setColor(color);
                }
            }
            case VOLUME, VOLUME_MUTE -> {
                Path2D p = new Path2D.Double();
                p.moveTo(4, 9.5); p.lineTo(7.5, 9.5); p.lineTo(12, 5.5); p.lineTo(12, 18.5); p.lineTo(7.5, 14.5); p.lineTo(4, 14.5); p.closePath();
                g.setStroke(stroke(1.4f)); g.fill(p); g.draw(p);
                g.setStroke(stroke(1.8f));
                if (t == Type.VOLUME) {
                    g.draw(new Arc2D.Double(9.5, 8.5, 7, 7, -55, 110, Arc2D.OPEN));
                    g.draw(new Arc2D.Double(8, 5.5, 12.5, 13, -55, 110, Arc2D.OPEN));
                } else {
                    g.draw(new Line2D.Double(15.5, 9.5, 20.5, 14.5));
                    g.draw(new Line2D.Double(20.5, 9.5, 15.5, 14.5));
                }
            }
            case DEVICES, SPEAKER -> {
                g.setStroke(stroke(1.8f));
                g.draw(new RoundRectangle2D.Double(6, 3, 12, 18, 3, 3));
                g.draw(new Ellipse2D.Double(9, 10.5, 6, 6));
                g.fill(new Ellipse2D.Double(11, 5.5, 2, 2));
            }
            case COMPUTER -> {
                g.setStroke(stroke(1.8f));
                g.draw(new RoundRectangle2D.Double(3, 4.5, 18, 12, 2.5, 2.5));
                g.draw(new Line2D.Double(9, 20, 15, 20));
                g.draw(new Line2D.Double(12, 16.5, 12, 20));
            }
            case PHONE -> {
                g.setStroke(stroke(1.8f));
                g.draw(new RoundRectangle2D.Double(7, 2.5, 10, 19, 3, 3));
                g.draw(new Line2D.Double(10.5, 18.3, 13.5, 18.3));
            }
            case NOW_PLAYING -> {
                g.setStroke(stroke(1.8f));
                g.draw(new Ellipse2D.Double(3.5, 3.5, 17, 17));
                g.fill(new Ellipse2D.Double(9.5, 9.5, 5, 5));
            }
            case LIBRARY -> {
                g.setStroke(stroke(1.9f));
                g.draw(new Line2D.Double(5, 4, 5, 20));
                g.draw(new Line2D.Double(10, 4, 10, 20));
                Path2D p = new Path2D.Double();
                p.moveTo(14, 5); p.lineTo(17.5, 4); p.lineTo(21, 19.3); p.lineTo(17.5, 20.3); p.closePath();
                g.draw(p);
            }
            case SEARCH -> {
                g.setStroke(stroke(2f));
                g.draw(new Ellipse2D.Double(4, 4, 12, 12));
                g.draw(new Line2D.Double(14.8, 14.8, 20, 20));
            }
            case WRAPPED -> {
                g.setStroke(stroke(1.8f));
                g.fill(new RoundRectangle2D.Double(4, 12, 3.6, 8, 1.4, 1.4));
                g.fill(new RoundRectangle2D.Double(10.2, 7, 3.6, 13, 1.4, 1.4));
                g.fill(new RoundRectangle2D.Double(16.4, 3.5, 3.6, 16.5, 1.4, 1.4));
            }
            case SETTINGS -> {
                g.setStroke(stroke(1.8f));
                Path2D gear = new Path2D.Double();
                int teeth = 8;
                for (int i = 0; i < teeth * 2; i++) {
                    double ang = Math.PI * i / teeth;
                    double r = (i % 2 == 0) ? 8.6 : 6.6;
                    double a1 = ang - Math.PI / (teeth * 2.6), a2 = ang + Math.PI / (teeth * 2.6);
                    double x1 = 12 + r * Math.cos(a1), y1 = 12 + r * Math.sin(a1);
                    double x2 = 12 + r * Math.cos(a2), y2 = 12 + r * Math.sin(a2);
                    if (i == 0) gear.moveTo(x1, y1); else gear.lineTo(x1, y1);
                    gear.lineTo(x2, y2);
                }
                gear.closePath();
                g.draw(gear);
                g.draw(new Ellipse2D.Double(9, 9, 6, 6));
            }
            case REFRESH -> {
                g.setStroke(stroke(1.9f));
                g.draw(new Arc2D.Double(4.5, 4.5, 15, 15, 60, 290, Arc2D.OPEN));
                Path2D p = new Path2D.Double();
                p.moveTo(15.5, 3); p.lineTo(16.3, 6.4); p.lineTo(12.8, 7.3);
                g.draw(p);
            }
            case CLOSE -> {
                g.setStroke(stroke(2f));
                g.draw(new Line2D.Double(6, 6, 18, 18));
                g.draw(new Line2D.Double(18, 6, 6, 18));
            }
            case MUSIC -> {
                g.setStroke(stroke(1.9f));
                g.draw(new Line2D.Double(9.5, 17, 9.5, 5.5));
                g.draw(new Line2D.Double(9.5, 5.5, 19, 3.8));
                g.draw(new Line2D.Double(19, 3.8, 19, 15));
                g.fill(new Ellipse2D.Double(4.5, 14.2, 5.6, 5.6));
                g.fill(new Ellipse2D.Double(14, 12.2, 5.6, 5.6));
            }
            case HEART -> {
                Path2D p = new Path2D.Double();
                p.moveTo(12, 20);
                p.curveTo(4, 14.5, 3, 11, 3, 8.5);
                p.curveTo(3, 5.6, 5.3, 3.8, 7.7, 3.8);
                p.curveTo(9.6, 3.8, 11.1, 4.9, 12, 6.4);
                p.curveTo(12.9, 4.9, 14.4, 3.8, 16.3, 3.8);
                p.curveTo(18.7, 3.8, 21, 5.6, 21, 8.5);
                p.curveTo(21, 11, 20, 14.5, 12, 20);
                p.closePath();
                g.fill(p);
            }
            case USER -> {
                g.setStroke(stroke(1.8f));
                g.draw(new Ellipse2D.Double(8, 3.5, 8, 8));
                g.draw(new Arc2D.Double(4, 13.5, 16, 14, 0, 180, Arc2D.OPEN));
            }
            case LOGOUT -> {
                g.setStroke(stroke(1.8f));
                Path2D p = new Path2D.Double();
                p.moveTo(10, 4); p.lineTo(5.5, 4); p.lineTo(5.5, 20); p.lineTo(10, 20);
                g.draw(p);
                g.draw(new Line2D.Double(10, 12, 20, 12));
                g.draw(arrowHead(20, 12, 0));
            }
            case EXTERNAL -> {
                g.setStroke(stroke(1.8f));
                Path2D p = new Path2D.Double();
                p.moveTo(11, 5); p.lineTo(5, 5); p.lineTo(5, 19); p.lineTo(19, 19); p.lineTo(19, 13);
                g.draw(p);
                g.draw(new Line2D.Double(12, 12, 19.5, 4.5));
                Path2D a = new Path2D.Double();
                a.moveTo(14, 4.5); a.lineTo(19.5, 4.5); a.lineTo(19.5, 10);
                g.draw(a);
            }
            case CPU -> {
                g.setStroke(stroke(1.7f));
                g.draw(new RoundRectangle2D.Double(6, 6, 12, 12, 2.5, 2.5));
                g.fill(new RoundRectangle2D.Double(9.5, 9.5, 5, 5, 1, 1));
                for (int i = 0; i < 3; i++) {
                    double o = 9 + i * 3;
                    g.draw(new Line2D.Double(o, 3, o, 6)); g.draw(new Line2D.Double(o, 18, o, 21));
                    g.draw(new Line2D.Double(3, o, 6, o)); g.draw(new Line2D.Double(18, o, 21, o));
                }
            }
            case MEMORY -> {
                g.setStroke(stroke(1.7f));
                g.draw(new RoundRectangle2D.Double(3, 7, 18, 10, 2, 2));
                for (int i = 0; i < 4; i++) g.fill(new Rectangle2D.Double(6 + i * 3.6, 9.8, 2, 4.4));
                for (int i = 0; i < 5; i++) g.draw(new Line2D.Double(5 + i * 3.5, 17, 5 + i * 3.5, 19.5));
            }
            case QUEUE -> {
                g.setStroke(stroke(1.9f));
                g.draw(new Line2D.Double(4, 6, 20, 6));
                g.draw(new Line2D.Double(4, 11, 20, 11));
                g.draw(new Line2D.Double(4, 16, 11, 16));
                Path2D p = new Path2D.Double();
                p.moveTo(14.5, 13.5); p.lineTo(20.5, 17); p.lineTo(14.5, 20.5); p.closePath();
                g.setStroke(stroke(1.2f)); g.fill(p); g.draw(p);
            }
            case LYRICS -> {
                // Microfono
                g.setStroke(stroke(1.8f));
                g.draw(new RoundRectangle2D.Double(9, 2.8, 6, 11.2, 6, 6));
                g.draw(new java.awt.geom.Arc2D.Double(5.5, 5.5, 13, 12, 180, 180, java.awt.geom.Arc2D.OPEN));
                g.draw(new Line2D.Double(12, 17.5, 12, 21));
                g.draw(new Line2D.Double(8.8, 21, 15.2, 21));
            }
            case LOG -> {
                g.setStroke(stroke(1.8f));
                g.draw(new RoundRectangle2D.Double(4.5, 3.5, 15, 17, 2.5, 2.5));
                g.draw(new Line2D.Double(8, 8.5, 16, 8.5));
                g.draw(new Line2D.Double(8, 12, 16, 12));
                g.draw(new Line2D.Double(8, 15.5, 13, 15.5));
            }
            case CHECK -> {
                g.setStroke(stroke(2.2f));
                Path2D p = new Path2D.Double();
                p.moveTo(5, 12.5); p.lineTo(10, 17.5); p.lineTo(19, 7);
                g.draw(p);
            }
            case CHEVRON_LEFT -> {
                g.setStroke(stroke(2.2f));
                Path2D p = new Path2D.Double();
                p.moveTo(15, 5); p.lineTo(8, 12); p.lineTo(15, 19);
                g.draw(p);
            }
            case CHEVRON_RIGHT -> {
                g.setStroke(stroke(2.2f));
                Path2D p = new Path2D.Double();
                p.moveTo(9, 5); p.lineTo(16, 12); p.lineTo(9, 19);
                g.draw(p);
            }
            case LOGO -> {
                g.fill(new Ellipse2D.Double(1, 1, 22, 22));
                g.setColor(Theme.ON_ACCENT);
                double[][] bars = {{6.2, 10, 6}, {9.6, 7, 12}, {13, 5, 14}, {16.4, 8.5, 9}};
                for (double[] b : bars) g.fill(new RoundRectangle2D.Double(b[0], b[1], 2.4, b[2], 2.4, 2.4));
                g.setColor(color);
            }
        }
    }

    private static Shape arrowHead(double x, double y, double angle) {
        Path2D p = new Path2D.Double();
        p.moveTo(-3, -3); p.lineTo(0, 0); p.lineTo(-3, 3);
        AffineTransform at = new AffineTransform();
        at.translate(x, y);
        at.rotate(angle);
        return at.createTransformedShape(p);
    }
}
