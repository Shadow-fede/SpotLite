package com.spotlite.android;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Gestore persistente delle statistiche Spotify Wrapped per SpotLite Android.
 * Risolve i bug storici della versione Rust:
 * 1. Calcolo dello streak rigoroso con ChronoUnit.DAYS.between
 * 2. Hook per salvare tempestivamente le tracce ascoltate per >= 30 secondi
 */
public class WrappedManager {

    private static final String PREFS_NAME = "spotlite_wrapped";
    private static final String KEY_TOTAL_MINUTES = "total_minutes";
    private static final String KEY_TOTAL_TRACKS = "total_tracks";
    private static final String KEY_STREAK_DAYS = "streak_days";
    private static final String KEY_LAST_DATE = "last_active_date";
    private static final String KEY_TOP_ARTISTS = "top_artists_json";
    private static final String KEY_TOP_TRACKS = "top_tracks_json";

    private final SharedPreferences prefs;
    private long totalMinutes = 0;
    private int totalTracks = 0;
    private int streakDays = 1;
    private String lastActiveDate = "";
    private final Map<String, Integer> artistCounts = new HashMap<>();
    private final Map<String, Integer> trackCounts = new HashMap<>();

    public WrappedManager(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        load();
    }

    private synchronized void load() {
        totalMinutes = prefs.getLong(KEY_TOTAL_MINUTES, 0);
        totalTracks = prefs.getInt(KEY_TOTAL_TRACKS, 0);
        streakDays = prefs.getInt(KEY_STREAK_DAYS, 1);
        lastActiveDate = prefs.getString(KEY_LAST_DATE, "");

        try {
            String artistsJson = prefs.getString(KEY_TOP_ARTISTS, "{}");
            JSONObject aObj = new JSONObject(artistsJson);
            for (Iterator<String> it = aObj.keys(); it.hasNext(); ) {
                String k = it.next();
                artistCounts.put(k, aObj.getInt(k));
            }
        } catch (Exception ignored) {}

        try {
            String tracksJson = prefs.getString(KEY_TOP_TRACKS, "{}");
            JSONObject tObj = new JSONObject(tracksJson);
            for (Iterator<String> it = tObj.keys(); it.hasNext(); ) {
                String k = it.next();
                trackCounts.put(k, tObj.getInt(k));
            }
        } catch (Exception ignored) {}
    }

    private synchronized void save() {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putLong(KEY_TOTAL_MINUTES, totalMinutes);
        editor.putInt(KEY_TOTAL_TRACKS, totalTracks);
        editor.putInt(KEY_STREAK_DAYS, streakDays);
        editor.putString(KEY_LAST_DATE, lastActiveDate);

        try {
            JSONObject aObj = new JSONObject();
            for (Map.Entry<String, Integer> e : artistCounts.entrySet()) {
                aObj.put(e.getKey(), e.getValue());
            }
            editor.putString(KEY_TOP_ARTISTS, aObj.toString());

            JSONObject tObj = new JSONObject();
            for (Map.Entry<String, Integer> e : trackCounts.entrySet()) {
                tObj.put(e.getKey(), e.getValue());
            }
            editor.putString(KEY_TOP_TRACKS, tObj.toString());
        } catch (Exception ignored) {}

        editor.apply();
    }

    /**
     * Registra un ascolto valido per lo Spotify Wrapped (durata >= 30s).
     */
    public synchronized void recordScrobble(String trackTitle, String artistName, long durationSeconds) {
        totalTracks++;
        totalMinutes += Math.max(1, durationSeconds / 60);

        if (artistName != null && !artistName.isBlank()) {
            artistCounts.put(artistName, artistCounts.getOrDefault(artistName, 0) + 1);
        }
        if (trackTitle != null && !trackTitle.isBlank()) {
            trackCounts.put(trackTitle, trackCounts.getOrDefault(trackTitle, 0) + 1);
        }

        updateDailyStreak();
        save();
    }

    /**
     * Risoluzione Bug Rust Streak:
     * ChronoUnit.DAYS.between(lastDate, today):
     * - se == 1 giorno trascorso -> streakDays++
     * - se > 1 giorno trascorso (periodo di inattività) -> reset a 1 giorno
     * - se == 0 giorni trascorsi (stesso giorno) -> streak invariato
     */
    private void updateDailyStreak() {
        LocalDate today = LocalDate.now();
        if (lastActiveDate == null || lastActiveDate.isBlank()) {
            streakDays = 1;
            lastActiveDate = today.toString();
            return;
        }

        try {
            LocalDate last = LocalDate.parse(lastActiveDate);
            long days = ChronoUnit.DAYS.between(last, today);
            if (days == 1) {
                streakDays++;
                lastActiveDate = today.toString();
            } else if (days > 1) {
                streakDays = 1;
                lastActiveDate = today.toString();
            }
        } catch (Exception e) {
            streakDays = 1;
            lastActiveDate = today.toString();
        }
    }

    public synchronized long getTotalMinutes() {
        return totalMinutes;
    }

    public synchronized int getTotalTracks() {
        return totalTracks;
    }

    public synchronized int getStreakDays() {
        return Math.max(1, streakDays);
    }

    public synchronized List<String> getTopArtists(int limit) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(artistCounts.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<String> res = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            res.add((i + 1) + ". " + list.get(i).getKey() + " (" + list.get(i).getValue() + " ascolti)");
        }
        return res;
    }

    public synchronized List<String> getTopTracks(int limit) {
        List<Map.Entry<String, Integer>> list = new ArrayList<>(trackCounts.entrySet());
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<String> res = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            res.add((i + 1) + ". " + list.get(i).getKey() + " (" + list.get(i).getValue() + " ascolti)");
        }
        return res;
    }
}
