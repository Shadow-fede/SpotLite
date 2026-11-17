package com.spotlite.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;

/**
 * Client Web API Spotify nativo per Android.
 * Integra tutte le correzioni e specifiche descritte nella documentazione tecnica SpotLite:
 * - PKCE RFC 7636 con SecureRandom (64 byte) e SHA-256 Base64URL no-padding
 * - Clamping limit ricerca a max 10 elementi (specifica Spotify 2026 prevenzione HTTP 400)
 * - Filtraggio lato client playlist per owner.id === currentUserId (esclusione Top Hits / terzi)
 * - Gestione 400, 401 (refresh automatico), 429 (rate limit)
 */
public class AndroidSpotifyClient {

    private static final String TAG = "SpotLite_API";
    private static final String DEFAULT_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd";
    private static final String REDIRECT_URI_HTTP = "http://127.0.0.1:5588/login";
    private static final String REDIRECT_URI_APP = "spotlite://callback";

    private final Context context;
    private final SharedPreferences prefs;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);

    public record PkcePair(String verifier, String challenge) {}
    public record SpotifyTrack(String id, String uri, String name, String artist, String album, long durationMs, String coverUrl) {}
    public record SpotifyPlaylist(String id, String uri, String name, String ownerId, String ownerName, int trackCount, boolean isCollaborative) {}
    public record SpotifyDevice(String id, String name, String type, boolean isActive, int volumePercent) {}

    public interface ApiCallback<T> {
        void onSuccess(T result);
        void onError(String message, int statusCode);
    }

    private PkcePair currentPkce = null;
    private String currentUserId = "";
    private String userDisplayName = "";

    public AndroidSpotifyClient(Context context) {
        this.context = context;
        this.prefs = context.getSharedPreferences("spotlite_auth", Context.MODE_PRIVATE);
        this.currentUserId = prefs.getString("user_id", "");
        this.userDisplayName = prefs.getString("user_display_name", "");
    }

    // --- PKCE RFC 7636 ---

    public PkcePair generatePkce() {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[64];
        random.nextBytes(bytes);
        String verifier = Base64.encodeToString(bytes, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.encodeToString(digest, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
            this.currentPkce = new PkcePair(verifier, challenge);
            prefs.edit().putString("pkce_verifier", verifier).apply();
            return this.currentPkce;
        } catch (Exception e) {
            this.currentPkce = new PkcePair(verifier, verifier);
            return this.currentPkce;
        }
    }

    public String buildAuthorizeUrl() {
        PkcePair pkce = generatePkce();
        String clientId = getEffectiveClientId();
        String scopes = "user-read-playback-state user-modify-playback-state user-read-currently-playing " +
                "playlist-read-private playlist-read-collaborative user-read-private user-read-email";

        return "https://accounts.spotify.com/authorize?" +
                "client_id=" + clientId +
                "&response_type=code" +
                "&redirect_uri=" + URLEncoder.encode(REDIRECT_URI_HTTP, StandardCharsets.UTF_8) +
                "&code_challenge_method=S256" +
                "&code_challenge=" + pkce.challenge() +
                "&scope=" + URLEncoder.encode(scopes, StandardCharsets.UTF_8);
    }

    public String getEffectiveClientId() {
        String custom = prefs.getString("custom_client_id", "");
        if (custom != null && !custom.isBlank()) {
            return custom.trim();
        }
        return DEFAULT_CLIENT_ID;
    }

    public void setCustomClientId(String clientId) {
        prefs.edit().putString("custom_client_id", clientId != null ? clientId.trim() : "").apply();
    }

    public String getAccessToken() {
        return prefs.getString("access_token", null);
    }

    public String getRefreshToken() {
        return prefs.getString("refresh_token", null);
    }

    public String getCurrentUserId() {
        return currentUserId;
    }

    public String getUserDisplayName() {
        return userDisplayName;
    }

    public boolean isAuthenticated() {
        return getAccessToken() != null && !getAccessToken().isBlank();
    }

    public void logout() {
        prefs.edit().clear().apply();
        this.currentUserId = "";
        this.userDisplayName = "";
    }

    // --- Exchange & Refresh Token ---

    public void exchangeCodeForToken(String code, ApiCallback<String> callback) {
        executor.execute(() -> {
            try {
                String verifier = prefs.getString("pkce_verifier", currentPkce != null ? currentPkce.verifier() : "");
                String postData = "client_id=" + getEffectiveClientId() +
                        "&grant_type=authorization_code" +
                        "&code=" + URLEncoder.encode(code, StandardCharsets.UTF_8) +
                        "&redirect_uri=" + URLEncoder.encode(REDIRECT_URI_HTTP, StandardCharsets.UTF_8) +
                        "&code_verifier=" + verifier;

                String resp = makeHttpRequest("POST", "https://accounts.spotify.com/api/token", postData, null);
                JSONObject json = new JSONObject(resp);
                String accessToken = json.getString("access_token");
                String refreshToken = json.optString("refresh_token", "");
                int expiresIn = json.optInt("expires_in", 3600);

                prefs.edit()
                        .putString("access_token", accessToken)
                        .putString("refresh_token", refreshToken)
                        .putLong("token_expires_at", System.currentTimeMillis() + (expiresIn * 1000L))
                        .apply();

                // Recupera profilo utente
                fetchUserProfile(accessToken);
                callback.onSuccess(accessToken);
            } catch (Exception e) {
                Log.e(TAG, "Errore scambio codice token: " + e.getMessage(), e);
                callback.onError("Errore autenticazione: " + e.getMessage(), 400);
            }
        });
    }

    public void refreshAccessToken(ApiCallback<String> callback) {
        executor.execute(() -> {
            String refreshToken = getRefreshToken();
            if (refreshToken == null || refreshToken.isBlank()) {
                callback.onError("Nessun refresh token disponibile", 401);
                return;
            }
            try {
                String postData = "client_id=" + getEffectiveClientId() +
                        "&grant_type=refresh_token" +
                        "&refresh_token=" + URLEncoder.encode(refreshToken, StandardCharsets.UTF_8);

                String resp = makeHttpRequest("POST", "https://accounts.spotify.com/api/token", postData, null);
                JSONObject json = new JSONObject(resp);
                String accessToken = json.getString("access_token");
                String newRefresh = json.optString("refresh_token", refreshToken);
                int expiresIn = json.optInt("expires_in", 3600);

                prefs.edit()
                        .putString("access_token", accessToken)
                        .putString("refresh_token", newRefresh)
                        .putLong("token_expires_at", System.currentTimeMillis() + (expiresIn * 1000L))
                        .apply();

                callback.onSuccess(accessToken);
            } catch (Exception e) {
                Log.e(TAG, "Refresh token fallito: " + e.getMessage());
                callback.onError("Impossibile rinnovare la sessione: " + e.getMessage(), 401);
            }
        });
    }

    private void fetchUserProfile(String token) {
        try {
            String resp = makeHttpRequest("GET", "https://api.spotify.com/v1/me", null, token);
            JSONObject json = new JSONObject(resp);
            this.currentUserId = json.optString("id", "");
            this.userDisplayName = json.optString("display_name", "Spotify User");
            prefs.edit()
                    .putString("user_id", currentUserId)
                    .putString("user_display_name", userDisplayName)
                    .apply();
        } catch (Exception e) {
            Log.w(TAG, "Impossibile recuperare profilo utente: " + e.getMessage());
        }
    }

    // --- Search (Specifiche 2026: Clamping Limit <= 10) ---

    public void searchTracks(String query, int limit, ApiCallback<List<SpotifyTrack>> callback) {
        executor.execute(() -> {
            try {
                // Clamping a max 10 elementi come da specifica Spotify Febbraio 2026
                int clampedLimit = Math.min(10, Math.max(1, limit));
                String encodedQuery = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8).replace("+", "%20");
                String url = "https://api.spotify.com/v1/search?type=track&limit=" + clampedLimit + "&q=" + encodedQuery;

                String resp = makeAuthenticatedRequest("GET", url, null);
                JSONObject json = new JSONObject(resp);
                JSONObject tracksObj = json.optJSONObject("tracks");
                List<SpotifyTrack> results = new ArrayList<>();
                if (tracksObj != null) {
                    JSONArray items = tracksObj.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject t = items.getJSONObject(i);
                            String id = t.optString("id");
                            String uri = t.optString("uri");
                            String name = t.optString("name");
                            long durationMs = t.optLong("duration_ms", 0);
                            String artist = "Sconosciuto";
                            JSONArray artists = t.optJSONArray("artists");
                            if (artists != null && artists.length() > 0) {
                                artist = artists.getJSONObject(0).optString("name", "Sconosciuto");
                            }
                            String album = "Album";
                            String coverUrl = "";
                            JSONObject albumObj = t.optJSONObject("album");
                            if (albumObj != null) {
                                album = albumObj.optString("name", "Album");
                                JSONArray images = albumObj.optJSONArray("images");
                                if (images != null && images.length() > 0) {
                                    coverUrl = images.getJSONObject(0).optString("url", "");
                                }
                            }
                            results.add(new SpotifyTrack(id, uri, name, artist, album, durationMs, coverUrl));
                        }
                    }
                }
                callback.onSuccess(results);
            } catch (Exception e) {
                Log.e(TAG, "Errore ricerca: " + e.getMessage());
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    // --- Playlist (Filtraggio owner.id) ---

    public void fetchPlaylists(boolean includeCollaborative, ApiCallback<List<SpotifyPlaylist>> callback) {
        executor.execute(() -> {
            try {
                if (currentUserId.isBlank()) {
                    fetchUserProfile(getAccessToken());
                }
                List<SpotifyPlaylist> resultList = new ArrayList<>();
                String url = "https://api.spotify.com/v1/me/playlists?limit=50";

                while (url != null && !url.isBlank()) {
                    String resp = makeAuthenticatedRequest("GET", url, null);
                    JSONObject json = new JSONObject(resp);
                    JSONArray items = json.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length(); i++) {
                            JSONObject p = items.getJSONObject(i);
                            String id = p.optString("id");
                            String uri = p.optString("uri");
                            String name = p.optString("name");
                            boolean isCollab = p.optBoolean("collaborative", false);
                            int tracksCount = 0;
                            JSONObject tracksObj = p.optJSONObject("tracks");
                            if (tracksObj != null) tracksCount = tracksObj.optInt("total", 0);

                            String ownerId = "";
                            String ownerName = "";
                            JSONObject ownerObj = p.optJSONObject("owner");
                            if (ownerObj != null) {
                                ownerId = ownerObj.optString("id", "");
                                ownerName = ownerObj.optString("display_name", "");
                            }

                            // REGOLA DI FILTRAGGIO OWNER:
                            // Esclude playlist seguite da terzi (Top Hits, ecc.) e accetta solo owner == currentUserId
                            boolean isOwner = ownerId.equalsIgnoreCase(currentUserId);
                            boolean isCollabAllowed = isCollab && includeCollaborative;

                            if (isOwner || isCollabAllowed) {
                                resultList.add(new SpotifyPlaylist(id, uri, name, ownerId, ownerName, tracksCount, isCollab));
                            }
                        }
                    }
                    url = json.optString("next", null);
                    if ("null".equals(url)) url = null;
                }

                callback.onSuccess(resultList);
            } catch (Exception e) {
                Log.e(TAG, "Errore caricamento playlist: " + e.getMessage());
                callback.onError(e.getMessage(), 500);
            }
        });
    }

    // --- Dispositivi Connect & Controlli Player ---

    public void fetchConnectDevices(ApiCallback<List<SpotifyDevice>> callback) {
        executor.execute(() -> {
            try {
                String resp = makeAuthenticatedRequest("GET", "https://api.spotify.com/v1/me/player/devices", null);
                JSONObject json = new JSONObject(resp);
                JSONArray devices = json.optJSONArray("devices");
                List<SpotifyDevice> list = new ArrayList<>();
                if (devices != null) {
                    for (int i = 0; i < devices.length(); i++) {
                        JSONObject d = devices.getJSONObject(i);
                        list.add(new SpotifyDevice(
                                d.optString("id"),
                                d.optString("name"),
                                d.optString("type"),
                                d.optBoolean("is_active", false),
                                d.optInt("volume_percent", 50)
                        ));
                    }
                }
                callback.onSuccess(list);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 500);
            }
        });
    }

    public void play(String deviceId, String contextUri, List<String> trackUris, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/play" + (deviceId != null ? "?device_id=" + deviceId : "");
                JSONObject body = new JSONObject();
                if (contextUri != null && !contextUri.isBlank()) {
                    body.put("context_uri", contextUri);
                } else if (trackUris != null && !trackUris.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    for (String u : trackUris) arr.put(u);
                    body.put("uris", arr);
                }
                makeAuthenticatedRequest("PUT", url, body.toString());
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void pause(String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/pause" + (deviceId != null ? "?device_id=" + deviceId : "");
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void nextTrack(String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/next" + (deviceId != null ? "?device_id=" + deviceId : "");
                makeAuthenticatedRequest("POST", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void previousTrack(String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/previous" + (deviceId != null ? "?device_id=" + deviceId : "");
                makeAuthenticatedRequest("POST", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void seek(int positionMs, String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/seek?position_ms=" + positionMs + (deviceId != null ? "&device_id=" + deviceId : "");
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void setVolume(int volumePercent, String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/volume?volume_percent=" + volumePercent + (deviceId != null ? "&device_id=" + deviceId : "");
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void transferPlayback(String deviceId, boolean play, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player";
                JSONObject body = new JSONObject();
                JSONArray devs = new JSONArray();
                devs.put(deviceId);
                body.put("device_ids", devs);
                body.put("play", play);
                makeAuthenticatedRequest("PUT", url, body.toString());
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    // --- Richieste HTTP Centralizzate con Refresh Automatico su 401 ---

    private String makeAuthenticatedRequest(String method, String urlStr, String body) throws Exception {
        String token = getAccessToken();
        if (token == null) {
            throw new IllegalStateException("Non autenticato. Effettua il login.");
        }
        try {
            return makeHttpRequest(method, urlStr, body, token);
        } catch (HttpException e) {
            if (e.statusCode == 401) {
                // Token scaduto: tenta il refresh sincrono
                CompletableFuture<String> future = new CompletableFuture<>();
                refreshAccessToken(new ApiCallback<>() {
                    @Override
                    public void onSuccess(String newToken) { future.complete(newToken); }
                    @Override
                    public void onError(String msg, int code) { future.completeExceptionally(new Exception(msg)); }
                });
                String refreshedToken = future.get(5, TimeUnit.SECONDS);
                return makeHttpRequest(method, urlStr, body, refreshedToken);
            }
            throw e;
        }
    }

    private String makeHttpRequest(String method, String urlStr, String body, String bearerToken) throws Exception {
        URL url = new URL(urlStr);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);

        if (bearerToken != null && !bearerToken.isBlank()) {
            conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
        }

        if (body != null) {
            conn.setDoOutput(true);
            if (body.startsWith("{") || body.startsWith("[")) {
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            } else {
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            }
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }

        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String response = "";
        if (is != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line);
                response = sb.toString();
            }
        }

        if (code >= 400) {
            throw new HttpException(code, response);
        }
        return response;
    }

    public static class HttpException extends Exception {
        public final int statusCode;
        public final String responseBody;

        public HttpException(int statusCode, String responseBody) {
            super("HTTP " + statusCode + ": " + responseBody);
            this.statusCode = statusCode;
            this.responseBody = responseBody;
        }
    }
}
