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
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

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
    /** Fine del blocco 429 ricevuto da Spotify (ms), 0 se nessun blocco. */
    private volatile long rateLimitedUntil = 0;
    private final ExecutorService executor = Executors.newFixedThreadPool(4);

    public record PkcePair(String verifier, String challenge) {}
    public record SpotifyTrack(String id, String uri, String name, String artist, String album, long durationMs, String coverUrl, String previewUrl) {}
    public record SpotifyPlaylist(String id, String uri, String name, String ownerId, String ownerName, int trackCount, boolean isCollaborative, String imageUrl) {}
    public record SpotifyDevice(String id, String name, String type, boolean isActive, int volumePercent) {}
    /** Stato del player Spotify Connect (GET /v1/me/player). */
    public record PlaybackSnapshot(boolean isPlaying, long progressMs, long durationMs, String uri, String name,
                                   String artist, String album, String coverUrl, String deviceId, String deviceName,
                                   boolean shuffle, String repeatState) {}

    /** Sceglie l'immagine con larghezza più vicina a ~640px (le API Spotify restituiscono 640/300/64). */
    static String pickImage(JSONArray images, int preferredWidth) {
        if (images == null || images.length() == 0) return "";
        String best = "";
        int bestDelta = Integer.MAX_VALUE;
        for (int i = 0; i < images.length(); i++) {
            JSONObject img = images.optJSONObject(i);
            if (img == null) continue;
            String url = img.optString("url", "");
            if (url.isBlank()) continue;
            int w = img.optInt("width", 0);
            int delta = (w <= 0) ? Integer.MAX_VALUE - 1 : Math.abs(w - preferredWidth);
            if (delta < bestDelta) {
                bestDelta = delta;
                best = url;
            }
        }
        return best;
    }

    /** Converte un oggetto "track" della Web API nel record interno (artisti, album e copertina inclusi). */
    static SpotifyTrack parseTrack(JSONObject t) {
        String id = t.optString("id", "");
        String uri = t.optString("uri", "");
        JSONObject linked = t.optJSONObject("linked_from");
        if (uri.isBlank() && linked != null) uri = linked.optString("uri", "");
        String name = t.optString("name", "Traccia senza titolo");
        long durationMs = t.optLong("duration_ms", 0);
        String previewUrl = t.isNull("preview_url") ? "" : t.optString("preview_url", "");

        String artist = "Artista sconosciuto";
        JSONArray artArr = t.optJSONArray("artists");
        if (artArr != null && artArr.length() > 0) {
            List<String> names = new ArrayList<>();
            for (int a = 0; a < artArr.length(); a++) {
                JSONObject ao = artArr.optJSONObject(a);
                if (ao == null) continue;
                String n = ao.optString("name", "");
                if (!n.isBlank()) names.add(n);
            }
            if (!names.isEmpty()) artist = String.join(", ", names);
        }

        String album = "";
        String coverUrl = "";
        JSONObject albumObj = t.optJSONObject("album");
        if (albumObj != null) {
            album = albumObj.optString("name", "");
            coverUrl = pickImage(albumObj.optJSONArray("images"), 640);
        }
        return new SpotifyTrack(id, uri, name, artist, album, durationMs, coverUrl, previewUrl);
    }

    public interface ApiCallback<T> {
        void onSuccess(T result);
        void onError(String message, int statusCode);
    }

    public interface AuthListener {
        void onAuthSuccess(String accessToken);
        void onAuthError(String message);
    }

    private ServerSocket authServerSocket = null;
    private Thread authServerThread = null;
    private final AtomicBoolean isExchanging = new AtomicBoolean(false);

    public static String extractCodeFromInput(String input) {
        if (input == null || input.isBlank()) return null;
        input = input.trim();
        if (input.contains("code=")) {
            int idx = input.indexOf("code=");
            String sub = input.substring(idx + 5);
            int amp = sub.indexOf('&');
            if (amp != -1) {
                sub = sub.substring(0, amp);
            }
            try {
                return URLDecoder.decode(sub, StandardCharsets.UTF_8.name());
            } catch (Exception e) {
                return sub;
            }
        }
        return input;
    }

    public synchronized void startLocalAuthServer(AuthListener listener) {
        stopLocalAuthServer();
        isExchanging.set(false);
        authServerThread = new Thread(() -> {
            try {
                authServerSocket = new ServerSocket(5588, 5, InetAddress.getByName("127.0.0.1"));
                authServerSocket.setReuseAddress(true);
                authServerSocket.setSoTimeout(300000); // 5 minuti
                Log.i(TAG, "[OAUTH SERVER] Server locale avviato su http://127.0.0.1:5588/login");

                while (!Thread.currentThread().isInterrupted() && authServerSocket != null && !authServerSocket.isClosed()) {
                    Socket clientSocket;
                    try {
                        clientSocket = authServerSocket.accept();
                    } catch (Exception se) {
                        break;
                    }
                    handleClientAuthRequest(clientSocket, listener);
                }
            } catch (Exception e) {
                Log.e(TAG, "[OAUTH SERVER] Errore server locale 127.0.0.1:5588: " + e.getMessage(), e);
            }
        }, "SpotLite-OAuthServer");
        authServerThread.setDaemon(true);
        authServerThread.start();
    }

    public synchronized void stopLocalAuthServer() {
        if (authServerSocket != null) {
            try {
                authServerSocket.close();
            } catch (Exception ignored) {}
            authServerSocket = null;
        }
        if (authServerThread != null) {
            authServerThread.interrupt();
            authServerThread = null;
        }
    }

    private void handleClientAuthRequest(Socket clientSocket, AuthListener listener) {
        executor.execute(() -> {
            try (clientSocket;
                 BufferedReader reader = new BufferedReader(new InputStreamReader(clientSocket.getInputStream(), StandardCharsets.UTF_8));
                 OutputStream out = clientSocket.getOutputStream()) {

                String requestLine = reader.readLine();
                if (requestLine == null || requestLine.isBlank()) return;
                Log.i(TAG, "[OAUTH SERVER] Richiesta HTTP ricevuta: " + requestLine);

                String[] parts = requestLine.split(" ");
                if (parts.length < 2) return;

                String pathWithQuery = parts[1];
                String rawCode = extractCodeFromInput(pathWithQuery);

                String responseHtml;
                if (rawCode != null && !rawCode.isBlank()) {
                    responseHtml = "<!DOCTYPE html><html><head><meta charset='utf-8'>"
                            + "<meta name='viewport' content='width=device-width, initial-scale=1'>"
                            + "<title>SpotLite - Autenticato</title>"
                            + "<style>"
                            + "body{background-color:#121212;color:#ffffff;font-family:-apple-system,BlinkMacSystemFont,Roboto,sans-serif;display:flex;align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;}"
                            + ".card{background:#181818;padding:32px 24px;border-radius:16px;max-width:380px;box-shadow:0 8px 24px rgba(0,0,0,0.5);margin:16px;}"
                            + "h1{color:#1DB954;margin-top:0;font-size:26px;}"
                            + ".badge{background:#1DB954;color:#000;font-weight:bold;padding:10px 20px;border-radius:24px;display:inline-block;margin:16px 0;font-size:16px;}"
                            + "p{color:#b3b3b3;line-height:1.5;font-size:14px;}"
                            + ".btn{display:inline-block;background-color:#1DB954;color:#000000;font-weight:bold;padding:12px 24px;border-radius:24px;text-decoration:none;margin-top:16px;font-size:15px;}"
                            + "</style>"
                            + "<script>"
                            + "setTimeout(function(){ window.location.href = 'spotlite://callback?code=' + encodeURIComponent('" + rawCode + "'); }, 500);"
                            + "</script>"
                            + "</head><body><div class='card'>"
                            + "<h1>🟢 SpotLite</h1>"
                            + "<div class='badge'>Accesso autorizzato!</div>"
                            + "<p>Autenticazione Spotify completata con successo.<br>Ritorno a SpotLite in corso...</p>"
                            + "<a class='btn' href='spotlite://callback?code=" + rawCode + "'>Apri SpotLite</a>"
                            + "</div></body></html>";
                } else {
                    responseHtml = "<!DOCTYPE html><html><head><meta charset='utf-8'></head><body style='background:#121212;color:#fff;font-family:sans-serif;padding:30px;text-align:center;'><h2>Nessun parametro code trovato</h2></body></html>";
                }

                byte[] bodyBytes = responseHtml.getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\n"
                        + "Content-Type: text/html; charset=utf-8\r\n"
                        + "Content-Length: " + bodyBytes.length + "\r\n"
                        + "Connection: close\r\n\r\n";

                out.write(headers.getBytes(StandardCharsets.UTF_8));
                out.write(bodyBytes);
                out.flush();

                if (rawCode != null && !rawCode.isBlank()) {
                    if (isExchanging.compareAndSet(false, true)) {
                        Log.i(TAG, "[OAUTH SERVER] Scambio codice intercettato: " + rawCode);
                        exchangeCodeForToken(rawCode, new ApiCallback<>() {
                            @Override
                            public void onSuccess(String token) {
                                if (listener != null) {
                                    listener.onAuthSuccess(token);
                                }
                                stopLocalAuthServer();
                            }

                            @Override
                            public void onError(String message, int statusCode) {
                                isExchanging.set(false);
                                if (listener != null) {
                                    listener.onAuthError(message);
                                }
                            }
                        });
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "[OAUTH SERVER] Errore elaborazione richiesta: " + e.getMessage(), e);
            }
        });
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
        String scopes = "streaming user-read-playback-state user-modify-playback-state user-read-currently-playing " +
                "app-remote-control playlist-read-private playlist-read-collaborative playlist-modify-public playlist-modify-private " +
                "user-library-read user-library-modify user-read-email user-read-private user-top-read user-read-recently-played user-read-playback-position";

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
        String next = clientId != null ? clientId.trim() : "";
        boolean changed = !next.equalsIgnoreCase(prefs.getString("custom_client_id", ""));
        prefs.edit().putString("custom_client_id", next).apply();
        // Il blocco 429 riguarda il Client ID che lo ha ricevuto
        if (changed) rateLimitedUntil = 0;
    }

    /** Secondi che mancano alla fine del blocco 429 di Spotify, 0 se non c'e' blocco. */
    public long getRateLimitRemainingSeconds() {
        long left = rateLimitedUntil - System.currentTimeMillis();
        return left > 0 ? (left + 999) / 1000 : 0;
    }

    /** Attesa in ore e minuti, per i messaggi all'utente. */
    public static String formatWait(long seconds) {
        if (seconds >= 3600) return (seconds / 3600) + " h " + ((seconds % 3600) / 60) + " min";
        if (seconds >= 60) return ((seconds + 59) / 60) + " min";
        return seconds + " s";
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
        // Rimuove solo i dati di sessione: Client ID personalizzato e volume restano salvati
        prefs.edit()
                .remove("access_token")
                .remove("refresh_token")
                .remove("token_expires_at")
                .remove("pkce_verifier")
                .remove("user_id")
                .remove("user_display_name")
                .apply();
        this.currentUserId = "";
        this.userDisplayName = "";
    }

    public int getSavedVolume() {
        return prefs.getInt("last_volume", 75);
    }

    public void saveVolume(int volume) {
        prefs.edit().putInt("last_volume", Math.max(0, Math.min(100, volume))).apply();
    }

    // --- Qualita' audio (riproduzione locale) ---

    public static final String QUALITY_AUTO = "auto";
    public static final String QUALITY_LOW = "low";
    public static final String QUALITY_NORMAL = "normal";
    public static final String QUALITY_HIGH = "high";

    /** Qualita' scelta dall'utente: auto, low, normal, high (default auto). */
    public String getAudioQuality() {
        String q = prefs.getString("audio_quality", QUALITY_AUTO);
        return switch (q) {
            case QUALITY_LOW, QUALITY_NORMAL, QUALITY_HIGH -> q;
            default -> QUALITY_AUTO;
        };
    }

    public void saveAudioQuality(String quality) {
        prefs.edit().putString("audio_quality", quality).apply();
    }

    public String getClientId() {
        return getEffectiveClientId();
    }

    public void saveClientId(String clientId) {
        setCustomClientId(clientId);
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
            try {
                callback.onSuccess(refreshTokenSync(true));
            } catch (Exception e) {
                Log.e(TAG, "Refresh token fallito: " + e.getMessage());
                callback.onError("Impossibile rinnovare la sessione: " + e.getMessage(), 401);
            }
        });
    }

    /**
     * Rinnovo sincrono del token. Viene eseguito direttamente sul thread chiamante
     * (prima veniva accodato sullo stesso executor e atteso con future.get(), con rischio
     * di blocco quando tutti i 4 thread del pool erano occupati).
     */
    private synchronized String refreshTokenSync(boolean force) throws Exception {
        String refreshToken = getRefreshToken();
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new IllegalStateException("Nessun refresh token disponibile");
        }
        // Un altro thread potrebbe averlo appena rinnovato
        long expiresAt = prefs.getLong("token_expires_at", 0);
        if (!force && expiresAt - System.currentTimeMillis() > 120_000 && getAccessToken() != null) {
            return getAccessToken();
        }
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
                .commit();
        return accessToken;
    }

    /**
     * Restituisce un access token valido, rinnovandolo se scade entro 60 secondi.
     * Bloccante: da chiamare solo fuori dal main thread (es. bridge JavaScript del Web Player).
     */
    public String getValidAccessTokenBlocking() {
        String token = getAccessToken();
        if (token == null) return null;
        long expiresAt = prefs.getLong("token_expires_at", 0);
        if (expiresAt > 0 && expiresAt - System.currentTimeMillis() < 60_000) {
            try {
                return refreshTokenSync(false);
            } catch (Exception e) {
                Log.w(TAG, "Rinnovo token per il Web Player fallito: " + e.getMessage());
            }
        }
        return token;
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
                            JSONObject t = items.optJSONObject(i);
                            if (t != null) results.add(parseTrack(t));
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
                            // Supporto schema Spotify Febbraio 2026: items.total
                            JSONObject itemsObj = p.optJSONObject("items");
                            if (itemsObj != null) tracksCount = itemsObj.optInt("total", 0);
                            // Supporto schema legacy: tracks.total
                            if (tracksCount == 0) {
                                JSONObject tracksObj = p.optJSONObject("tracks");
                                if (tracksObj != null) {
                                    tracksCount = tracksObj.optInt("total", 0);
                                    if (tracksCount == 0) {
                                        JSONArray arr = tracksObj.optJSONArray("items");
                                        if (arr != null) tracksCount = arr.length();
                                    }
                                }
                            }
                            if (tracksCount == 0) tracksCount = p.optInt("total_tracks", 0);
                            if (tracksCount == 0) tracksCount = p.optInt("track_count", 0);
                            if (tracksCount == 0) tracksCount = p.optInt("total", 0);

                            String imageUrl = pickImage(p.optJSONArray("images"), 300);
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
                                resultList.add(new SpotifyPlaylist(id, uri, name, ownerId, ownerName, tracksCount, isCollab, imageUrl));
                            }
                        }
                    }
                    url = json.optString("next", null);
                    if ("null".equals(url)) url = null;
                }

                // Inserimento della raccolta speciale "Brani preferiti" (GET /v1/me/tracks?limit=1) in cima alla lista
                int likedCount = 0;
                try {
                    String likedResp = makeAuthenticatedRequest("GET", "https://api.spotify.com/v1/me/tracks?limit=1", null);
                    JSONObject likedJson = new JSONObject(likedResp);
                    likedCount = likedJson.optInt("total", 0);
                } catch (Exception ex) {
                    Log.d(TAG, "Impossibile recuperare conteggio brani preferiti: " + ex.getMessage());
                }
                resultList.add(0, new SpotifyPlaylist(
                        "__LIKED_TRACKS__",
                        "spotify:collection:tracks",
                        "Brani preferiti",
                        currentUserId,
                        "La tua libreria",
                        likedCount,
                        false,
                        ""
                ));

                callback.onSuccess(resultList);
            } catch (Exception e) {
                Log.e(TAG, "Errore caricamento playlist: " + e.getMessage());
                callback.onError(e.getMessage(), 500);
            }
        });
    }

    // --- Brani Playlist & Brani Preferiti (GET /items, /tracks, /me/tracks con Paginazione fino a 500 brani) ---

    public void fetchPlaylistTracks(String playlistId, ApiCallback<List<SpotifyTrack>> callback) {
        executor.execute(() -> {
            try {
                if (playlistId != null && (playlistId.equals("__LIKED_TRACKS__") || playlistId.contains("collection"))) {
                    fetchLikedTracksInternal(callback);
                    return;
                }

                String url = "https://api.spotify.com/v1/playlists/" + playlistId + "/items?limit=50";
                List<SpotifyTrack> results = new ArrayList<>();
                boolean useFallback = false;
                final int MAX_TRACKS = 500;

                while (url != null && !url.isBlank() && results.size() < MAX_TRACKS) {
                    String resp;
                    try {
                        resp = makeAuthenticatedRequest("GET", url, null);
                    } catch (HttpException e) {
                        if ((e.statusCode == 400 || e.statusCode == 403 || e.statusCode == 404) && !useFallback) {
                            useFallback = true;
                            url = "https://api.spotify.com/v1/playlists/" + playlistId + "/tracks?limit=50";
                            continue;
                        } else {
                            throw e;
                        }
                    }

                    JSONObject json = new JSONObject(resp);
                    JSONArray items = json.optJSONArray("items");
                    if (items != null) {
                        for (int i = 0; i < items.length() && results.size() < MAX_TRACKS; i++) {
                            JSONObject itemWrapper = items.getJSONObject(i);
                            JSONObject t = itemWrapper.optJSONObject("item");
                            if (t == null) t = itemWrapper.optJSONObject("track");
                            if (t == null || t.optString("uri", "").startsWith("spotify:episode")) continue;

                            results.add(parseTrack(t));
                        }
                    }

                    url = json.optString("next", null);
                    if ("null".equals(url)) url = null;
                }
                callback.onSuccess(results);
            } catch (Exception e) {
                Log.e(TAG, "Errore recupero brani playlist: " + e.getMessage());
                callback.onError(e.getMessage(), 500);
            }
        });
    }

    private void fetchLikedTracksInternal(ApiCallback<List<SpotifyTrack>> callback) {
        try {
            String url = "https://api.spotify.com/v1/me/tracks?limit=50";
            List<SpotifyTrack> results = new ArrayList<>();
            final int MAX_TRACKS = 500;

            while (url != null && !url.isBlank() && results.size() < MAX_TRACKS) {
                String resp = makeAuthenticatedRequest("GET", url, null);
                JSONObject json = new JSONObject(resp);
                JSONArray items = json.optJSONArray("items");
                if (items != null) {
                    for (int i = 0; i < items.length() && results.size() < MAX_TRACKS; i++) {
                        JSONObject itemWrapper = items.getJSONObject(i);
                        JSONObject t = itemWrapper.optJSONObject("track");
                        if (t == null) t = itemWrapper.optJSONObject("item");
                        if (t == null || t.optString("uri", "").startsWith("spotify:episode")) continue;

                        results.add(parseTrack(t));
                    }
                }

                url = json.optString("next", null);
                if ("null".equals(url)) url = null;
            }
            callback.onSuccess(results);
        } catch (Exception e) {
            Log.e(TAG, "Errore recupero brani preferiti: " + e.getMessage());
            callback.onError(e.getMessage(), 500);
        }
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

    private String buildDeviceQueryParam(String deviceId, boolean leadingQuestionMark) {
        if (deviceId == null || deviceId.isBlank()) {
            return "";
        }
        return (leadingQuestionMark ? "?device_id=" : "&device_id=") + deviceId.trim();
    }

    public void play(String deviceId, String contextUri, List<String> trackUris, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                executePlayInternal(deviceId, contextUri, trackUris);
                callback.onSuccess(true);
            } catch (HttpException e) {
                if (e.statusCode == 404 || (e.responseBody != null && e.responseBody.contains("NO_ACTIVE_DEVICE"))) {
                    tryAutoTransferAndPlay(contextUri, trackUris, callback);
                } else if (e.statusCode == 403) {
                    callback.onError("La riproduzione Spotify Connect richiede un account Spotify Premium.", 403);
                } else {
                    callback.onError(extractErrorMessage(e.responseBody, e.getMessage()), e.statusCode);
                }
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    private void executePlayInternal(String deviceId, String contextUri, List<String> trackUris) throws Exception {
        String url = "https://api.spotify.com/v1/me/player/play" + buildDeviceQueryParam(deviceId, true);
        JSONObject body = new JSONObject();
        if (contextUri != null && !contextUri.isBlank()) {
            body.put("context_uri", contextUri);
        } else if (trackUris != null && !trackUris.isEmpty()) {
            JSONArray arr = new JSONArray();
            for (String u : trackUris) arr.put(u);
            body.put("uris", arr);
        }
        makeAuthenticatedRequest("PUT", url, body.toString());
    }

    private void tryAutoTransferAndPlay(String contextUri, List<String> trackUris, ApiCallback<Boolean> callback) {
        try {
            List<SpotifyDevice> devs = fetchConnectDevicesSync();
            if (devs == null || devs.isEmpty()) {
                callback.onError("NO_DEVICES_AVAILABLE", 404);
                return;
            }
            SpotifyDevice target = null;
            for (SpotifyDevice d : devs) {
                if (d.isActive()) {
                    target = d;
                    break;
                }
            }
            if (target == null) {
                target = devs.get(0);
            }

            transferPlaybackSync(target.id(), true);
            try { Thread.sleep(300); } catch (InterruptedException ignored) {}

            if ((contextUri != null && !contextUri.isBlank()) || (trackUris != null && !trackUris.isEmpty())) {
                executePlayInternal(target.id(), contextUri, trackUris);
            }
            callback.onSuccess(true);
        } catch (Exception ex) {
            callback.onError("NO_DEVICES_AVAILABLE", 404);
        }
    }

    public List<SpotifyDevice> fetchConnectDevicesSync() throws Exception {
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
        return list;
    }

    public void transferPlaybackSync(String deviceId, boolean play) throws Exception {
        String url = "https://api.spotify.com/v1/me/player";
        JSONObject body = new JSONObject();
        JSONArray devs = new JSONArray();
        devs.put(deviceId);
        body.put("device_ids", devs);
        body.put("play", play);
        makeAuthenticatedRequest("PUT", url, body.toString());
    }

    public void pause(String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/pause" + buildDeviceQueryParam(deviceId, true);
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    /** Coda di Spotify Connect: brano corrente + brani successivi (GET /v1/me/player/queue). */
    public record QueueSnapshot(SpotifyTrack current, List<SpotifyTrack> upcoming) {}

    public void getQueue(ApiCallback<QueueSnapshot> callback) {
        executor.execute(() -> {
            try {
                String resp = makeAuthenticatedRequest("GET", "https://api.spotify.com/v1/me/player/queue", null);
                SpotifyTrack current = null;
                List<SpotifyTrack> upcoming = new ArrayList<>();
                if (resp != null && !resp.isBlank()) {
                    JSONObject json = new JSONObject(resp);
                    JSONObject cur = json.optJSONObject("currently_playing");
                    if (cur != null) current = parseQueueItem(cur);
                    JSONArray queue = json.optJSONArray("queue");
                    if (queue != null) {
                        for (int i = 0; i < queue.length(); i++) {
                            JSONObject t = queue.optJSONObject(i);
                            if (t != null) upcoming.add(parseQueueItem(t));
                        }
                    }
                }
                callback.onSuccess(new QueueSnapshot(current, upcoming));
            } catch (Exception e) {
                Log.d(TAG, "Errore lettura coda: " + e.getMessage());
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    /** Come parseTrack, ma gestisce anche gli episodi dei podcast presenti nella coda. */
    private static SpotifyTrack parseQueueItem(JSONObject t) {
        JSONObject show = t.optJSONObject("show");
        if (show == null) return parseTrack(t);
        String cover = pickImage(t.optJSONArray("images"), 640);
        if (cover.isBlank()) cover = pickImage(show.optJSONArray("images"), 640);
        return new SpotifyTrack(t.optString("id", ""), t.optString("uri", ""), t.optString("name", "Episodio"),
                show.optString("name", "Podcast"), "Podcast", t.optLong("duration_ms", 0), cover, "");
    }

    /**
     * Salta in avanti di {@code count} brani nella coda del dispositivo Connect: la Web API non consente di
     * passare direttamente a un elemento della coda, quindi si inviano comandi "next" consecutivi.
     */
    public void skipForward(String deviceId, int count, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            int n = Math.max(1, Math.min(count, 30));
            String url = "https://api.spotify.com/v1/me/player/next" + buildDeviceQueryParam(deviceId, true);
            for (int i = 0; i < n; i++) {
                try {
                    makeAuthenticatedRequest("POST", url, "");
                    Thread.sleep(180);
                } catch (Exception e) {
                    if (i == 0) {
                        callback.onError(e.getMessage(), 400);
                        return;
                    }
                    break;
                }
            }
            callback.onSuccess(true);
        });
    }

    public void nextTrack(String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/next" + buildDeviceQueryParam(deviceId, true);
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
                String url = "https://api.spotify.com/v1/me/player/previous" + buildDeviceQueryParam(deviceId, true);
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
                String url = "https://api.spotify.com/v1/me/player/seek?position_ms=" + positionMs + buildDeviceQueryParam(deviceId, false);
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    public void setShuffle(boolean state, String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/shuffle?state=" + state + buildDeviceQueryParam(deviceId, false);
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    /** state: "track", "context" oppure "off". */
    public void setRepeat(String state, String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/repeat?state=" + state + buildDeviceQueryParam(deviceId, false);
                makeAuthenticatedRequest("PUT", url, "");
                callback.onSuccess(true);
            } catch (Exception e) {
                callback.onError(e.getMessage(), 400);
            }
        });
    }

    /** Legge lo stato corrente del player (null se nessuna riproduzione attiva, HTTP 204). */
    public void fetchPlaybackState(ApiCallback<PlaybackSnapshot> callback) {
        executor.execute(() -> {
            try {
                String resp = makeAuthenticatedRequest("GET", "https://api.spotify.com/v1/me/player?additional_types=track", null);
                if (resp == null || resp.isBlank()) {
                    callback.onSuccess(null);
                    return;
                }
                JSONObject json = new JSONObject(resp);
                JSONObject item = json.optJSONObject("item");
                SpotifyTrack track = item != null ? parseTrack(item) : null;
                JSONObject dev = json.optJSONObject("device");
                callback.onSuccess(new PlaybackSnapshot(
                        json.optBoolean("is_playing", false),
                        json.optLong("progress_ms", 0),
                        track != null ? track.durationMs() : 0,
                        track != null ? track.uri() : "",
                        track != null ? track.name() : "",
                        track != null ? track.artist() : "",
                        track != null ? track.album() : "",
                        track != null ? track.coverUrl() : "",
                        dev != null ? dev.optString("id", "") : "",
                        dev != null ? dev.optString("name", "") : "",
                        json.optBoolean("shuffle_state", false),
                        json.optString("repeat_state", "off")
                ));
            } catch (Exception e) {
                callback.onError(e.getMessage(), 500);
            }
        });
    }

    public void setVolume(int volumePercent, String deviceId, ApiCallback<Boolean> callback) {
        executor.execute(() -> {
            try {
                String url = "https://api.spotify.com/v1/me/player/volume?volume_percent=" + volumePercent + buildDeviceQueryParam(deviceId, false);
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
        String token = getValidAccessTokenBlocking();
        if (token == null) {
            throw new IllegalStateException("Non autenticato. Effettua il login.");
        }
        try {
            return makeHttpRequest(method, urlStr, body, token);
        } catch (HttpException e) {
            if (e.statusCode == 401) {
                // Token scaduto o revocato: refresh sincrono sullo stesso thread e nuovo tentativo
                String refreshedToken = refreshTokenSync(true);
                return makeHttpRequest(method, urlStr, body, refreshedToken);
            }
            throw e;
        }
    }

    private String makeHttpRequest(String method, String urlStr, String body, String bearerToken) throws Exception {
        // Durante un blocco 429 le richieste non partono: ognuna allungherebbe il blocco
        boolean webApi = urlStr.startsWith("https://api.spotify.com/");
        if (webApi && getRateLimitRemainingSeconds() > 0) {
            throw new HttpException(429, "RATE_LIMITED");
        }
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
        if (code == 429 && webApi) {
            long retrySecs = 30;
            try { retrySecs = Long.parseLong(conn.getHeaderField("Retry-After").trim()); } catch (Exception ignored) {}
            rateLimitedUntil = System.currentTimeMillis() + Math.max(1, retrySecs) * 1000;
            Log.w(TAG, "[RATE LIMIT 429] Spotify blocca le richieste per " + retrySecs + " s");
        }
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

    public static String extractErrorMessage(String body, String fallback) {
        if (body == null || body.isBlank()) return fallback;
        try {
            JSONObject json = new JSONObject(body);
            if (json.has("error")) {
                Object errObj = json.get("error");
                if (errObj instanceof JSONObject errJson) {
                    return errJson.optString("message", fallback);
                } else if (errObj instanceof String str) {
                    return str;
                }
            }
        } catch (Exception ignored) {}
        return fallback;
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
