package com.spotlite.lyrics;

import com.spotlite.util.JsonHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Testi dei brani da LRCLIB (https://lrclib.net): servizio pubblico e gratuito, senza chiave API.
 *
 * Impatto sulle prestazioni: una sola richiesta (~5–15 KB) per brano, solo quando il testo viene
 * mostrato; cache LRU in memoria (40 brani) e deduplicazione delle richieste in corso.
 */
public final class LyricsService {

    private static final Logger logger = LogManager.getLogger(LyricsService.class);
    private static final String BASE = "https://lrclib.net/api";
    private static final int CACHE_SIZE = 40;

    private final String userAgent;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "spotlite-lyrics");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Lyrics> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Lyrics> e) { return size() > CACHE_SIZE; }
    };
    private final Map<String, CompletableFuture<Lyrics>> inFlight = new LinkedHashMap<>();

    public LyricsService(String appVersion) {
        this.userAgent = "SpotLite/" + appVersion + " (https://github.com/Shadow-fede/SpotLite)";
    }

    public static String key(String title, String artist) {
        return Lyrics.normalize(Lyrics.primaryArtist(artist)) + "|" + Lyrics.normalize(title);
    }

    /** Testo già in cache (null se non ancora scaricato). */
    public synchronized Lyrics cached(String title, String artist) {
        return cache.get(key(title, artist));
    }

    /** Scarica (o restituisce dalla cache) il testo del brano; non lancia eccezioni: in caso di errore completa con NONE. */
    public synchronized CompletableFuture<Lyrics> fetch(String title, String artist, String album, long durationMs) {
        String k = key(title, artist);
        Lyrics hit = cache.get(k);
        if (hit != null) return CompletableFuture.completedFuture(hit);
        CompletableFuture<Lyrics> running = inFlight.get(k);
        if (running != null) return running;
        CompletableFuture<Lyrics> raw = CompletableFuture.supplyAsync(() -> load(title, artist, album, durationMs), executor);
        CompletableFuture<Lyrics> result = raw
                .thenApply(r -> r == NETWORK_ERROR ? Lyrics.NONE : r)
                .exceptionally(e -> Lyrics.NONE);
        inFlight.put(k, result);
        raw.whenComplete((res, err) -> {
            synchronized (LyricsService.this) {
                inFlight.remove(k);
                // Gli errori di rete non vanno in cache: si potrà riprovare
                if (err == null && res != null && res != NETWORK_ERROR) cache.put(k, res);
            }
        });
        return result;
    }

    private static final Lyrics NETWORK_ERROR = new Lyrics(java.util.List.of(), "", false, "error");

    private Lyrics load(String title, String artist, String album, long durationMs) {
        String artist1 = Lyrics.primaryArtist(artist);
        String clean = Lyrics.cleanTitle(title);
        Lyrics plainOnly = null; // testo senza tempi: si usa solo se la ricerca non trova di meglio
        try {
            // 1) Corrispondenza esatta (titolo, artista, album, durata ±2 s): richiede tutti i campi
            if (album != null && !album.isBlank() && durationMs > 0) {
                HttpResponse<String> r = get("/get?track_name=" + enc(clean) + "&artist_name=" + enc(artist1)
                        + "&album_name=" + enc(album) + "&duration=" + Math.round(durationMs / 1000.0));
                if (r.statusCode() == 200) {
                    Lyrics l = fromJson(JsonHelper.parseObject(r.body()));
                    if (l != null && (l.isSynced() || l.instrumental())) return l;
                    if (l != null && !l.isEmpty()) plainOnly = l;
                } else if (r.statusCode() != 404) {
                    logger.warn("[LYRICS] LRCLIB /get ha risposto {}", r.statusCode());
                }
            }

            // 2) Ricerca: miglior candidato con testo sincronizzato e durata più vicina
            HttpResponse<String> s = get("/search?track_name=" + enc(clean) + "&artist_name=" + enc(artist1));
            if (s.statusCode() != 200) {
                if (plainOnly != null) return plainOnly;
                return s.statusCode() >= 500 ? NETWORK_ERROR : Lyrics.NONE;
            }
            JsonHelper.JsonArray arr = JsonHelper.parseArray(s.body());
            if (arr == null) return plainOnly != null ? plainOnly : Lyrics.NONE;
            JsonHelper.JsonObject best = null;
            double bestScore = Double.MAX_VALUE;
            for (Object o : arr) {
                if (!(o instanceof JsonHelper.JsonObject c)) continue;
                boolean synced = !c.getString("syncedLyrics", "").isBlank() && !"null".equals(c.getString("syncedLyrics", ""));
                boolean plain = !c.getString("plainLyrics", "").isBlank() && !"null".equals(c.getString("plainLyrics", ""));
                if (!synced && !plain && !c.getBoolean("instrumental", false)) continue;
                double dur = durationOf(c);
                double diff = durationMs > 0 && dur > 0 ? Math.abs(dur - durationMs / 1000.0) : 0;
                if (durationMs > 0 && dur > 0 && diff > 8) continue; // altra versione del brano
                double score = diff + (synced ? 0 : 30);
                if (score < bestScore) {
                    bestScore = score;
                    best = c;
                }
            }
            Lyrics l = fromJson(best);
            if (plainOnly != null && (l == null || !l.isSynced())) return plainOnly;
            return l != null ? l : Lyrics.NONE;
        } catch (java.io.IOException e) {
            logger.warn("[LYRICS] Rete non disponibile: {}", e.getMessage());
            return plainOnly != null ? plainOnly : NETWORK_ERROR;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return NETWORK_ERROR;
        } catch (Exception e) {
            logger.warn("[LYRICS] Risposta non valida: {}", e.getMessage());
            return Lyrics.NONE;
        }
    }

    private static double durationOf(JsonHelper.JsonObject c) {
        Object d = c.get("duration");
        return d instanceof Number n ? n.doubleValue() : 0;
    }

    static Lyrics fromJson(JsonHelper.JsonObject o) {
        if (o == null) return null;
        String synced = o.getString("syncedLyrics", "");
        String plain = o.getString("plainLyrics", "");
        if ("null".equals(synced)) synced = "";
        if ("null".equals(plain)) plain = "";
        boolean instrumental = o.getBoolean("instrumental", false);
        return new Lyrics(Lyrics.parseLrc(synced), plain, instrumental, "LRCLIB");
    }

    private HttpResponse<String> get(String pathAndQuery) throws java.io.IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(BASE + pathAndQuery))
                .header("User-Agent", userAgent)
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }
}
