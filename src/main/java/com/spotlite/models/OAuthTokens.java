package com.spotlite.models;

import com.spotlite.config.AppConfig;
import com.spotlite.util.JsonHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

public class OAuthTokens {
    private String accessToken;
    private String refreshToken;
    private String clientId;
    private long expiresAtSecs;

    public OAuthTokens() {
        this.accessToken = "";
        this.refreshToken = "";
        this.clientId = "";
        this.expiresAtSecs = 0;
    }

    public OAuthTokens(String accessToken, String refreshToken, String clientId, long expiresAtSecs) {
        this.accessToken = accessToken != null ? accessToken : "";
        this.refreshToken = refreshToken != null ? refreshToken : "";
        this.clientId = clientId != null ? clientId : "";
        this.expiresAtSecs = expiresAtSecs;
    }

    public boolean isValid() {
        return accessToken != null && !accessToken.isBlank()
                && expiresAtSecs > (Instant.now().getEpochSecond() + 60);
    }

    public static Path getTokensPath() {
        return AppConfig.getCacheDir().resolve("oauth_tokens.json");
    }

    public static void saveTokens(OAuthTokens tokens) {
        if (tokens == null) return;
        try {
            Path path = getTokensPath();
            Files.createDirectories(path.getParent());
            JsonHelper.JsonObject json = new JsonHelper.JsonObject();
            json.put("access_token", tokens.accessToken);
            json.put("refresh_token", tokens.refreshToken);
            json.put("client_id", tokens.clientId);
            json.put("expires_at_secs", tokens.expiresAtSecs);
            Files.writeString(path, json.toPrettyString(0), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Impossibile salvare i token OAuth: " + e.getMessage());
        }
    }

    public static OAuthTokens loadTokens() {
        Path path = getTokensPath();
        if (Files.exists(path)) {
            try {
                String content = Files.readString(path, StandardCharsets.UTF_8);
                JsonHelper.JsonObject json = JsonHelper.parseObject(content);
                if (json != null) {
                    return new OAuthTokens(
                            json.getString("access_token", ""),
                            json.getString("refresh_token", ""),
                            json.getString("client_id", ""),
                            json.getLong("expires_at_secs", 0)
                    );
                }
            } catch (Exception e) {
                System.err.println("Impossibile caricare i token OAuth: " + e.getMessage());
            }
        }
        return null;
    }

    public static void clearTokens() {
        try {
            Path path = getTokensPath();
            if (Files.exists(path)) {
                Files.delete(path);
            }
        } catch (IOException ignored) {}
    }

    public String getAccessToken() { return accessToken; }
    public void setAccessToken(String accessToken) { this.accessToken = accessToken; }

    public String getRefreshToken() { return refreshToken; }
    public void setRefreshToken(String refreshToken) { this.refreshToken = refreshToken; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public long getExpiresAtSecs() { return expiresAtSecs; }
    public void setExpiresAtSecs(long expiresAtSecs) { this.expiresAtSecs = expiresAtSecs; }
}
