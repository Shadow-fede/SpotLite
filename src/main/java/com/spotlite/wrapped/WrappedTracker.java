package com.spotlite.wrapped;

import com.spotlite.config.AppConfig;
import com.spotlite.models.TrackInfo;
import com.spotlite.util.JsonHelper;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Statistiche Wrapped del desktop.
 *
 * Totali, classifiche e serie di giorni si calcolano dall'elenco degli ascolti ({@link WrappedLog}), che può essere
 * condiviso con gli altri dispositivi tramite il SpotLite Wrapped Server. Restano solo locali la cronologia recente
 * (con i brani scartati), il numero di brani scartati e le statistiche della sessione.
 */
public class WrappedTracker {
    public record LeaderEntry(String name, int count, long durationSecs) {}

    private static final long SYNC_PERIOD_MIN = 5;
    private static final long SYNC_AFTER_PLAY_SEC = 10;

    private final WrappedStats stats;
    private long sessionListeningSeconds = 0;
    private long sessionTracksCompleted = 0;
    private final Path savePath;
    private final WrappedLog log;
    private volatile WrappedLog.Summary summary;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService syncExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "spotlite-wrapped-sync");
        t.setDaemon(true);
        return t;
    });
    private volatile String serverUrl = "";
    private volatile String serverToken = "";
    private ScheduledFuture<?> periodicSync;
    private ScheduledFuture<?> pendingSync;

    public WrappedTracker() {
        this.savePath = AppConfig.getAppDir().resolve("wrapped_stats.json");
        this.stats = new WrappedStats();
        this.log = new WrappedLog(AppConfig.getAppDir().toFile(), "desktop", hostName());
        loadLocal();
        refreshSummary();
    }

    private static String hostName() {
        try {
            String h = InetAddress.getLocalHost().getHostName();
            if (h != null && !h.isBlank()) return h;
        } catch (Exception ignored) {}
        String env = System.getenv("COMPUTERNAME");
        return env != null && !env.isBlank() ? env : "PC";
    }

    // =====================================================================================
    // File locale (cronologia, scartati) e importazione delle statistiche precedenti
    // =====================================================================================

    private void loadLocal() {
        if (!Files.exists(savePath)) {
            log.addBaselineOnce(null);
            return;
        }
        try {
            JsonHelper.JsonObject json = JsonHelper.parseObject(Files.readString(savePath, StandardCharsets.UTF_8));
            if (json == null) return;
            stats.totalTracksSkipped = json.getLong("total_tracks_skipped", 0);
            stats.firstRecordedDate = json.getString("first_recorded_date", LocalDate.now().toString());
            JsonHelper.JsonArray histArr = json.getArray("recent_history");
            if (histArr != null) {
                for (Object o : histArr) {
                    if (o instanceof JsonHelper.JsonObject item) {
                        stats.recentHistory.add(new PlayedTrackEntry(
                                item.getString("timestamp", ""),
                                item.getString("title", ""),
                                item.getString("artist", ""),
                                item.getString("album", ""),
                                item.getLong("played_seconds", 0),
                                item.getLong("total_seconds", 0),
                                item.getBoolean("qualified_for_wrapped", false)
                        ));
                    }
                }
            }
            // Versioni precedenti: i totali erano salvati qui. Diventano una "baseline" nell'elenco degli ascolti,
            // importata una sola volta (anche se il file di stato venisse cancellato non si conta due volte).
            if (!json.getBoolean("migrated_to_log", false)) {
                log.addBaselineOnce(legacyBaseline(json));
                save();
            } else {
                log.addBaselineOnce(null);
            }
        } catch (Exception e) {
            System.err.println("Impossibile caricare wrapped_stats.json: " + e.getMessage());
        }
    }

    private static WrappedLog.Baseline legacyBaseline(JsonHelper.JsonObject json) {
        List<WrappedLog.Entry> artists = new ArrayList<>();
        JsonHelper.JsonObject ac = json.getObject("artists_count");
        JsonHelper.JsonObject ad = json.getObject("artists_duration_secs");
        if (ac != null) {
            for (Map.Entry<String, Object> e : ac.getMap().entrySet()) {
                if (!(e.getValue() instanceof Number n)) continue;
                long secs = ad != null ? ad.getLong(e.getKey(), 0) : 0;
                artists.add(new WrappedLog.Entry(e.getKey(), "", n.longValue(), secs));
            }
        }
        List<WrappedLog.Entry> tracks = new ArrayList<>();
        JsonHelper.JsonObject tc = json.getObject("tracks_count");
        JsonHelper.JsonObject td = json.getObject("tracks_duration_secs");
        if (tc != null) {
            for (Map.Entry<String, Object> e : tc.getMap().entrySet()) {
                if (!(e.getValue() instanceof Number n)) continue;
                // Chiave precedente: "Artista - Titolo"
                String key = e.getKey();
                int sep = key.indexOf(" - ");
                String artist = sep > 0 ? key.substring(0, sep) : "";
                String title = sep > 0 ? key.substring(sep + 3) : key;
                long secs = td != null ? td.getLong(key, 0) : 0;
                tracks.add(new WrappedLog.Entry(title, artist, n.longValue(), secs));
            }
        }
        List<String> days = new ArrayList<>();
        String last = json.getString("last_active_date", "");
        if (!last.isBlank()) days = WrappedLog.streakDays(last, json.getInt("streak_days", 1));
        return new WrappedLog.Baseline(json.getLong("total_listening_seconds", 0),
                json.getLong("total_tracks_completed", 0), artists, tracks, days);
    }

    public synchronized void save() {
        try {
            Files.createDirectories(savePath.getParent());
            JsonHelper.JsonObject json = new JsonHelper.JsonObject();
            json.put("migrated_to_log", true);
            json.put("total_tracks_skipped", stats.totalTracksSkipped);
            json.put("first_recorded_date", stats.firstRecordedDate);

            JsonHelper.JsonArray hist = new JsonHelper.JsonArray();
            for (PlayedTrackEntry entry : stats.recentHistory) {
                JsonHelper.JsonObject obj = new JsonHelper.JsonObject();
                obj.put("timestamp", entry.timestamp());
                obj.put("title", entry.title());
                obj.put("artist", entry.artist());
                obj.put("album", entry.album());
                obj.put("played_seconds", entry.playedSeconds());
                obj.put("total_seconds", entry.totalSeconds());
                obj.put("qualified_for_wrapped", entry.qualifiedForWrapped());
                hist.add(obj);
            }
            json.put("recent_history", hist);

            Files.writeString(savePath, json.toPrettyString(0), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Impossibile salvare wrapped_stats.json: " + e.getMessage());
        }
    }

    // =====================================================================================
    // Registrazione
    // =====================================================================================

    /** Registra un brano terminato; {@code playedMs} = tempo ascoltato davvero (senza salti né pause). */
    public void recordTrack(TrackInfo track, long playedMs) {
        if (track == null || track.getTitle().isEmpty() || track.getArtist().isEmpty() || track.isPreview()) {
            return;
        }
        boolean qualified;
        synchronized (this) {
            long playedSecs = playedMs / 1000;
            long totalSecs = track.getDurationMs() / 1000;

            // Regola di Spotify Wrapped: almeno 30 secondi (o metà brano se dura meno di un minuto)
            long thresholdMs = (track.getDurationMs() > 0 && track.getDurationMs() < 60_000)
                    ? (track.getDurationMs() / 2)
                    : 30_000;
            qualified = playedMs >= thresholdMs;

            if (qualified) {
                sessionTracksCompleted++;
                sessionListeningSeconds += playedSecs;
                long startedAt = track.getStartedAtWall() > 0 ? track.getStartedAtWall() : System.currentTimeMillis() - playedMs;
                log.addLocalPlay(track.getUri(), track.getTitle(), track.getArtist(), track.getAlbum(),
                        startedAt, totalSecs > 0 ? Math.min(playedSecs, totalSecs) : playedSecs, totalSecs);
            } else {
                stats.totalTracksSkipped++;
            }

            // Cronologia recente (massimo 50 voci, solo su questo PC)
            stats.recentHistory.add(0, new PlayedTrackEntry(
                    LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                    track.getTitle(),
                    track.getArtist(),
                    track.getAlbum(),
                    playedSecs,
                    totalSecs,
                    qualified
            ));
            if (stats.recentHistory.size() > 50) {
                stats.recentHistory.subList(50, stats.recentHistory.size()).clear();
            }
            save();
        }
        refreshSummary();
        if (qualified) scheduleSync(SYNC_AFTER_PLAY_SEC);
    }

    private void refreshSummary() {
        WrappedLog.Summary s = log.summary(LocalDate.now());
        synchronized (this) {
            summary = s;
            stats.totalListeningSeconds = s.totalSeconds();
            stats.totalTracksCompleted = s.totalTracks();
            stats.streakDays = s.streakDays();
        }
        for (Runnable l : listeners) {
            try { l.run(); } catch (Exception ignored) {}
        }
    }

    // =====================================================================================
    // Sincronizzazione con il SpotLite Wrapped Server
    // =====================================================================================

    /** Imposta (o rimuove, con indirizzo vuoto) il server e sincronizza subito. */
    public synchronized void configureSync(String url, String token) {
        serverUrl = url == null ? "" : url.trim();
        serverToken = token == null ? "" : token.trim();
        if (periodicSync != null) periodicSync.cancel(false);
        periodicSync = null;
        if (isSyncConfigured()) {
            periodicSync = syncExec.scheduleWithFixedDelay(this::doSync, 2, SYNC_PERIOD_MIN * 60, TimeUnit.SECONDS);
        }
    }

    public boolean isSyncConfigured() {
        return !serverUrl.isBlank() && !serverToken.isBlank();
    }

    /** Sincronizza appena possibile (in background). */
    public void syncNow() {
        scheduleSync(0);
    }

    private synchronized void scheduleSync(long delaySec) {
        if (!isSyncConfigured() || syncExec.isShutdown()) return;
        if (pendingSync != null && !pendingSync.isDone()) {
            if (pendingSync.getDelay(TimeUnit.SECONDS) <= delaySec) return;
            pendingSync.cancel(false);
        }
        pendingSync = syncExec.schedule(this::doSync, delaySec, TimeUnit.SECONDS);
    }

    private void doSync() {
        if (!isSyncConfigured()) return;
        WrappedLog.SyncResult r = log.sync(serverUrl, serverToken);
        if (!r.ok()) System.err.println("[WRAPPED] Sincronizzazione non riuscita: " + r.message());
        refreshSummary();
    }

    /** Verifica indirizzo e codice (bloccante). */
    public static WrappedLog.SyncResult checkServer(String url, String token) {
        return WrappedLog.check(url, token);
    }

    /** Stato leggibile della sincronizzazione, per l'interfaccia. */
    public String syncStatus() {
        if (!isSyncConfigured()) return "Non collegato: le statistiche restano su questo PC.";
        long at = log.getLastSyncAt();
        String msg = log.getLastSyncMessage();
        int pending = log.pendingCount();
        StringBuilder sb = new StringBuilder();
        if (at > 0) {
            sb.append("Ultima sincronizzazione: ")
                    .append(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("dd/MM HH:mm")));
        } else {
            sb.append("Mai sincronizzato");
        }
        if (msg != null && !msg.isBlank() && !"Sincronizzato".equals(msg)) sb.append(" · ").append(msg);
        if (pending > 0) sb.append(" · ").append(pending).append(pending == 1 ? " ascolto da inviare" : " ascolti da inviare");
        return sb.toString();
    }

    public void addChangeListener(Runnable r) {
        listeners.add(r);
    }

    public void shutdown() {
        syncExec.shutdownNow();
    }

    // =====================================================================================
    // Lettura
    // =====================================================================================

    public synchronized List<LeaderEntry> topArtists(int limit) {
        List<LeaderEntry> list = new ArrayList<>();
        for (WrappedLog.Entry e : summary.artists()) {
            if (list.size() >= limit) break;
            list.add(new LeaderEntry(e.name(), (int) e.count(), e.seconds()));
        }
        return list;
    }

    public synchronized List<LeaderEntry> topTracks(int limit) {
        List<LeaderEntry> list = new ArrayList<>();
        for (WrappedLog.Entry e : summary.tracks()) {
            if (list.size() >= limit) break;
            String name = e.artist().isBlank() ? e.name() : e.name() + " — " + e.artist();
            list.add(new LeaderEntry(name, (int) e.count(), e.seconds()));
        }
        return list;
    }

    /** Dispositivi che hanno contribuito alle statistiche (più di uno solo con la sincronizzazione). */
    public List<WrappedLog.DeviceStat> devices() {
        return summary.devices();
    }

    public String deviceId() {
        return log.getDeviceId();
    }

    public synchronized float qualificationRate() {
        long total = stats.totalTracksCompleted + stats.totalTracksSkipped;
        if (total == 0) return 0f;
        return ((float) stats.totalTracksCompleted / total) * 100.0f;
    }

    public synchronized WrappedStats getStats() { return stats; }
    public synchronized long getSessionListeningSeconds() { return sessionListeningSeconds; }
    public synchronized long getSessionTracksCompleted() { return sessionTracksCompleted; }
}
