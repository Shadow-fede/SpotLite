package com.spotlite.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Statistiche "Wrapped" di SpotLite Android.
 *
 * Istanza unica condivisa tra Activity e Service. Le statistiche si calcolano dall'elenco degli ascolti
 * ({@link WrappedLog}), che può essere sincronizzato con il SpotLite Wrapped Server per avere gli stessi dati
 * su telefono e PC.
 */
public class WrappedManager {

    public record Entry(String name, int count) {}

    private static final String TAG = "WrappedManager";
    private static final String PREFS_NAME = "spotlite_wrapped";
    // Versioni precedenti: totali salvati nelle preferenze (letti una sola volta per l'importazione)
    private static final String KEY_TOTAL_MINUTES = "total_minutes";
    private static final String KEY_TOTAL_SECONDS = "total_seconds";
    private static final String KEY_TOTAL_TRACKS = "total_tracks";
    private static final String KEY_STREAK_DAYS = "streak_days";
    private static final String KEY_LAST_DATE = "last_active_date";
    private static final String KEY_TOP_ARTISTS = "top_artists_json";
    private static final String KEY_TOP_TRACKS = "top_tracks_json";
    private static final String KEY_MIGRATED = "migrated_to_log";
    // Sincronizzazione
    private static final String KEY_SERVER_URL = "server_url";
    private static final String KEY_SERVER_TOKEN = "server_token";

    private static final long SYNC_PERIOD_MIN = 15;
    private static final long SYNC_AFTER_PLAY_SEC = 15;

    private static volatile WrappedManager instance;

    private final SharedPreferences prefs;
    private final WrappedLog log;
    private volatile WrappedLog.Summary summary;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService syncExec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "spotlite-wrapped-sync");
        t.setDaemon(true);
        return t;
    });
    private ScheduledFuture<?> periodicSync, pendingSync;

    public static WrappedManager get(Context context) {
        if (instance == null) {
            synchronized (WrappedManager.class) {
                if (instance == null) instance = new WrappedManager(context.getApplicationContext());
            }
        }
        return instance;
    }

    private WrappedManager(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String model = Build.MODEL != null && !Build.MODEL.isBlank() ? Build.MODEL : "Android";
        this.log = new WrappedLog(new File(context.getFilesDir(), "wrapped"), "android", model);
        migrateLegacy();
        summary = log.summary(LocalDate.now());
        schedulePeriodic();
    }

    /** Importa una sola volta i totali delle versioni precedenti come "baseline" dell'elenco. */
    private void migrateLegacy() {
        if (prefs.getBoolean(KEY_MIGRATED, false)) {
            log.addBaselineOnce(null);
            return;
        }
        long seconds = prefs.contains(KEY_TOTAL_SECONDS)
                ? prefs.getLong(KEY_TOTAL_SECONDS, 0)
                : prefs.getLong(KEY_TOTAL_MINUTES, 0) * 60;
        long tracks = prefs.getInt(KEY_TOTAL_TRACKS, 0);
        List<WrappedLog.Entry> artists = new ArrayList<>();
        for (Map.Entry<String, Integer> e : readMap(KEY_TOP_ARTISTS).entrySet()) {
            artists.add(new WrappedLog.Entry(e.getKey(), "", e.getValue(), 0));
        }
        List<WrappedLog.Entry> topTracks = new ArrayList<>();
        for (Map.Entry<String, Integer> e : readMap(KEY_TOP_TRACKS).entrySet()) {
            // Chiave precedente: "Titolo — Artista"
            String key = e.getKey();
            int sep = key.lastIndexOf(" — ");
            String title = sep > 0 ? key.substring(0, sep) : key;
            String artist = sep > 0 ? key.substring(sep + 3) : "";
            topTracks.add(new WrappedLog.Entry(title, artist, e.getValue(), 0));
        }
        String last = prefs.getString(KEY_LAST_DATE, "");
        List<String> days = last == null || last.isBlank()
                ? new ArrayList<>()
                : WrappedLog.streakDays(last, prefs.getInt(KEY_STREAK_DAYS, 1));
        log.addBaselineOnce(new WrappedLog.Baseline(seconds, tracks, artists, topTracks, days));
        prefs.edit()
                .putBoolean(KEY_MIGRATED, true)
                .remove(KEY_TOTAL_MINUTES).remove(KEY_TOTAL_SECONDS).remove(KEY_TOTAL_TRACKS)
                .remove(KEY_STREAK_DAYS).remove(KEY_LAST_DATE).remove(KEY_TOP_ARTISTS).remove(KEY_TOP_TRACKS)
                .apply();
    }

    private Map<String, Integer> readMap(String key) {
        Map<String, Integer> out = new HashMap<>();
        try {
            JSONObject obj = new JSONObject(prefs.getString(key, "{}"));
            for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
                String k = it.next();
                out.put(k, obj.getInt(k));
            }
        } catch (Exception ignored) {}
        return out;
    }

    // =====================================================================================
    // Registrazione
    // =====================================================================================

    /** Registra un ascolto valido (>= 30 secondi); restituisce l'id per poterlo allungare a fine brano. */
    public String recordScrobble(String trackUri, String title, String artist, String album,
                                 long startedAtMs, long listenedSec, long durationSec) {
        WrappedLog.Event e = log.addLocalPlay(trackUri, title, artist, album, startedAtMs, listenedSec, durationSec);
        refresh();
        scheduleSync(SYNC_AFTER_PLAY_SEC);
        return e.id;
    }

    /** Aggiorna la durata di ascolto di un brano già registrato (a fine brano, in pausa, alla chiusura). */
    public void extendScrobble(String id, long listenedSec) {
        if (log.extendListened(id, listenedSec)) {
            refresh();
            scheduleSync(SYNC_AFTER_PLAY_SEC);
        }
    }

    private void refresh() {
        summary = log.summary(LocalDate.now());
        main.post(() -> {
            for (Runnable l : listeners) {
                try { l.run(); } catch (Exception ignored) {}
            }
        });
    }

    /** Chiamato sul thread principale quando le statistiche cambiano (ascolto o sincronizzazione). */
    public void addListener(Runnable r) { listeners.add(r); }

    public void removeListener(Runnable r) { listeners.remove(r); }

    // =====================================================================================
    // Sincronizzazione
    // =====================================================================================

    public String getServerUrl() { return prefs.getString(KEY_SERVER_URL, ""); }

    public String getServerToken() { return prefs.getString(KEY_SERVER_TOKEN, ""); }

    public boolean isSyncConfigured() {
        return !getServerUrl().isBlank() && !getServerToken().isBlank();
    }

    /** Salva indirizzo e codice (vuoti = sincronizzazione disattivata) e sincronizza subito. */
    public void configure(String url, String token) {
        prefs.edit()
                .putString(KEY_SERVER_URL, WrappedLog.normalizeUrl(url))
                .putString(KEY_SERVER_TOKEN, token == null ? "" : token.trim())
                .apply();
        schedulePeriodic();
        syncNow();
        refresh();
    }

    public void syncNow() { scheduleSync(0); }

    private synchronized void schedulePeriodic() {
        if (periodicSync != null) periodicSync.cancel(false);
        periodicSync = null;
        if (isSyncConfigured()) {
            periodicSync = syncExec.scheduleWithFixedDelay(this::doSync, SYNC_PERIOD_MIN, SYNC_PERIOD_MIN, TimeUnit.MINUTES);
        }
    }

    private synchronized void scheduleSync(long delaySec) {
        if (!isSyncConfigured()) return;
        if (pendingSync != null && !pendingSync.isDone()) {
            if (pendingSync.getDelay(TimeUnit.SECONDS) <= delaySec) return;
            pendingSync.cancel(false);
        }
        pendingSync = syncExec.schedule(this::doSync, delaySec, TimeUnit.SECONDS);
    }

    private void doSync() {
        if (!isSyncConfigured()) return;
        WrappedLog.SyncResult r = log.sync(getServerUrl(), getServerToken());
        Log.i(TAG, "Sincronizzazione Wrapped: " + r);
        refresh();
    }

    /** Verifica indirizzo e codice senza inviare dati; il risultato arriva sul thread principale. */
    public void check(String url, String token, java.util.function.Consumer<WrappedLog.SyncResult> callback) {
        syncExec.execute(() -> {
            WrappedLog.SyncResult r = WrappedLog.check(url, token);
            main.post(() -> callback.accept(r));
        });
    }

    /** Stato leggibile della sincronizzazione. */
    public String syncStatus() {
        if (!isSyncConfigured()) return "Non collegato: le statistiche restano su questo telefono.";
        long at = log.getLastSyncAt();
        String msg = log.getLastSyncMessage();
        int pending = log.pendingCount();
        StringBuilder sb = new StringBuilder();
        sb.append(at > 0
                ? "Ultima sincronizzazione: " + new SimpleDateFormat("dd/MM HH:mm", Locale.ITALY).format(new Date(at))
                : "Mai sincronizzato");
        if (msg != null && !msg.isBlank() && !"Sincronizzato".equals(msg)) sb.append(" · ").append(msg);
        if (pending > 0) sb.append(" · ").append(pending).append(pending == 1 ? " ascolto da inviare" : " ascolti da inviare");
        return sb.toString();
    }

    public int deviceCount() { return summary.devices().size(); }

    // =====================================================================================
    // Lettura
    // =====================================================================================

    public long getTotalMinutes() { return summary.totalSeconds() / 60; }

    public int getTotalTracks() { return (int) summary.totalTracks(); }

    /** Giorni consecutivi con ascolti fino a oggi (0 se ieri e oggi non c'è nulla). */
    public int getStreakDays() { return summary.streakDays(); }

    public List<Entry> getTopArtistEntries(int limit) {
        List<Entry> res = new ArrayList<>();
        for (WrappedLog.Entry e : summary.artists()) {
            if (res.size() >= limit) break;
            res.add(new Entry(e.name(), (int) e.count()));
        }
        return res;
    }

    public List<Entry> getTopTrackEntries(int limit) {
        List<Entry> res = new ArrayList<>();
        for (WrappedLog.Entry e : summary.tracks()) {
            if (res.size() >= limit) break;
            res.add(new Entry(e.artist().isBlank() ? e.name() : e.name() + " — " + e.artist(), (int) e.count()));
        }
        return res;
    }
}
