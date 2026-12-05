package com.spotlite.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Gestore persistente delle statistiche "Wrapped" di SpotLite Android.
 *
 * Istanza unica condivisa tra Activity e Service: in precedenza ciascuno creava la propria copia
 * in memoria, quindi gli ascolti registrati dal Service non comparivano nella scheda Wrapped
 * fino al riavvio dell'app.
 */
public class WrappedManager {

    public record Entry(String name, int count) {}

    private static final String PREFS_NAME = "spotlite_wrapped";
    private static final String KEY_TOTAL_MINUTES = "total_minutes";     // legacy (solo migrazione)
    private static final String KEY_TOTAL_SECONDS = "total_seconds";
    private static final String KEY_TOTAL_TRACKS = "total_tracks";
    private static final String KEY_STREAK_DAYS = "streak_days";
    private static final String KEY_LAST_DATE = "last_active_date";
    private static final String KEY_TOP_ARTISTS = "top_artists_json";
    private static final String KEY_TOP_TRACKS = "top_tracks_json";

    private static volatile WrappedManager instance;

    private final SharedPreferences prefs;
    private long totalSeconds = 0;
    private int totalTracks = 0;
    private int streakDays = 0;
    private String lastActiveDate = "";
    private final Map<String, Integer> artistCounts = new HashMap<>();
    private final Map<String, Integer> trackCounts = new HashMap<>();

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
        load();
    }

    private synchronized void load() {
        if (prefs.contains(KEY_TOTAL_SECONDS)) {
            totalSeconds = prefs.getLong(KEY_TOTAL_SECONDS, 0);
        } else {
            totalSeconds = prefs.getLong(KEY_TOTAL_MINUTES, 0) * 60;
        }
        totalTracks = prefs.getInt(KEY_TOTAL_TRACKS, 0);
        streakDays = prefs.getInt(KEY_STREAK_DAYS, 0);
        lastActiveDate = prefs.getString(KEY_LAST_DATE, "");
        readMap(KEY_TOP_ARTISTS, artistCounts);
        readMap(KEY_TOP_TRACKS, trackCounts);
    }

    private void readMap(String key, Map<String, Integer> target) {
        try {
            JSONObject obj = new JSONObject(prefs.getString(key, "{}"));
            for (Iterator<String> it = obj.keys(); it.hasNext(); ) {
                String k = it.next();
                target.put(k, obj.getInt(k));
            }
        } catch (Exception ignored) {}
    }

    private synchronized void save() {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putLong(KEY_TOTAL_SECONDS, totalSeconds);
        editor.putInt(KEY_TOTAL_TRACKS, totalTracks);
        editor.putInt(KEY_STREAK_DAYS, streakDays);
        editor.putString(KEY_LAST_DATE, lastActiveDate);
        try {
            editor.putString(KEY_TOP_ARTISTS, new JSONObject(new HashMap<>(artistCounts)).toString());
            editor.putString(KEY_TOP_TRACKS, new JSONObject(new HashMap<>(trackCounts)).toString());
        } catch (Exception ignored) {}
        editor.apply();
    }

    /** Registra un ascolto valido (>= 30 secondi). */
    public synchronized void recordScrobble(String trackTitle, String artistName, long listenedSeconds) {
        totalTracks++;
        totalSeconds += Math.max(0, listenedSeconds);
        if (artistName != null && !artistName.isBlank()) {
            // Più artisti separati da virgola: conta il principale
            String main = artistName.split(",")[0].trim();
            artistCounts.merge(main, 1, Integer::sum);
        }
        if (trackTitle != null && !trackTitle.isBlank()) {
            String key = trackTitle + (artistName != null && !artistName.isBlank() ? " — " + artistName.split(",")[0].trim() : "");
            trackCounts.merge(key, 1, Integer::sum);
        }
        updateDailyStreak();
        save();
    }

    private void updateDailyStreak() {
        LocalDate today = LocalDate.now();
        if (lastActiveDate == null || lastActiveDate.isBlank()) {
            streakDays = 1;
        } else {
            try {
                long days = ChronoUnit.DAYS.between(LocalDate.parse(lastActiveDate), today);
                if (days == 1) streakDays++;
                else if (days > 1 || streakDays <= 0) streakDays = 1;
            } catch (Exception e) {
                streakDays = 1;
            }
        }
        lastActiveDate = today.toString();
    }

    public synchronized long getTotalMinutes() {
        return totalSeconds / 60;
    }

    public synchronized int getTotalTracks() {
        return totalTracks;
    }

    /** Streak corrente: se l'ultimo ascolto risale a più di ieri la serie è interrotta. */
    public synchronized int getStreakDays() {
        if (lastActiveDate == null || lastActiveDate.isBlank()) return 0;
        try {
            long days = ChronoUnit.DAYS.between(LocalDate.parse(lastActiveDate), LocalDate.now());
            return days > 1 ? 0 : Math.max(1, streakDays);
        } catch (Exception e) {
            return 0;
        }
    }

    public synchronized List<Entry> getTopArtistEntries(int limit) {
        return top(artistCounts, limit);
    }

    public synchronized List<Entry> getTopTrackEntries(int limit) {
        return top(trackCounts, limit);
    }

    private static List<Entry> top(Map<String, Integer> map, int limit) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(map.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<Entry> res = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            res.add(new Entry(list.get(i).getKey(), list.get(i).getValue()));
        }
        return res;
    }
}
