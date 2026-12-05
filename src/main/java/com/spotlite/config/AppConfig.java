package com.spotlite.config;

import com.spotlite.util.JsonHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

public class AppConfig {
    public static final String DEFAULT_CLIENT_ID = "65b708073fc0480ea92a077233ca87bd";

    private String deviceName = "SpotLite (Java)";
    private String bitrate = "320"; // "96", "160", "320"
    private boolean normalisation = true;
    private int initialVolume = 32768; // ~50%
    private String preferredUi = "gui"; // "gui" or "tui"
    private String clientId = null;
    private boolean includeCollaborativePlaylists = false;
    // SpotLite Wrapped Server (facoltativo): statistiche Wrapped condivise tra i dispositivi
    private String wrappedServerUrl = "";
    private String wrappedServerToken = "";

    public AppConfig() {}

    public String effectiveClientId() {
        if (clientId != null && !clientId.trim().isEmpty()) {
            return clientId.trim();
        }
        return DEFAULT_CLIENT_ID;
    }

    public static Path getAppDir() {
        String appData = System.getenv("APPDATA");
        Path dir;
        if (appData != null && !appData.isBlank()) {
            dir = Paths.get(appData, "SpotLite");
        } else {
            String userHome = System.getProperty("user.home", ".");
            dir = Paths.get(userHome, ".spotlite");
        }
        try {
            Files.createDirectories(dir);
        } catch (IOException ignored) {}
        return dir;
    }

    public static Path getConfigPath() {
        return getAppDir().resolve("config.json");
    }

    public static Path getCacheDir() {
        Path cache = getAppDir().resolve("cache");
        try {
            Files.createDirectories(cache);
        } catch (IOException ignored) {}
        return cache;
    }

    public static AppConfig load() {
        Path path = getConfigPath();
        if (Files.exists(path)) {
            try {
                String content = Files.readString(path, StandardCharsets.UTF_8);
                JsonHelper.JsonObject json = JsonHelper.parseObject(content);
                if (json != null) {
                    AppConfig config = new AppConfig();
                    config.deviceName = json.getString("device_name", "SpotLite (Java)");
                    config.bitrate = json.getString("bitrate", "320");
                    config.normalisation = json.getBoolean("normalisation", true);
                    config.initialVolume = json.getInt("initial_volume", 32768);
                    config.preferredUi = json.getString("preferred_ui", "gui");
                    String cid = json.getString("client_id", null);
                    config.clientId = (cid != null && !cid.isBlank()) ? cid : null;
                    config.includeCollaborativePlaylists = json.getBoolean("include_collaborative_playlists", false);
                    config.wrappedServerUrl = json.getString("wrapped_server_url", "");
                    config.wrappedServerToken = json.getString("wrapped_server_token", "");
                    return config;
                }
            } catch (Exception e) {
                System.err.println("Impossibile leggere la configurazione: " + e.getMessage());
            }
        }
        AppConfig defaultConfig = new AppConfig();
        defaultConfig.save();
        return defaultConfig;
    }

    public void save() {
        try {
            Path path = getConfigPath();
            Files.createDirectories(path.getParent());
            JsonHelper.JsonObject json = new JsonHelper.JsonObject();
            json.put("device_name", deviceName);
            json.put("bitrate", bitrate);
            json.put("normalisation", normalisation);
            json.put("initial_volume", initialVolume);
            json.put("preferred_ui", preferredUi);
            if (clientId != null && !clientId.isBlank()) {
                json.put("client_id", clientId);
            }
            json.put("include_collaborative_playlists", includeCollaborativePlaylists);
            if (!wrappedServerUrl.isBlank()) json.put("wrapped_server_url", wrappedServerUrl);
            if (!wrappedServerToken.isBlank()) json.put("wrapped_server_token", wrappedServerToken);
            Files.writeString(path, json.toPrettyString(0), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Impossibile salvare la configurazione: " + e.getMessage());
        }
    }

    // Getters and Setters
    public String getDeviceName() { return deviceName; }
    public void setDeviceName(String deviceName) { this.deviceName = deviceName; }

    public String getBitrate() { return bitrate; }
    public void setBitrate(String bitrate) { this.bitrate = bitrate; }

    public boolean isNormalisation() { return normalisation; }
    public void setNormalisation(boolean normalisation) { this.normalisation = normalisation; }

    public int getInitialVolume() { return initialVolume; }
    public void setInitialVolume(int initialVolume) { this.initialVolume = initialVolume; }

    public String getPreferredUi() { return preferredUi; }
    public void setPreferredUi(String preferredUi) { this.preferredUi = preferredUi; }

    public String getClientId() { return clientId; }
    public void setClientId(String clientId) { this.clientId = clientId; }

    public boolean isIncludeCollaborativePlaylists() { return includeCollaborativePlaylists; }
    public void setIncludeCollaborativePlaylists(boolean include) { this.includeCollaborativePlaylists = include; }

    public String getWrappedServerUrl() { return wrappedServerUrl; }
    public void setWrappedServerUrl(String url) { this.wrappedServerUrl = url == null ? "" : url.trim(); }

    public String getWrappedServerToken() { return wrappedServerToken; }
    public void setWrappedServerToken(String token) { this.wrappedServerToken = token == null ? "" : token.trim(); }

    public AppConfig copy() {
        AppConfig c = new AppConfig();
        c.deviceName = this.deviceName;
        c.bitrate = this.bitrate;
        c.normalisation = this.normalisation;
        c.initialVolume = this.initialVolume;
        c.preferredUi = this.preferredUi;
        c.clientId = this.clientId;
        c.includeCollaborativePlaylists = this.includeCollaborativePlaylists;
        c.wrappedServerUrl = this.wrappedServerUrl;
        c.wrappedServerToken = this.wrappedServerToken;
        return c;
    }
}
