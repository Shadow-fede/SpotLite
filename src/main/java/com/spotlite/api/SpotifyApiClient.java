package com.spotlite.api;

import com.spotlite.models.OAuthTokens;
import com.spotlite.models.SearchResultItem;
import com.spotlite.models.SpotifyDevice;
import com.spotlite.models.UserPlaylist;
import com.spotlite.util.JsonHelper;
import com.spotlite.util.PkceHelper;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

public class SpotifyApiClient {

    private static final Logger logger = LogManager.getLogger(SpotifyApiClient.class);

    public record UserProfile(String id, String displayName, String email, String product) {}

    public record SearchResultPage(List<SearchResultItem> items, int total, int offset, int limit) {}

    // Struttura di diagnostica per i log delle richieste consultabili da UI
    public record ApiLogEntry(Instant timestamp, String method, String url, int statusCode, String details) {}

    private final HttpClient httpClient;
    private volatile Instant rateLimitedUntil = null;
    private volatile long lastPlayerCommandAt = 0;
    private final List<ApiLogEntry> diagnosticLogs = new CopyOnWriteArrayList<>();
    private static final int MAX_LOGS = 100;

    // Cache LRU per le ricerche con TTL di 5 minuti
    private record CachedSearch(SearchResultPage page, Instant expiresAt) {}
    private final Map<String, CachedSearch> searchCache = new ConcurrentHashMap<>();
    private static final Duration SEARCH_CACHE_TTL = Duration.ofMinutes(5);

    // Callback per il refresh automatico su 401
    private Supplier<String> tokenRefreshCallback = null;

    public SpotifyApiClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /** Sceglie l'immagine più piccola con larghezza >= preferredWidth (altrimenti la più grande). */
    public static String pickImage(JsonHelper.JsonArray images, int preferredWidth) {
        if (images == null) return "";
        String best = "", largest = "";
        int bestW = Integer.MAX_VALUE, largestW = -1;
        for (Object o : images) {
            if (!(o instanceof JsonHelper.JsonObject im)) continue;
            String url = im.getString("url", "");
            if (url == null || url.isBlank()) continue;
            int w = im.getInt("width", 0);
            if (w > largestW) { largestW = w; largest = url; }
            if (w >= preferredWidth && w < bestW) { bestW = w; best = url; }
        }
        return !best.isBlank() ? best : largest;
    }

    private static String albumImage(JsonHelper.JsonObject albumObj, int preferredWidth) {
        return albumObj != null ? pickImage(albumObj.getArray("images"), preferredWidth) : "";
    }

    public void setTokenRefreshCallback(Supplier<String> callback) {
        this.tokenRefreshCallback = callback;
    }

    public List<ApiLogEntry> getDiagnosticLogs() {
        return Collections.unmodifiableList(diagnosticLogs);
    }

    public static String maskToken(String token) {
        if (token == null || token.isBlank()) return "[EMPTY]";
        if (token.length() <= 8) return "[REDACTED]";
        return token.substring(0, 4) + "..." + token.substring(token.length() - 4) + " (len=" + token.length() + ")";
    }

    private String formatHeaders(HttpRequest req) {
        StringBuilder sb = new StringBuilder();
        req.headers().map().forEach((k, vals) -> {
            sb.append(k).append("=[");
            if ("Authorization".equalsIgnoreCase(k)) {
                sb.append(vals.stream().map(v -> {
                    if (v.startsWith("Bearer ")) {
                        return "Bearer " + maskToken(v.substring(7));
                    }
                    return maskToken(v);
                }).reduce((a, b) -> a + ", " + b).orElse(""));
            } else if ("Cookie".equalsIgnoreCase(k)) {
                sb.append("[PROTECTED]");
            } else {
                sb.append(String.join(", ", vals));
            }
            sb.append("] ");
        });
        return sb.toString().trim();
    }

    private static String truncateBody(String body, int maxLen) {
        if (body == null || body.isBlank()) return "[empty]";
        if (body.length() <= maxLen) return body;
        return body.substring(0, maxLen) + "... [truncated, total " + body.length() + " chars]";
    }

    private void logApi(String method, String url, int statusCode, String details) {
        ApiLogEntry entry = new ApiLogEntry(Instant.now(), method, url, statusCode, details);
        diagnosticLogs.add(0, entry);
        if (diagnosticLogs.size() > MAX_LOGS) {
            diagnosticLogs.remove(diagnosticLogs.size() - 1);
        }
    }

    public boolean isRateLimited() {
        Instant until = rateLimitedUntil;
        if (until != null) {
            if (Instant.now().isBefore(until)) {
                return true;
            } else {
                rateLimitedUntil = null;
            }
        }
        return false;
    }

    /** Il blocco 429 vale per il Client ID che lo ha ricevuto: va azzerato quando si passa a un altro. */
    public void clearRateLimit() {
        rateLimitedUntil = null;
    }

    /** Istante dell'ultimo comando inviato al player (play, pausa, seek, trasferimento...), 0 se nessuno. */
    public long getLastPlayerCommandAt() {
        return lastPlayerCommandAt;
    }

    /** Messaggio per l'utente con l'attesa in ore e minuti (Spotify può bloccare un Client ID per quasi un giorno). */
    public static String rateLimitMessage(long seconds) {
        String wait;
        if (seconds >= 3600) wait = (seconds / 3600) + " h " + ((seconds % 3600) / 60) + " min";
        else if (seconds >= 60) wait = ((seconds + 59) / 60) + " min";
        else wait = seconds + " s";
        return "Spotify ha bloccato temporaneamente le richieste di questo Client ID (429). Riprova tra " + wait + ".";
    }

    public long getRateLimitRemainingSeconds() {
        Instant until = rateLimitedUntil;
        if (until != null && Instant.now().isBefore(until)) {
            return Duration.between(Instant.now(), until).toSeconds() + 1;
        }
        return 0;
    }

    private void handleRateLimitHeader(HttpResponse<?> resp) {
        if (resp.statusCode() == 429) {
            long retrySecs = resp.headers().firstValue("Retry-After")
                    .map(s -> {
                        try { return Long.parseLong(s); } catch (Exception ignored) { return 30L; }
                    }).orElse(30L);
            this.rateLimitedUntil = Instant.now().plusSeconds(retrySecs);
            logger.warn("[RATE LIMIT 429] Ricevuto Retry-After={}s dall'API Spotify", retrySecs);
        }
    }

    private String extractErrorMessage(String responseBody, String defaultMsg) {
        if (responseBody == null || responseBody.isBlank()) return defaultMsg;
        try {
            JsonHelper.JsonObject json = JsonHelper.parseObject(responseBody);
            if (json != null) {
                // Formato standard Spotify: { "error": { "status": 400, "message": "..." } }
                JsonHelper.JsonObject errObj = json.getObject("error");
                if (errObj != null) {
                    String msg = errObj.getString("message", null);
                    if (msg != null && !msg.isBlank()) return msg;
                }
                // Formato token endpoint: { "error": "invalid_grant", "error_description": "..." }
                String desc = json.getString("error_description", null);
                if (desc != null && !desc.isBlank()) return desc;
                String errStr = json.getString("error", null);
                if (errStr != null && !errStr.isBlank()) return errStr;
            }
        } catch (Exception ignored) {}
        return defaultMsg;
    }

    /**
     * Esegue una richiesta HTTP con Log4j request-tracking, rate limit, retry su 401.
     */
    private HttpResponse<String> executeWithRetry(HttpRequest.Builder reqBuilder, String token) throws IOException, InterruptedException, SpotifyApiException {
        if (isRateLimited()) {
            long remaining = getRateLimitRemainingSeconds();
            logger.warn("[RATE LIMIT ACTIVE] Bloccata richiesta prima dell'invio. Attesa richiesta: {}s", remaining);
            throw new SpotifyApiException(429, rateLimitMessage(remaining), "RATE_LIMITED", remaining);
        }

        HttpRequest req = reqBuilder.header("Authorization", "Bearer " + token).build();
        Instant startTime = Instant.now();
        if (!"GET".equals(req.method()) && req.uri().getPath().startsWith("/v1/me/player")) {
            lastPlayerCommandAt = System.currentTimeMillis();
        }

        logger.info("--> [OUTGOING HTTP] {} {}", req.method(), req.uri());
        if (logger.isDebugEnabled()) {
            logger.debug("    Headers: {}", formatHeaders(req));
        }

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        long durationMs = Duration.between(startTime, Instant.now()).toMillis();
        handleRateLimitHeader(resp);

        // Se 401 Unauthorized, tenta un singolo refresh del token e retry
        if (resp.statusCode() == 401 && tokenRefreshCallback != null) {
            logger.warn("<-- [HTTP 401] Token scaduto per {} {}. Avvio refresh token automatico...", req.method(), req.uri());
            logApi(req.method(), req.uri().toString(), 401, "Token scaduto. Tentativo di refresh...");
            String newToken = tokenRefreshCallback.get();
            if (newToken != null && !newToken.isBlank()) {
                HttpRequest retryReq = reqBuilder.copy().setHeader("Authorization", "Bearer " + newToken).build();
                logger.info("--> [RETRY HTTP] Ripetizione richiesta {} {} con nuovo token", retryReq.method(), retryReq.uri());
                Instant retryStart = Instant.now();
                resp = httpClient.send(retryReq, HttpResponse.BodyHandlers.ofString());
                durationMs = Duration.between(retryStart, Instant.now()).toMillis();
                handleRateLimitHeader(resp);
                token = newToken;
            }
        }

        int statusCode = resp.statusCode();
        String details = (statusCode >= 200 && statusCode < 300)
                ? "Successo"
                : extractErrorMessage(resp.body(), "HTTP " + statusCode);

        logApi(req.method(), req.uri().toString(), statusCode, details);

        if (statusCode >= 200 && statusCode < 300) {
            logger.info("<-- [HTTP {}] {} {} ({} ms)", statusCode, req.method(), req.uri(), durationMs);
            if (logger.isDebugEnabled()) {
                logger.debug("    Response body snippet: {}", truncateBody(resp.body(), 350));
            }
        } else if (statusCode == 400) {
            String errReason = resp.body().contains("invalid_grant") ? "invalid_grant" : "BAD_REQUEST";
            logger.warn("<-- [HTTP 400 BAD REQUEST] {} {} ({} ms) | Errore: {}", req.method(), req.uri(), durationMs, details);
            if (logger.isDebugEnabled()) {
                logger.debug("    Raw Error Body: {}", resp.body());
            }
            throw new SpotifyApiException(400, details, errReason, 0);
        } else if (statusCode == 401) {
            logger.warn("<-- [HTTP 401 UNAUTHORIZED] {} {} ({} ms) | Sessione non valida", req.method(), req.uri(), durationMs);
            throw new SpotifyApiException(401, "Sessione Spotify scaduta o non autorizzata. Effettua nuovamente il login.", "UNAUTHORIZED", 0);
        } else if (statusCode == 403) {
            boolean isQuota = resp.body().contains("quota_exceeded") || resp.body().contains("QUOTA_EXCEEDED");
            String reason = isQuota ? "QUOTA_EXCEEDED" : "FORBIDDEN";
            String msg = isQuota
                    ? "Quota Spotify superata (Development Mode). Inserisci il tuo Client ID personale in Impostazioni per avere una quota illimitata."
                    : details;
            logger.warn("<-- [HTTP 403 FORBIDDEN] {} {} ({} ms) | Quota={}, Motivo: {}", req.method(), req.uri(), durationMs, isQuota, msg);
            throw new SpotifyApiException(403, msg, reason, 0);
        } else if (statusCode == 429) {
            boolean isQuota = resp.body().contains("quota_exceeded") || resp.body().contains("QUOTA_EXCEEDED");
            long retry = getRateLimitRemainingSeconds();
            String reason = isQuota ? "QUOTA_EXCEEDED" : "RATE_LIMITED";
            logger.warn("<-- [HTTP 429 RATE LIMIT] {} {} ({} ms) | Retry: {}s, Quota={}", req.method(), req.uri(), durationMs, retry, isQuota);
            throw new SpotifyApiException(429, rateLimitMessage(retry), reason, retry);
        } else if (statusCode >= 500) {
            logger.error("<-- [HTTP {} SERVER ERROR] {} {} ({} ms) | Body: {}", statusCode, req.method(), req.uri(), durationMs, resp.body());
            throw new SpotifyApiException(statusCode, "Errore server temporaneo di Spotify. Riprova tra poco.", "SERVER_ERROR", 0);
        }

        return resp;
    }

    // --- Autenticazione & Scambio Token ---

    public OAuthTokens exchangeCodeForTokens(String clientId, String code, String redirectUri, String codeVerifier) throws IOException, InterruptedException, SpotifyApiException {
        String body = "client_id=" + PkceHelper.urlEncode(clientId)
                + "&grant_type=authorization_code"
                + "&code=" + PkceHelper.urlEncode(code)
                + "&redirect_uri=" + PkceHelper.urlEncode(redirectUri)
                + "&code_verifier=" + PkceHelper.urlEncode(codeVerifier);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://accounts.spotify.com/api/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(15))
                .build();

        Instant start = Instant.now();
        logger.info("--> [AUTH REQUEST] POST https://accounts.spotify.com/api/token (grant_type=authorization_code, client_id={})", clientId);
        logger.debug("    Token exchange payload: client_id={}, redirect_uri={}, code=[PROTECTED], code_verifier=[PROTECTED]", clientId, redirectUri);

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        long durationMs = Duration.between(start, Instant.now()).toMillis();
        handleRateLimitHeader(resp);

        if (resp.statusCode() != 200) {
            String err = extractErrorMessage(resp.body(), "HTTP " + resp.statusCode());
            logger.error("<-- [AUTH ERROR] POST https://accounts.spotify.com/api/token -> HTTP {} ({} ms) | {}", resp.statusCode(), durationMs, err);
            logApi("POST", "https://accounts.spotify.com/api/token", resp.statusCode(), err);
            throw new SpotifyApiException(resp.statusCode(), "Scambio codice fallito: " + err, "EXCHANGE_FAILED", 0);
        }

        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        if (json == null) throw new IOException("Risposta JSON non valida da Spotify");

        String accessToken = json.getString("access_token", "");
        String refreshToken = json.getString("refresh_token", "");
        long expiresIn = json.getLong("expires_in", 3600);
        long expiresAt = Instant.now().getEpochSecond() + expiresIn;

        logger.info("<-- [AUTH SUCCESS] POST https://accounts.spotify.com/api/token -> HTTP 200 ({} ms) | Token acquisito con successo (expires_in: {}s)", durationMs, expiresIn);
        logApi("POST", "https://accounts.spotify.com/api/token", 200, "Token scambiato con successo");
        return new OAuthTokens(accessToken, refreshToken, clientId, expiresAt);
    }

    public OAuthTokens refreshTokens(String clientId, String refreshToken) throws IOException, InterruptedException, SpotifyApiException {
        String body = "grant_type=refresh_token"
                + "&refresh_token=" + PkceHelper.urlEncode(refreshToken)
                + "&client_id=" + PkceHelper.urlEncode(clientId);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("https://accounts.spotify.com/api/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .timeout(Duration.ofSeconds(15))
                .build();

        Instant start = Instant.now();
        logger.info("--> [AUTH REFRESH] POST https://accounts.spotify.com/api/token (grant_type=refresh_token, client_id={}, refresh_token={})", clientId, maskToken(refreshToken));

        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        long durationMs = Duration.between(start, Instant.now()).toMillis();
        handleRateLimitHeader(resp);

        if (resp.statusCode() == 400) {
            String errBody = resp.body();
            String errReason = errBody.contains("invalid_grant") ? "invalid_grant" : "BAD_REQUEST";
            String msg = errReason.equals("invalid_grant")
                    ? "Il refresh token Spotify è scaduto (dopo 6 mesi dall'autorizzazione originale) o è stato revocato. È necessario effettuare nuovamente il login."
                    : extractErrorMessage(errBody, "Refresh token rifiutato");

            logger.warn("<-- [AUTH REFRESH FAILED] POST /api/token -> HTTP 400 ({} ms) | {}", durationMs, msg);
            logApi("POST", "https://accounts.spotify.com/api/token", 400, msg);
            throw new SpotifyApiException(400, msg, errReason, 0);
        }

        if (resp.statusCode() != 200) {
            String err = extractErrorMessage(resp.body(), "HTTP " + resp.statusCode());
            logger.error("<-- [AUTH REFRESH FAILED] POST /api/token -> HTTP {} ({} ms) | {}", resp.statusCode(), durationMs, err);
            logApi("POST", "https://accounts.spotify.com/api/token", resp.statusCode(), err);
            throw new SpotifyApiException(resp.statusCode(), "Refresh token fallito: " + err, "REFRESH_FAILED", 0);
        }

        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        if (json == null) throw new IOException("Risposta JSON non valida da Spotify");

        String newAccess = json.getString("access_token", "");
        String newRefresh = json.getString("refresh_token", refreshToken);
        long expiresIn = json.getLong("expires_in", 3600);
        long expiresAt = Instant.now().getEpochSecond() + expiresIn;

        logger.info("<-- [AUTH REFRESH SUCCESS] POST /api/token -> HTTP 200 ({} ms) | Token rinnovato con successo (expires_in: {}s)", durationMs, expiresIn);
        logApi("POST", "https://accounts.spotify.com/api/token", 200, "Token rinnovato con successo");
        return new OAuthTokens(newAccess, newRefresh, clientId, expiresAt);
    }

    // --- Profilo Utente & ID Utente ---

    public UserProfile fetchUserProfile(String accessToken) throws IOException, InterruptedException, SpotifyApiException {
        logger.info("[API ACTION] Richiesta profilo utente corrente (GET /v1/me)");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("https://api.spotify.com/v1/me"))
                .GET()
                .timeout(Duration.ofSeconds(10));

        HttpResponse<String> resp = executeWithRetry(builder, accessToken);
        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        if (json == null) return null;

        String id = json.getString("id", "");
        String displayName = json.getString("display_name", id);
        String email = json.getString("email", "");
        String product = json.getString("product", "free");

        logger.info("[PROFILE LOADED] User ID: '{}', DisplayName: '{}', Product: '{}'", id, displayName, product);
        return new UserProfile(id, displayName, email, product);
    }

    // --- Playlist dell'Utente (Paginazione & Filtraggio per owner.id) ---

    /** Id fittizio della raccolta "Brani preferiti" mostrata in cima alla libreria. */
    public static final String LIKED_TRACKS_ID = "__LIKED_TRACKS__";
    /** Numero massimo di brani caricati per playlist / raccolta (paginazione da 50). */
    public static final int MAX_PLAYLIST_TRACKS = 1000;

    public static boolean isLikedTracks(String playlistIdOrUri) {
        return playlistIdOrUri != null
                && (playlistIdOrUri.equals(LIKED_TRACKS_ID) || playlistIdOrUri.endsWith(":collection")
                || playlistIdOrUri.contains("collection:tracks"));
    }

    /** URI di contesto Spotify Connect della raccolta "Brani preferiti" dell'utente. */
    public static String likedTracksUri(String userId) {
        return "spotify:user:" + userId + ":collection";
    }

    /**
     * Numero di brani di una playlist: lo schema di febbraio 2026 lo espone in "items.total",
     * quello precedente in "tracks.total".
     */
    public static int playlistTrackCount(JsonHelper.JsonObject item) {
        JsonHelper.JsonObject itemsRef = item.getObject("items");
        int total = itemsRef != null ? itemsRef.getInt("total", 0) : 0;
        if (total == 0) {
            JsonHelper.JsonObject tracksRef = item.getObject("tracks");
            if (tracksRef != null) total = tracksRef.getInt("total", 0);
        }
        if (total == 0) total = item.getInt("total_tracks", 0);
        return total;
    }

    /** Numero di brani salvati tra i preferiti (GET /v1/me/tracks?limit=1 → total); -1 se non disponibile. */
    public int fetchLikedTracksCount(String accessToken) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.spotify.com/v1/me/tracks?limit=1"))
                    .GET()
                    .timeout(Duration.ofSeconds(10));
            JsonHelper.JsonObject json = JsonHelper.parseObject(executeWithRetry(builder, accessToken).body());
            return json != null ? json.getInt("total", 0) : 0;
        } catch (Exception e) {
            logger.warn("[LIKED TRACKS] Conteggio brani preferiti non disponibile: {}", e.getMessage());
            return -1;
        }
    }

    public List<UserPlaylist> fetchUserPlaylists(String accessToken, String currentUserId, boolean includeCollaborative)
            throws IOException, InterruptedException, SpotifyApiException {

        if (currentUserId == null || currentUserId.isBlank()) {
            throw new IllegalArgumentException("currentUserId non può essere vuoto per il filtraggio delle playlist.");
        }

        logger.info("[API ACTION] Recupero playlist dell'utente '{}' (includeCollaborative={})", currentUserId, includeCollaborative);
        List<UserPlaylist> filteredPlaylists = new ArrayList<>();
        int offset = 0;
        final int limit = 50;
        boolean hasMore = true;

        while (hasMore) {
            String url = "https://api.spotify.com/v1/me/playlists?limit=" + limit + "&offset=" + offset;
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .GET()
                    .timeout(Duration.ofSeconds(12));

            HttpResponse<String> resp = executeWithRetry(builder, accessToken);
            JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
            if (json == null) break;

            JsonHelper.JsonArray items = json.getArray("items");
            if (items == null || items.size() == 0) {
                hasMore = false;
                break;
            }

            for (Object o : items) {
                if (o instanceof JsonHelper.JsonObject item) {
                    String id = item.getString("id", null);
                    if (id == null || id.isBlank()) continue;

                    String uri = item.getString("uri", "spotify:playlist:" + id);
                    String name = item.getString("name", "Playlist senza nome");
                    String desc = item.getString("description", "");
                    boolean isCollaborative = item.getBoolean("collaborative", false);
                    boolean isPublic = item.getBoolean("public", true);

                    int total = playlistTrackCount(item);

                    String ownerId = "";
                    String ownerName = "Spotify";
                    JsonHelper.JsonObject ownerObj = item.getObject("owner");
                    if (ownerObj != null) {
                        ownerId = ownerObj.getString("id", "");
                        ownerName = ownerObj.getString("display_name", ownerId);
                    }

                    boolean isOwner = ownerId.equalsIgnoreCase(currentUserId);
                    boolean isAllowedCollab = isCollaborative && includeCollaborative;

                    if (isOwner || isAllowedCollab) {
                        String imageUrl = pickImage(item.getArray("images"), 300);
                        filteredPlaylists.add(new UserPlaylist(id, uri, name, desc, total, ownerId, ownerName, isCollaborative, isPublic, imageUrl));
                    }
                }
            }

            Object nextUrl = json.get("next");
            if (nextUrl == null || nextUrl.toString().equalsIgnoreCase("null") || items.size() < limit) {
                hasMore = false;
            } else {
                offset += items.size();
                if (offset >= 1000) hasMore = false;
            }
        }

        logger.info("[PLAYLISTS LOADED] Recuperate {} playlist create dall'utente (dopo filtraggio owner.id)", filteredPlaylists.size());

        // Raccolta "Brani preferiti" sempre in cima (come nel client Android)
        int likedCount = fetchLikedTracksCount(accessToken);
        if (likedCount >= 0) {
            filteredPlaylists.add(0, new UserPlaylist(LIKED_TRACKS_ID, likedTracksUri(currentUserId), "Brani preferiti",
                    "I brani a cui hai messo Mi piace", likedCount, currentUserId, "La tua raccolta", false, false, ""));
        }
        return filteredPlaylists;
    }

    // --- Brani Playlist (/items con null-safety) ---

    public List<SearchResultItem> fetchPlaylistTracks(String accessToken, String playlistId)
            throws IOException, InterruptedException, SpotifyApiException {

        boolean liked = isLikedTracks(playlistId);
        String url = liked
                ? "https://api.spotify.com/v1/me/tracks?limit=50"
                : "https://api.spotify.com/v1/playlists/" + playlistId + "/items?limit=50";
        logger.info("[API ACTION] Recupero brani di '{}'", liked ? "Brani preferiti" : playlistId);

        List<SearchResultItem> results = new ArrayList<>();
        boolean triedFallback = liked;
        while (url != null && results.size() < MAX_PLAYLIST_TRACKS) {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .GET()
                    .timeout(Duration.ofSeconds(12));

            HttpResponse<String> resp;
            try {
                resp = executeWithRetry(builder, accessToken);
            } catch (SpotifyApiException e) {
                int code = e.getStatusCode();
                if (!triedFallback && results.isEmpty() && (code == 404 || code == 400 || code == 403)) {
                    logger.warn("[PLAYLIST FALLBACK] /items ha restituito {} per playlist {}. Fallback su /tracks...", code, playlistId);
                    triedFallback = true;
                    url = "https://api.spotify.com/v1/playlists/" + playlistId + "/tracks?limit=50";
                    continue;
                }
                throw e;
            }

            JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
            if (json == null) break;
            JsonHelper.JsonArray items = json.getArray("items");
            if (items != null) {
                for (Object o : items) {
                    if (results.size() >= MAX_PLAYLIST_TRACKS) break;
                    if (o instanceof JsonHelper.JsonObject itemWrapper) {
                        JsonHelper.JsonObject track = itemWrapper.getObject("item");
                        if (track == null) track = itemWrapper.getObject("track");
                        if (track == null) continue;
                        String uri = track.getString("uri", "");
                        if (uri == null || uri.isBlank() || uri.startsWith("spotify:local:")) continue;
                        results.add(parseTrackItem(track));
                    }
                }
            }
            Object next = json.get("next");
            url = (next == null || next.toString().isBlank() || next.toString().equalsIgnoreCase("null")) ? null : next.toString();
        }
        logger.info("[TRACKS LOADED] Caricati {} brani per {}", results.size(), liked ? "Brani preferiti" : "la playlist " + playlistId);
        return results;
    }

    /** Converte un oggetto "track" (o "episode") dell'API Web in SearchResultItem. */
    static SearchResultItem parseTrackItem(JsonHelper.JsonObject track) {
        String uri = track.getString("uri", "");
        String name = track.getString("name", "Traccia senza titolo");
        long duration = track.getLong("duration_ms", 0);
        String preview = track.getString("preview_url", "");

        String artists = "Artista Sconosciuto";
        JsonHelper.JsonArray artArr = track.getArray("artists");
        if (artArr != null && artArr.size() > 0) {
            List<String> artNames = new ArrayList<>();
            for (Object a : artArr) {
                if (a instanceof JsonHelper.JsonObject artObj) {
                    String aName = artObj.getString("name", "");
                    if (!aName.isBlank()) artNames.add(aName);
                }
            }
            if (!artNames.isEmpty()) artists = String.join(", ", artNames);
        }

        String album = "";
        String image;
        JsonHelper.JsonObject albumObj = track.getObject("album");
        JsonHelper.JsonObject showObj = track.getObject("show");
        if (albumObj != null) {
            album = albumObj.getString("name", "");
            image = albumImage(albumObj, 300);
        } else if (showObj != null) {
            // Episodio di podcast: il "programma" fa da artista
            artists = showObj.getString("name", artists);
            album = "Podcast";
            image = pickImage(track.getArray("images"), 300);
            if (image.isBlank()) image = pickImage(showObj.getArray("images"), 300);
        } else {
            image = pickImage(track.getArray("images"), 300);
        }
        return new SearchResultItem(uri, name, artists, album, duration, preview, image);
    }

    /** Coda di Spotify Connect: brano corrente e brani successivi (GET /v1/me/player/queue). */
    public record QueueSnapshot(SearchResultItem current, List<SearchResultItem> upcoming) {}

    public QueueSnapshot fetchQueue(String accessToken) throws IOException, InterruptedException, SpotifyApiException {
        logger.debug("[API ACTION] Lettura coda di riproduzione (GET /v1/me/player/queue)");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("https://api.spotify.com/v1/me/player/queue"))
                .GET()
                .timeout(Duration.ofSeconds(10));
        HttpResponse<String> resp = executeWithRetry(builder, accessToken);
        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        SearchResultItem current = null;
        List<SearchResultItem> upcoming = new ArrayList<>();
        if (json != null) {
            JsonHelper.JsonObject cur = json.getObject("currently_playing");
            if (cur != null) current = parseTrackItem(cur);
            JsonHelper.JsonArray queue = json.getArray("queue");
            if (queue != null) {
                for (Object o : queue) {
                    if (o instanceof JsonHelper.JsonObject t) upcoming.add(parseTrackItem(t));
                }
            }
        }
        return new QueueSnapshot(current, upcoming);
    }

    // --- Sezione Ricerca (Cache, Paginazione, limit <= 10) ---

    public SearchResultPage search(String accessToken, String rawQuery, int offset, int limit)
            throws IOException, InterruptedException, SpotifyApiException {

        if (rawQuery == null) {
            return new SearchResultPage(Collections.emptyList(), 0, 0, 10);
        }
        String q = rawQuery.trim();
        if (q.isBlank()) {
            return new SearchResultPage(Collections.emptyList(), 0, 0, 10);
        }

        if (q.length() > 250) {
            q = q.substring(0, 250).trim();
        }

        int safeLimit = Math.min(10, Math.max(1, limit));
        int safeOffset = Math.max(0, Math.min(1000, offset));

        String cacheKey = q.toLowerCase() + "::off=" + safeOffset + "::lim=" + safeLimit;
        CachedSearch cached = searchCache.get(cacheKey);
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) {
            logger.info("[CACHE HIT] Risultati ricerca in cache per query='{}' (offset={}, limit={})", q, safeOffset, safeLimit);
            return cached.page();
        }

        String encodedQ = PkceHelper.urlEncode(q);
        String url = "https://api.spotify.com/v1/search?q=" + encodedQ + "&type=track&limit=" + safeLimit + "&offset=" + safeOffset;
        logger.info("[SEARCH REQUEST] Esecuzione ricerca: query='{}', limit={}, offset={}", q, safeLimit, safeOffset);

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .GET()
                .timeout(Duration.ofSeconds(10));

        HttpResponse<String> resp = executeWithRetry(builder, accessToken);

        List<SearchResultItem> results = new ArrayList<>();
        int total = 0;
        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        if (json != null) {
            JsonHelper.JsonObject tracksObj = json.getObject("tracks");
            if (tracksObj != null) {
                total = tracksObj.getInt("total", 0);
                JsonHelper.JsonArray items = tracksObj.getArray("items");
                if (items != null) {
                    for (Object o : items) {
                        if (o instanceof JsonHelper.JsonObject item) {
                            String uri = item.getString("uri", "");
                            String name = item.getString("name", "Traccia");
                            long duration = item.getLong("duration_ms", 0);
                            String preview = item.getString("preview_url", "");

                            String artists = "Artista Sconosciuto";
                            JsonHelper.JsonArray artArr = item.getArray("artists");
                            if (artArr != null && artArr.size() > 0) {
                                List<String> artNames = new ArrayList<>();
                                for (Object a : artArr) {
                                    if (a instanceof JsonHelper.JsonObject artObj) {
                                        String aName = artObj.getString("name", "");
                                        if (!aName.isBlank()) artNames.add(aName);
                                    }
                                }
                                artists = String.join(", ", artNames);
                            }

                            String album = "";
                            JsonHelper.JsonObject albumObj = item.getObject("album");
                            if (albumObj != null) {
                                album = albumObj.getString("name", "");
                            }

                            results.add(new SearchResultItem(uri, name, artists, album, duration, preview, albumImage(albumObj, 300)));
                        }
                    }
                }
            }
        }

        SearchResultPage page = new SearchResultPage(results, total, safeOffset, safeLimit);
        searchCache.put(cacheKey, new CachedSearch(page, Instant.now().plus(SEARCH_CACHE_TTL)));
        logger.info("[SEARCH SUCCESS] Trovati {} brani (totale: {}) per query='{}'", results.size(), total, q);
        return page;
    }

    // --- Comandi Player & Spotify Connect ---

    public record PlayerCommandResult(boolean success, int statusCode, String message, String reason) {
        public boolean isNoActiveDevice() {
            return "NO_ACTIVE_DEVICE".equalsIgnoreCase(reason) || statusCode == 404;
        }
        public boolean isPremiumRequired() {
            return "PREMIUM_REQUIRED".equalsIgnoreCase(reason) || (statusCode == 403 && message != null && message.toLowerCase().contains("premium"));
        }
    }

    public PlayerCommandResult executePlayerCommand(HttpRequest.Builder reqBuilder, String token) {
        if (isRateLimited()) {
            long rem = getRateLimitRemainingSeconds();
            logger.warn("[PLAYER COMMAND BLOCKED] Rate limit attivo. Attesa: {}s", rem);
            return new PlayerCommandResult(false, 429, rateLimitMessage(rem), "RATE_LIMITED");
        }

        try {
            HttpRequest req = reqBuilder.header("Authorization", "Bearer " + token).build();
            Instant start = Instant.now();
            logger.info("--> [PLAYER COMMAND] {} {}", req.method(), req.uri());
            lastPlayerCommandAt = System.currentTimeMillis();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            long durationMs = Duration.between(start, Instant.now()).toMillis();
            handleRateLimitHeader(resp);

            if (resp.statusCode() == 401 && tokenRefreshCallback != null) {
                logger.warn("<-- [PLAYER COMMAND 401] Token scaduto. Avvio refresh e retry comando...");
                logApi(req.method(), req.uri().toString(), 401, "Token scaduto durante comando player. Refresh automatico...");
                String newToken = tokenRefreshCallback.get();
                if (newToken != null && !newToken.isBlank()) {
                    HttpRequest retryReq = reqBuilder.copy().setHeader("Authorization", "Bearer " + newToken).build();
                    resp = httpClient.send(retryReq, HttpResponse.BodyHandlers.ofString());
                    handleRateLimitHeader(resp);
                }
            }

            int code = resp.statusCode();
            String body = resp.body() != null ? resp.body() : "";
            String details = (code >= 200 && code < 300) ? "Successo" : extractErrorMessage(body, "HTTP " + code);
            String reason = "OK";

            if (code >= 400) {
                if (body.contains("NO_ACTIVE_DEVICE") || body.contains("No active device") || code == 404) {
                    reason = "NO_ACTIVE_DEVICE";
                } else if (body.contains("PREMIUM_REQUIRED") || body.contains("Premium required")) {
                    reason = "PREMIUM_REQUIRED";
                } else if (body.contains("Restriction violated")) {
                    reason = "RESTRICTION_VIOLATED";
                } else if (code == 401) {
                    reason = "UNAUTHORIZED";
                } else if (code == 429) {
                    reason = "RATE_LIMITED";
                } else {
                    reason = "HTTP_" + code;
                }
                logger.warn("<-- [PLAYER COMMAND ERROR] {} {} -> HTTP {} ({} ms) | Reason: {}, Details: {}", req.method(), req.uri(), code, durationMs, reason, details);
            } else {
                logger.info("<-- [PLAYER COMMAND SUCCESS] {} {} -> HTTP {} ({} ms)", req.method(), req.uri(), code, durationMs);
            }

            logApi(req.method(), req.uri().toString(), code, details);
            return new PlayerCommandResult(code == 200 || code == 204, code, details, reason);
        } catch (Exception e) {
            String uriStr = "";
            try { uriStr = reqBuilder.build().uri().toString(); } catch (Exception ignored) {}
            logger.error("<-- [PLAYER COMMAND EXCEPTION] {} -> {}", uriStr, e.getMessage());
            logApi("PLAYER", uriStr, 0, "Eccezione di connessione: " + e.getMessage());
            return new PlayerCommandResult(false, 0, e.getMessage(), "NETWORK_ERROR");
        }
    }

    public List<SpotifyDevice> getAvailableDevices(String accessToken) throws IOException, InterruptedException, SpotifyApiException {
        logger.debug("[API ACTION] Interrogazione dispositivi Connect (GET /v1/me/player/devices)");
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("https://api.spotify.com/v1/me/player/devices"))
                .GET()
                .timeout(Duration.ofSeconds(8));

        HttpResponse<String> resp = executeWithRetry(builder, accessToken);
        List<SpotifyDevice> list = new ArrayList<>();
        JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
        if (json != null) {
            JsonHelper.JsonArray devices = json.getArray("devices");
            if (devices != null) {
                for (Object o : devices) {
                    if (o instanceof JsonHelper.JsonObject dev) {
                        String id = dev.getString("id", "");
                        String name = dev.getString("name", "Dispositivo");
                        String type = dev.getString("type", "Speaker");
                        boolean active = dev.getBoolean("is_active", false);
                        boolean restricted = dev.getBoolean("is_restricted", false);
                        int vol = dev.getInt("volume_percent", 50);
                        list.add(new SpotifyDevice(id, name, type, active, restricted, vol));
                    }
                }
            }
        }
        logger.debug("[DEVICES LOADED] Trovati {} dispositivi Connect registrati", list.size());
        return list;
    }

    public boolean transferPlayback(String accessToken, String deviceId, boolean play) {
        if (deviceId == null || deviceId.isBlank()) return false;
        try {
            logger.info("[PLAYER ACTION] Richiesta trasferimento riproduzione su device_id='{}' (play={})", deviceId, play);
            JsonHelper.JsonObject body = new JsonHelper.JsonObject();
            JsonHelper.JsonArray arr = new JsonHelper.JsonArray();
            arr.add(deviceId);
            body.put("device_ids", arr);
            body.put("play", play);

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.spotify.com/v1/me/player"))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toJsonString()))
                    .timeout(Duration.ofSeconds(6));

            PlayerCommandResult res = executePlayerCommand(builder, accessToken);
            return res.success();
        } catch (Exception e) {
            logger.error("[PLAYER ACTION ERROR] Transfer failed: {}", e.getMessage());
            logApi("PUT", "https://api.spotify.com/v1/me/player", 0, "Transfer failed: " + e.getMessage());
            return false;
        }
    }

    public PlayerCommandResult play(String accessToken, String deviceId, String contextUri, List<String> trackUris, String offsetTrackUri, Integer offsetPosition) {
        try {
            logger.info("[PLAYER ACTION] Richiesta Play: device_id='{}', contextUri='{}', trackCount={}", deviceId, contextUri, (trackUris != null ? trackUris.size() : 0));
            JsonHelper.JsonObject body = new JsonHelper.JsonObject();
            if (contextUri != null && !contextUri.isBlank()) {
                body.put("context_uri", contextUri);
                if (offsetTrackUri != null && !offsetTrackUri.isBlank()) {
                    JsonHelper.JsonObject offsetObj = new JsonHelper.JsonObject();
                    offsetObj.put("uri", offsetTrackUri);
                    body.put("offset", offsetObj);
                } else if (offsetPosition != null && offsetPosition >= 0) {
                    JsonHelper.JsonObject offsetObj = new JsonHelper.JsonObject();
                    offsetObj.put("position", offsetPosition);
                    body.put("offset", offsetObj);
                }
            } else if (trackUris != null && !trackUris.isEmpty()) {
                JsonHelper.JsonArray urisArr = new JsonHelper.JsonArray();
                for (String u : trackUris) urisArr.add(u);
                body.put("uris", urisArr);
                if (offsetPosition != null && offsetPosition >= 0 && offsetPosition < trackUris.size()) {
                    JsonHelper.JsonObject offsetObj = new JsonHelper.JsonObject();
                    offsetObj.put("position", offsetPosition);
                    body.put("offset", offsetObj);
                }
            }

            String url = "https://api.spotify.com/v1/me/player/play";
            if (deviceId != null && !deviceId.isBlank()) {
                url += "?device_id=" + PkceHelper.urlEncode(deviceId);
            }

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toJsonString()))
                    .timeout(Duration.ofSeconds(8));

            return executePlayerCommand(builder, accessToken);
        } catch (Exception e) {
            logger.error("[PLAYER ACTION ERROR] Play failed: {}", e.getMessage());
            logApi("PUT", "https://api.spotify.com/v1/me/player/play", 0, "Play failed: " + e.getMessage());
            return new PlayerCommandResult(false, 0, e.getMessage(), "EXCEPTION");
        }
    }

    public boolean play(String accessToken, String deviceId, String contextUri, List<String> trackUris) {
        PlayerCommandResult res = play(accessToken, deviceId, contextUri, trackUris, null, null);
        return res.success();
    }

    public boolean pause(String accessToken, String deviceId) {
        logger.info("[PLAYER ACTION] Richiesta Pause su device_id='{}'", deviceId);
        String url = "https://api.spotify.com/v1/me/player/pause";
        if (deviceId != null && !deviceId.isBlank()) {
            url += "?device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    public boolean next(String accessToken, String deviceId) {
        logger.info("[PLAYER ACTION] Richiesta Next Track su device_id='{}'", deviceId);
        String url = "https://api.spotify.com/v1/me/player/next";
        if (deviceId != null && !deviceId.isBlank()) {
            url += "?device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .POST(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    public boolean previous(String accessToken, String deviceId) {
        logger.info("[PLAYER ACTION] Richiesta Previous Track su device_id='{}'", deviceId);
        String url = "https://api.spotify.com/v1/me/player/previous";
        if (deviceId != null && !deviceId.isBlank()) {
            url += "?device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .POST(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    public boolean seek(String accessToken, long positionMs, String deviceId) {
        logger.info("[PLAYER ACTION] Richiesta Seek a {} ms su device_id='{}'", positionMs, deviceId);
        String url = "https://api.spotify.com/v1/me/player/seek?position_ms=" + positionMs;
        if (deviceId != null && !deviceId.isBlank()) {
            url += "&device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    /** Imposta il volume del dispositivo Connect; il risultato distingue "nessun dispositivo" e "volume non regolabile". */
    public PlayerCommandResult setVolume(String accessToken, int percent, String deviceId) {
        int clamped = Math.max(0, Math.min(100, percent));
        logger.info("[PLAYER ACTION] Richiesta Impostazione Volume a {}% su device_id='{}'", clamped, deviceId);
        String url = "https://api.spotify.com/v1/me/player/volume?volume_percent=" + clamped;
        if (deviceId != null && !deviceId.isBlank()) {
            url += "&device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        return executePlayerCommand(builder, accessToken);
    }

    public boolean setShuffle(String accessToken, boolean state, String deviceId) {
        logger.info("[PLAYER ACTION] Richiesta Shuffle={} su device_id='{}'", state, deviceId);
        String url = "https://api.spotify.com/v1/me/player/shuffle?state=" + state;
        if (deviceId != null && !deviceId.isBlank()) {
            url += "&device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    public boolean setRepeat(String accessToken, boolean state, String deviceId) {
        String val = state ? "track" : "off";
        logger.info("[PLAYER ACTION] Richiesta Repeat={} su device_id='{}'", val, deviceId);
        String url = "https://api.spotify.com/v1/me/player/repeat?state=" + val;
        if (deviceId != null && !deviceId.isBlank()) {
            url += "&device_id=" + PkceHelper.urlEncode(deviceId);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .PUT(HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofSeconds(6));

        PlayerCommandResult res = executePlayerCommand(builder, accessToken);
        return res.success();
    }

    public record PlaybackStatus(
            boolean isPlaying,
            long progressMs,
            String trackUri,
            String trackName,
            String artistName,
            String albumName,
            long durationMs,
            int volumePercent,
            boolean shuffle,
            boolean repeat,
            String deviceId,
            String deviceName,
            String imageUrl
    ) {}

    public PlaybackStatus getCurrentlyPlaying(String accessToken) {
        if (accessToken == null || isRateLimited()) return null;
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://api.spotify.com/v1/me/player"))
                    .header("Authorization", "Bearer " + accessToken)
                    .GET()
                    .timeout(Duration.ofSeconds(6))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            handleRateLimitHeader(resp);

            if (resp.statusCode() == 200 && resp.body() != null && !resp.body().isBlank()) {
                JsonHelper.JsonObject json = JsonHelper.parseObject(resp.body());
                if (json != null) {
                    boolean playing = json.getBoolean("is_playing", false);
                    long progress = json.getLong("progress_ms", 0);
                    boolean shuffle = json.getBoolean("shuffle_state", false);
                    String repeatState = json.getString("repeat_state", "off");
                    boolean repeat = !"off".equalsIgnoreCase(repeatState);

                    String devId = "";
                    String devName = "";
                    int vol = 50;
                    JsonHelper.JsonObject dev = json.getObject("device");
                    if (dev != null) {
                        devId = dev.getString("id", "");
                        devName = dev.getString("name", "");
                        vol = dev.getInt("volume_percent", 50);
                    }

                    JsonHelper.JsonObject item = json.getObject("item");
                    if (item != null) {
                        String uri = item.getString("uri", "");
                        String name = item.getString("name", "");
                        long dur = item.getLong("duration_ms", 0);

                        String artists = "";
                        JsonHelper.JsonArray arts = item.getArray("artists");
                        if (arts != null && arts.size() > 0) {
                            List<String> aList = new ArrayList<>();
                            for (Object a : arts) {
                                if (a instanceof JsonHelper.JsonObject ao) {
                                    aList.add(ao.getString("name", ""));
                                }
                            }
                            artists = String.join(", ", aList);
                        }

                        String album = "";
                        JsonHelper.JsonObject alb = item.getObject("album");
                        if (alb != null) album = alb.getString("name", "");
                        // Episodi podcast: copertina dello show
                        String image = alb != null ? albumImage(alb, 600) : pickImage(item.getArray("images"), 600);

                        return new PlaybackStatus(playing, progress, uri, name, artists, album, dur, vol, shuffle, repeat, devId, devName, image);
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
}
