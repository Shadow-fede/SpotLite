package com.spotlite.android;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Risolutore universale di stream audio completo per la riproduzione diretta su Android.
 * Risolve la traccia a lunghezza intera (full-length) interrogando istanze audio ad alta
 * affidabilità (Invidious, Piped) per ottenere il flusso MP3/M4A/AAC dell'intero brano.
 * Se lo stream full-length non è temporaneamente raggiungibile, ripiega in modo intelligente
 * sulle CDN di anteprima (Spotify, iTunes, Deezer) per garantire continuità di riproduzione.
 */
public class AudioStreamResolver {

    private static final String TAG = "SpotLite_Resolver";

    /**
     * Stream risolto. {@code bitrateKbps} = 0 se sconosciuto; {@code fallbackUrl} (facoltativo) e' uno stream
     * AAC di qualita' normale da usare se il dispositivo non riesce a riprodurre quello scelto.
     */
    public record ResolvedAudio(String url, boolean isFullLength, String source, int bitrateKbps, String fallbackUrl) {
        public ResolvedAudio(String url, boolean isFullLength, String source) {
            this(url, isFullLength, source, 0, "");
        }
    }

    /** Qualita' effettiva richiesta per lo stream locale. */
    public enum Quality {
        LOW(48), NORMAL(128), HIGH(160);

        public final int targetKbps;

        Quality(int kbps) { this.targetKbps = kbps; }
    }

    public interface StreamCallback {
        void onResolved(ResolvedAudio audio);
    }

    // Istanze Invidious ad alta disponibilità con supporto API v1 e streaming audio itag 140
    private static final String[] INVIDIOUS_INSTANCES = new String[]{
            "https://inv.tux.pizza",
            "https://invidious.nerdvpn.de",
            "https://invidious.drgns.space",
            "https://yewtu.be",
            "https://invidious.projectsegfau.lt"
    };

    // Istanze Piped API di riserva per stream audio diretti
    private static final String[] PIPED_INSTANCES = new String[]{
            "https://api.piped.privacy.com.de",
            "https://pipedapi.kavin.rocks"
    };

    /**
     * Risolve lo stream audio prioritizzando la versione COMPLETA della canzone.
     * Non si limita ai 30 secondi di anteprima.
     */
    public static void resolveStreamUrl(String trackName, String artistName, String fallbackPreview, StreamCallback callback) {
        resolveStreamUrl(trackName, artistName, fallbackPreview, Quality.NORMAL, callback);
    }

    public static void resolveStreamUrl(String trackName, String artistName, String fallbackPreview, Quality quality, StreamCallback callback) {
        new Thread(() -> {
            String query = (trackName + " " + (artistName != null ? artistName : "")).trim();
            Log.i(TAG, "Risoluzione stream audio completo per: " + query);

            // 1. Risoluzione Invidious / YouTube Audio (100% brano completo)
            ResolvedAudio fullAudio = resolveFromInvidious(query, quality);
            if (fullAudio != null && fullAudio.url() != null && !fullAudio.url().isBlank()) {
                Log.i(TAG, "Trovato stream COMPLETO via Invidious (" + fullAudio.source() + "): " + fullAudio.url());
                callback.onResolved(fullAudio);
                return;
            }

            // 2. Risoluzione Piped API (100% brano completo)
            fullAudio = resolveFromPiped(query, quality);
            if (fullAudio != null && fullAudio.url() != null && !fullAudio.url().isBlank()) {
                Log.i(TAG, "Trovato stream COMPLETO via Piped (" + fullAudio.source() + "): " + fullAudio.url());
                callback.onResolved(fullAudio);
                return;
            }

            // 3. Fallback Anteprima (Spotify Preview URL se disponibile)
            if (fallbackPreview != null && !fallbackPreview.isBlank()) {
                Log.w(TAG, "Stream completo non disponibile. Utilizzo fallback anteprima Spotify per: " + query);
                callback.onResolved(new ResolvedAudio(fallbackPreview, false, "Spotify Preview (30s)"));
                return;
            }

            // 4. Fallback CDN iTunes (30s)
            String preview = resolveFromItunes(trackName, artistName);
            if (preview != null && !preview.isBlank()) {
                Log.w(TAG, "Utilizzo fallback anteprima iTunes per: " + query);
                callback.onResolved(new ResolvedAudio(preview, false, "iTunes Preview (30s)"));
                return;
            }

            // 5. Fallback CDN Deezer (30s)
            preview = resolveFromDeezer(trackName, artistName);
            if (preview != null && !preview.isBlank()) {
                Log.w(TAG, "Utilizzo fallback anteprima Deezer per: " + query);
                callback.onResolved(new ResolvedAudio(preview, false, "Deezer Preview (30s)"));
                return;
            }

            Log.e(TAG, "Nessuno stream audio (completo o anteprima) trovato per: " + query);
            callback.onResolved(null);
        }).start();
    }

    /**
     * Formati audio YouTube: itag 139 = AAC ~48 kbps, 140 = AAC ~128 kbps, 251 = Opus/WebM ~160 kbps.
     * Per l'alta qualita' si usa Opus con AAC 128 kbps come ripiego.
     */
    private static ResolvedAudio invidiousStream(String instance, String videoId, Quality quality) {
        String base = instance + "/latest_version?id=" + videoId + "&itag=";
        return switch (quality) {
            case LOW -> new ResolvedAudio(base + "139", true, instance, 48, base + "140");
            case HIGH -> new ResolvedAudio(base + "251", true, instance, 160, base + "140");
            default -> new ResolvedAudio(base + "140", true, instance, 128, "");
        };
    }

    private static ResolvedAudio resolveFromInvidious(String query, Quality quality) {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        for (String instance : INVIDIOUS_INSTANCES) {
            try {
                String searchUrl = instance + "/api/v1/search?q=" + encoded + "&type=video";
                HttpURLConnection conn = (HttpURLConnection) new URL(searchUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "SpotLite/2.0 (Android; Linux)");
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);

                if (conn.getResponseCode() == 200) {
                    String jsonText = readString(conn);
                    JSONArray results = new JSONArray(jsonText);
                    for (int i = 0; i < results.length(); i++) {
                        JSONObject item = results.optJSONObject(i);
                        if (item == null) continue;
                        String videoId = item.optString("videoId", "");
                        if (!videoId.isBlank()) {
                            return invidiousStream(instance, videoId, quality);
                        }
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "Invidious istanza fallita (" + instance + "): " + e.getMessage());
            }
        }
        return null;
    }

    /**
     * Sceglie tra gli audioStreams di Piped quello piu' vicino alla qualita' richiesta:
     * bassa = bitrate minimo, normale = AAC piu' vicino a 128 kbps, alta = bitrate massimo.
     * Restituisce anche uno stream AAC come ripiego.
     */
    static ResolvedAudio pickPipedStream(JSONArray audioStreams, Quality quality, String instance) {
        JSONObject best = null, aac = null;
        int bestScore = Integer.MAX_VALUE;
        int aacScore = Integer.MAX_VALUE;
        for (int s = 0; s < audioStreams.length(); s++) {
            JSONObject as = audioStreams.optJSONObject(s);
            if (as == null || as.optString("url", "").isBlank()) continue;
            String mime = as.optString("mimeType", "");
            boolean isAac = mime.contains("audio/mp4") || mime.contains("audio/aac");
            boolean playable = isAac || mime.contains("audio/webm") || mime.contains("opus");
            if (!playable) continue;
            int kbps = as.optInt("bitrate", 0) / 1000;
            int score = switch (quality) {
                case LOW -> kbps;
                case HIGH -> -kbps;
                default -> Math.abs(kbps - 128) + (isAac ? 0 : 1000);
            };
            if (score < bestScore) { bestScore = score; best = as; }
            int aDist = Math.abs(kbps - 128);
            if (isAac && aDist < aacScore) { aacScore = aDist; aac = as; }
        }
        if (best == null) return null;
        String fallback = (aac != null && aac != best) ? aac.optString("url", "") : "";
        return new ResolvedAudio(best.optString("url"), true, instance, best.optInt("bitrate", 0) / 1000, fallback);
    }

    private static ResolvedAudio resolveFromPiped(String query, Quality quality) {
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
        for (String instance : PIPED_INSTANCES) {
            try {
                String searchUrl = instance + "/search?q=" + encoded + "&filter=music_songs";
                HttpURLConnection conn = (HttpURLConnection) new URL(searchUrl).openConnection();
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "SpotLite/2.0 (Android; Linux)");
                conn.setConnectTimeout(3500);
                conn.setReadTimeout(3500);

                if (conn.getResponseCode() == 200) {
                    JSONObject json = new JSONObject(readString(conn));
                    JSONArray items = json.optJSONArray("items");
                    if (items != null && items.length() > 0) {
                        JSONObject first = items.optJSONObject(0);
                        String itemUrl = first.optString("url", "");
                        String videoId = "";
                        if (itemUrl.contains("v=")) {
                            videoId = itemUrl.substring(itemUrl.indexOf("v=") + 2);
                            if (videoId.contains("&")) videoId = videoId.substring(0, videoId.indexOf("&"));
                        }
                        if (!videoId.isBlank()) {
                            // Recupera lo stream audio diretto
                            String streamInfoUrl = instance + "/streams/" + videoId;
                            HttpURLConnection streamConn = (HttpURLConnection) new URL(streamInfoUrl).openConnection();
                            streamConn.setRequestMethod("GET");
                            streamConn.setRequestProperty("User-Agent", "SpotLite/2.0 (Android; Linux)");
                            streamConn.setConnectTimeout(3500);
                            streamConn.setReadTimeout(3500);

                            if (streamConn.getResponseCode() == 200) {
                                JSONObject streamJson = new JSONObject(readString(streamConn));
                                JSONArray audioStreams = streamJson.optJSONArray("audioStreams");
                                if (audioStreams != null && audioStreams.length() > 0) {
                                    ResolvedAudio picked = pickPipedStream(audioStreams, quality, instance);
                                    if (picked != null) return picked;
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                Log.d(TAG, "Piped istanza fallita (" + instance + "): " + e.getMessage());
            }
        }
        return null;
    }

    private static String resolveFromItunes(String title, String artist) {
        try {
            String query = (title + " " + (artist != null ? artist : "")).trim();
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            URL url = new URL("https://itunes.apple.com/search?term=" + encoded + "&entity=song&limit=1");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "SpotLite/2.0 (Android; Mobile)");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);

            if (conn.getResponseCode() == 200) {
                JSONObject json = new JSONObject(readString(conn));
                JSONArray results = json.optJSONArray("results");
                if (results != null && results.length() > 0) {
                    return results.getJSONObject(0).optString("previewUrl", null);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Errore risoluzione iTunes: " + e.getMessage());
        }
        return null;
    }

    private static String resolveFromDeezer(String title, String artist) {
        try {
            String query = (title + " " + (artist != null ? artist : "")).trim();
            String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8);
            URL url = new URL("https://api.deezer.com/search?q=" + encoded + "&limit=1");
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "SpotLite/2.0 (Android; Mobile)");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);

            if (conn.getResponseCode() == 200) {
                JSONObject json = new JSONObject(readString(conn));
                JSONArray data = json.optJSONArray("data");
                if (data != null && data.length() > 0) {
                    return data.getJSONObject(0).optString("preview", null);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Errore risoluzione Deezer: " + e.getMessage());
        }
        return null;
    }

    private static String readString(HttpURLConnection conn) throws Exception {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            return sb.toString();
        }
    }
}
