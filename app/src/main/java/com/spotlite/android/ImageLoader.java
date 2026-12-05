package com.spotlite.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Caricatore leggero di copertine album (nessuna dipendenza esterna).
 * - Cache in memoria (LruCache dimensionata su 1/8 dell'heap)
 * - Cache su disco nella cacheDir dell'app (sopravvive ai riavvii)
 * - Downsampling alla dimensione richiesta per limitare l'uso di RAM
 * - Protezione contro il riciclo delle view nelle RecyclerView (tag con URL)
 */
public final class ImageLoader {

    private static final String TAG = "SpotLite_Image";
    private static volatile ImageLoader instance;

    public interface BitmapCallback {
        void onBitmap(Bitmap bitmap);
    }

    private final LruCache<String, Bitmap> memoryCache;
    private final File diskDir;
    private final ExecutorService executor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private ImageLoader(Context context) {
        int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024);
        memoryCache = new LruCache<>(maxKb / 8) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
        diskDir = new File(context.getCacheDir(), "covers");
        //noinspection ResultOfMethodCallIgnored
        diskDir.mkdirs();
    }

    public static ImageLoader get(Context context) {
        if (instance == null) {
            synchronized (ImageLoader.class) {
                if (instance == null) instance = new ImageLoader(context.getApplicationContext());
            }
        }
        return instance;
    }

    /** Carica l'immagine nella view, mostrando il placeholder finché non è disponibile. */
    public void load(String url, ImageView target, int placeholderRes, int sizePx) {
        if (target == null) return;
        target.setTag(R.id.tag_image_url, url);
        if (url == null || url.isBlank()) {
            target.setImageResource(placeholderRes);
            return;
        }
        Bitmap cached = memoryCache.get(key(url, sizePx));
        if (cached != null) {
            target.setImageBitmap(cached);
            return;
        }
        target.setImageResource(placeholderRes);
        loadBitmap(url, sizePx, bmp -> {
            Object tag = target.getTag(R.id.tag_image_url);
            if (bmp != null && url.equals(tag)) {
                target.setImageBitmap(bmp);
            }
        });
    }

    /** Carica una bitmap in modo asincrono; il callback viene eseguito sul main thread (null se fallisce). */
    public void loadBitmap(String url, int sizePx, BitmapCallback callback) {
        if (url == null || url.isBlank()) {
            mainHandler.post(() -> callback.onBitmap(null));
            return;
        }
        String k = key(url, sizePx);
        Bitmap cached = memoryCache.get(k);
        if (cached != null) {
            mainHandler.post(() -> callback.onBitmap(cached));
            return;
        }
        executor.execute(() -> {
            Bitmap bmp = null;
            try {
                byte[] data = readDisk(url);
                if (data == null) {
                    data = download(url);
                    if (data != null) writeDisk(url, data);
                }
                if (data != null) bmp = decode(data, sizePx);
                if (bmp != null) memoryCache.put(k, bmp);
            } catch (Exception e) {
                Log.d(TAG, "Copertina non disponibile: " + e.getMessage());
            }
            Bitmap result = bmp;
            mainHandler.post(() -> callback.onBitmap(result));
        });
    }

    /** Colore medio "vivace" della bitmap, usato per lo sfondo ambientale del player. */
    public static int dominantColor(Bitmap bmp, int fallback) {
        if (bmp == null) return fallback;
        try {
            Bitmap small = Bitmap.createScaledBitmap(bmp, 24, 24, true);
            long r = 0, g = 0, b = 0, weightSum = 0;
            float[] hsv = new float[3];
            for (int y = 0; y < small.getHeight(); y++) {
                for (int x = 0; x < small.getWidth(); x++) {
                    int c = small.getPixel(x, y);
                    Color.colorToHSV(c, hsv);
                    // Pesa di più i pixel saturi e non troppo scuri/chiari
                    int w = 1 + (int) (hsv[1] * 8) + (hsv[2] > 0.25f && hsv[2] < 0.95f ? 4 : 0);
                    r += (long) Color.red(c) * w;
                    g += (long) Color.green(c) * w;
                    b += (long) Color.blue(c) * w;
                    weightSum += w;
                }
            }
            if (small != bmp) small.recycle();
            if (weightSum == 0) return fallback;
            int color = Color.rgb((int) (r / weightSum), (int) (g / weightSum), (int) (b / weightSum));
            Color.colorToHSV(color, hsv);
            hsv[1] = Math.min(1f, hsv[1] * 1.25f);
            hsv[2] = Math.max(0.35f, Math.min(0.75f, hsv[2]));
            return Color.HSVToColor(hsv);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String key(String url, int sizePx) {
        return url + "#" + sizePx;
    }

    private static Bitmap decode(byte[] data, int sizePx) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, opts);
        int sample = 1;
        if (sizePx > 0) {
            while (opts.outWidth / (sample * 2) >= sizePx && opts.outHeight / (sample * 2) >= sizePx) {
                sample *= 2;
            }
        }
        BitmapFactory.Options real = new BitmapFactory.Options();
        real.inSampleSize = sample;
        return BitmapFactory.decodeByteArray(data, 0, data.length, real);
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(10000);
        conn.setInstanceFollowRedirects(true);
        try {
            if (conn.getResponseCode() != 200) return null;
            try (InputStream in = conn.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    private byte[] readDisk(String url) {
        try {
            File f = new File(diskDir, hash(url));
            if (f.isFile() && f.length() > 0) return Files.readAllBytes(f.toPath());
        } catch (Exception ignored) {}
        return null;
    }

    private void writeDisk(String url, byte[] data) {
        try (FileOutputStream out = new FileOutputStream(new File(diskDir, hash(url)))) {
            out.write(data);
        } catch (Exception ignored) {}
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
