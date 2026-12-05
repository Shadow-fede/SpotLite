package com.spotlite.gui;

import com.spotlite.config.AppConfig;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Caricamento asincrono delle copertine (album/singolo/playlist) con cache in memoria e su disco.
 * Le callback vengono eseguite sull'EDT di Swing.
 */
public final class ImageCache {
    private static final ImageCache INSTANCE = new ImageCache();

    public static ImageCache get() { return INSTANCE; }

    private final Map<String, BufferedImage> memory = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> e) { return size() > 160; }
    });
    private final Map<String, List<Consumer<BufferedImage>>> inFlight = new HashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "spotlite-images");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final Path diskDir;

    private ImageCache() {
        Path dir = null;
        try {
            dir = AppConfig.getCacheDir().resolve("covers");
            Files.createDirectories(dir);
        } catch (Exception ignored) {}
        this.diskDir = dir;
    }

    /** Immagine già in memoria (o null). */
    public BufferedImage peek(String url) {
        return url == null ? null : memory.get(url);
    }

    public void load(String url, Consumer<BufferedImage> callback) {
        if (url == null || url.isBlank()) {
            callback.accept(null);
            return;
        }
        BufferedImage cached = memory.get(url);
        if (cached != null) {
            callback.accept(cached);
            return;
        }
        synchronized (inFlight) {
            List<Consumer<BufferedImage>> waiting = inFlight.get(url);
            if (waiting != null) {
                waiting.add(callback);
                return;
            }
            List<Consumer<BufferedImage>> list = new ArrayList<>();
            list.add(callback);
            inFlight.put(url, list);
        }
        pool.submit(() -> {
            BufferedImage img = fetch(url);
            if (img != null) memory.put(url, img);
            List<Consumer<BufferedImage>> cbs;
            synchronized (inFlight) {
                cbs = inFlight.remove(url);
            }
            if (cbs != null) {
                SwingUtilities.invokeLater(() -> cbs.forEach(cb -> {
                    try { cb.accept(img); } catch (Exception ignored) {}
                }));
            }
        });
    }

    private BufferedImage fetch(String url) {
        Path file = null;
        try {
            if (diskDir != null) {
                file = diskDir.resolve(sha1(url) + ".img");
                if (Files.isRegularFile(file)) {
                    BufferedImage img = ImageIO.read(file.toFile());
                    if (img != null) return normalize(img);
                }
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(12)).GET().build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200) return null;
            byte[] data = resp.body();
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(data));
            if (img == null) return null;
            if (file != null) {
                try { Files.write(file, data); } catch (Exception ignored) {}
            }
            return normalize(img);
        } catch (Exception e) {
            return null;
        }
    }

    /** Riduce le immagini molto grandi e converte in ARGB per un disegno veloce. */
    private static BufferedImage normalize(BufferedImage src) {
        int max = 640;
        int w = src.getWidth(), h = src.getHeight();
        double scale = Math.min(1.0, (double) max / Math.max(w, h));
        int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
        BufferedImage out = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        Theme.hq(g);
        g.drawImage(src, 0, 0, nw, nh, null);
        g.dispose();
        return out;
    }

    /** Colore dominante "vivace" dell'immagine, usato per lo sfondo ambientale. */
    public static Color dominantColor(BufferedImage img, Color fallback) {
        if (img == null) return fallback;
        int step = Math.max(1, Math.min(img.getWidth(), img.getHeight()) / 24);
        long r = 0, g = 0, b = 0, weightSum = 0;
        float[] hsb = new float[3];
        for (int y = 0; y < img.getHeight(); y += step) {
            for (int x = 0; x < img.getWidth(); x += step) {
                int p = img.getRGB(x, y);
                int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
                Color.RGBtoHSB(pr, pg, pb, hsb);
                if (hsb[2] < 0.12f) continue;
                int w = 1 + (int) (hsb[1] * 10) + (hsb[2] > 0.25f ? 2 : 0);
                r += (long) pr * w; g += (long) pg * w; b += (long) pb * w;
                weightSum += w;
            }
        }
        if (weightSum == 0) return fallback;
        Color avg = new Color((int) (r / weightSum), (int) (g / weightSum), (int) (b / weightSum));
        Color.RGBtoHSB(avg.getRed(), avg.getGreen(), avg.getBlue(), hsb);
        // Saturazione e luminosità controllate per restare leggibili su sfondo scuro
        return Color.getHSBColor(hsb[0], Math.min(0.85f, Math.max(0.35f, hsb[1] * 1.25f)), Math.min(0.62f, Math.max(0.32f, hsb[2])));
    }

    private static String sha1(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
