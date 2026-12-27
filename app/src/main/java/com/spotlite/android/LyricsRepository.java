package com.spotlite.android;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Testi dei brani da LRCLIB (https://lrclib.net), servizio pubblico senza chiave API.
 *
 * Impatto sulle prestazioni: una richiesta (~5–15 KB) per brano e solo con il pannello "Testo"
 * aperto; un unico thread in background, cache LRU in memoria (30 brani) e richieste duplicate
 * per lo stesso brano unite in una sola.
 */
public final class LyricsRepository {

    public interface Callback {
        /** Sempre sul thread principale. networkError = true se non è stato possibile contattare LRCLIB. */
        void onResult(Lyrics lyrics, boolean networkError);
    }

    private static final String TAG = "SpotLite.Lyrics";
    private static final String BASE = "https://lrclib.net/api";
    private static final int CACHE_SIZE = 30;

    private final String userAgent;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotlite-lyrics");
        t.setDaemon(true);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Lyrics> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Lyrics> e) { return size() > CACHE_SIZE; }
    };
    private final Map<String, List<Callback>> inFlight = new LinkedHashMap<>();

    public LyricsRepository(String appVersion) {
        this.userAgent = "SpotLite-Android/" + appVersion + " (https://github.com/Shadow-fede/SpotLite)";
    }

    public static String key(String title, String artist) {
        return Lyrics.normalize(Lyrics.primaryArtist(artist)) + "|" + Lyrics.normalize(title);
    }

    public synchronized Lyrics cached(String title, String artist) {
        return cache.get(key(title, artist));
    }

    public void fetch(String title, String artist, String album, long durationMs, Callback cb) {
        String k = key(title, artist);
        synchronized (this) {
            Lyrics hit = cache.get(k);
            if (hit != null) {
                main.post(() -> cb.onResult(hit, false));
                return;
            }
            List<Callback> waiting = inFlight.get(k);
            if (waiting != null) {
                waiting.add(cb);
                return;
            }
            List<Callback> list = new ArrayList<>();
            list.add(cb);
            inFlight.put(k, list);
        }
        executor.execute(() -> {
            Lyrics result;
            boolean networkError = false;
            try {
                result = load(title, artist, album, durationMs);
            } catch (IOException e) {
                Log.w(TAG, "Rete non disponibile: " + e.getMessage());
                result = Lyrics.NONE;
                networkError = true;
            } catch (Exception e) {
                Log.w(TAG, "Risposta non valida: " + e.getMessage());
                result = Lyrics.NONE;
            }
            List<Callback> callbacks;
            synchronized (this) {
                if (!networkError) cache.put(k, result);
                callbacks = inFlight.remove(k);
            }
            final Lyrics r = result;
            final boolean err = networkError;
            if (callbacks != null) main.post(() -> { for (Callback c : callbacks) c.onResult(r, err); });
        });
    }

    private Lyrics load(String title, String artist, String album, long durationMs) throws Exception {
        String artist1 = Lyrics.primaryArtist(artist);
        String clean = Lyrics.cleanTitle(title);
        Lyrics plainOnly = null; // testo senza tempi: si usa solo se la ricerca non trova di meglio

        // 1) Corrispondenza esatta: richiede titolo, artista, album e durata (±2 s)
        if (album != null && !album.isEmpty() && durationMs > 0) {
            Response r = get("/get?track_name=" + enc(clean) + "&artist_name=" + enc(artist1)
                    + "&album_name=" + enc(album) + "&duration=" + Math.round(durationMs / 1000.0));
            if (r.code == 200) {
                Lyrics l = fromJson(new JSONObject(r.body));
                if (l.isSynced() || l.instrumental()) return l;
                if (!l.isEmpty()) plainOnly = l;
            }
        }

        // 2) Ricerca: candidato con testo sincronizzato e durata più vicina
        Response s;
        try {
            s = get("/search?track_name=" + enc(clean) + "&artist_name=" + enc(artist1));
        } catch (IOException e) {
            if (plainOnly != null) return plainOnly;
            throw e;
        }
        if (s.code != 200 && plainOnly != null) return plainOnly;
        if (s.code >= 500) throw new IOException("LRCLIB HTTP " + s.code);
        if (s.code != 200) return Lyrics.NONE;
        JSONArray arr = new JSONArray(s.body);
        JSONObject best = null;
        double bestScore = Double.MAX_VALUE;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject c = arr.optJSONObject(i);
            if (c == null) continue;
            boolean synced = !str(c, "syncedLyrics").isEmpty();
            boolean plain = !str(c, "plainLyrics").isEmpty();
            if (!synced && !plain && !c.optBoolean("instrumental", false)) continue;
            double dur = c.optDouble("duration", 0);
            double diff = durationMs > 0 && dur > 0 ? Math.abs(dur - durationMs / 1000.0) : 0;
            if (durationMs > 0 && dur > 0 && diff > 8) continue; // altra versione del brano
            double score = diff + (synced ? 0 : 30);
            if (score < bestScore) {
                bestScore = score;
                best = c;
            }
        }
        if (plainOnly != null && (best == null || str(best, "syncedLyrics").isEmpty())) return plainOnly;
        return best != null ? fromJson(best) : Lyrics.NONE;
    }

    private static Lyrics fromJson(JSONObject o) {
        return new Lyrics(Lyrics.parseLrc(str(o, "syncedLyrics")), str(o, "plainLyrics"),
                o.optBoolean("instrumental", false), "LRCLIB");
    }

    /** optString restituisce "null" per i valori null JSON: qui diventano stringa vuota. */
    private static String str(JSONObject o, String key) {
        if (o.isNull(key)) return "";
        return o.optString(key, "");
    }

    private record Response(int code, String body) {}

    private Response get(String pathAndQuery) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(BASE + pathAndQuery).openConnection();
        try {
            c.setConnectTimeout(6000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", userAgent);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return new Response(code, "");
            try (InputStream is = in) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                return new Response(code, bos.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            c.disconnect();
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
