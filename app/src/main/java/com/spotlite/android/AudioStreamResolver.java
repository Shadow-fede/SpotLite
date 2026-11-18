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

/**
 * Risolutore universale di stream audio per la riproduzione diretta su Android.
 * Quando l'API Spotify restituisce preview_url nullo (comportamento standard per molti brani),
 * interroga rapidamente le CDN ad altissima disponibilità (iTunes e Deezer) per ottenere
 * un flusso audio MP3/AAC riproducibile direttamente con MediaPlayer senza richiedere
 * autenticazioni o token aggiuntivi.
 */
public class AudioStreamResolver {

    private static final String TAG = "SpotLite_Resolver";

    public interface StreamCallback {
        void onResolved(String streamUrl);
    }

    public static void resolveStreamUrl(String trackName, String artistName, String fallbackPreview, StreamCallback callback) {
        if (fallbackPreview != null && !fallbackPreview.isBlank()) {
            callback.onResolved(fallbackPreview);
            return;
        }

        new Thread(() -> {
            // 1. Risoluzione rapida tramite iTunes Search API (CDN Akamai, zero auth)
            String streamUrl = resolveFromItunes(trackName, artistName);
            if (streamUrl != null && !streamUrl.isBlank()) {
                Log.i(TAG, "Stream audio risolto tramite iTunes CDN per '" + trackName + "': " + streamUrl);
                callback.onResolved(streamUrl);
                return;
            }

            // 2. Risoluzione di secondo livello tramite Deezer API
            streamUrl = resolveFromDeezer(trackName, artistName);
            if (streamUrl != null && !streamUrl.isBlank()) {
                Log.i(TAG, "Stream audio risolto tramite Deezer CDN per '" + trackName + "': " + streamUrl);
                callback.onResolved(streamUrl);
                return;
            }

            Log.w(TAG, "Nessuno stream audio trovato per: " + trackName + " - " + artistName);
            callback.onResolved(null);
        }).start();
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
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);

                    JSONObject json = new JSONObject(sb.toString());
                    JSONArray results = json.optJSONArray("results");
                    if (results != null && results.length() > 0) {
                        return results.getJSONObject(0).optString("previewUrl", null);
                    }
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
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);

                    JSONObject json = new JSONObject(sb.toString());
                    JSONArray data = json.optJSONArray("data");
                    if (data != null && data.length() > 0) {
                        return data.getJSONObject(0).optString("preview", null);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Errore risoluzione Deezer: " + e.getMessage());
        }
        return null;
    }
}
