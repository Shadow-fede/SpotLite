package com.spotlite.wrapped;

import com.spotlite.config.AppConfig;
import com.spotlite.models.TrackInfo;
import com.spotlite.util.JsonHelper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

public class WrappedTracker {
    public record LeaderEntry(String name, int count, long durationSecs) {}

    private final WrappedStats stats;
    private long sessionListeningSeconds = 0;
    private long sessionTracksCompleted = 0;
    private final Path savePath;

    public WrappedTracker() {
        this.savePath = AppConfig.getAppDir().resolve("wrapped_stats.json");
        this.stats = loadStats();
    }

    private WrappedStats loadStats() {
        if (Files.exists(savePath)) {
            try {
                String content = Files.readString(savePath, StandardCharsets.UTF_8);
                JsonHelper.JsonObject json = JsonHelper.parseObject(content);
                if (json != null) {
                    WrappedStats s = new WrappedStats();
                    s.totalListeningSeconds = json.getLong("total_listening_seconds", 0);
                    s.totalTracksCompleted = json.getLong("total_tracks_completed", 0);
                    s.totalTracksSkipped = json.getLong("total_tracks_skipped", 0);
                    s.streakDays = json.getInt("streak_days", 0);
                    s.lastActiveDate = json.getString("last_active_date", "");
                    s.firstRecordedDate = json.getString("first_recorded_date", LocalDate.now().toString());

                    JsonHelper.JsonObject artistsObj = json.getObject("artists_count");
                    if (artistsObj != null) {
                        for (Map.Entry<String, Object> e : artistsObj.getMap().entrySet()) {
                            if (e.getValue() instanceof Number n) s.artistsCount.put(e.getKey(), n.intValue());
                        }
                    }

                    JsonHelper.JsonObject artistsDurObj = json.getObject("artists_duration_secs");
                    if (artistsDurObj != null) {
                        for (Map.Entry<String, Object> e : artistsDurObj.getMap().entrySet()) {
                            if (e.getValue() instanceof Number n) s.artistsDurationSecs.put(e.getKey(), n.longValue());
                        }
                    }

                    JsonHelper.JsonObject tracksObj = json.getObject("tracks_count");
                    if (tracksObj != null) {
                        for (Map.Entry<String, Object> e : tracksObj.getMap().entrySet()) {
                            if (e.getValue() instanceof Number n) s.tracksCount.put(e.getKey(), n.intValue());
                        }
                    }

                    JsonHelper.JsonObject tracksDurObj = json.getObject("tracks_duration_secs");
                    if (tracksDurObj != null) {
                        for (Map.Entry<String, Object> e : tracksDurObj.getMap().entrySet()) {
                            if (e.getValue() instanceof Number n) s.tracksDurationSecs.put(e.getKey(), n.longValue());
                        }
                    }

                    JsonHelper.JsonArray histArr = json.getArray("recent_history");
                    if (histArr != null) {
                        for (Object o : histArr) {
                            if (o instanceof JsonHelper.JsonObject item) {
                                s.recentHistory.add(new PlayedTrackEntry(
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

                    return s;
                }
            } catch (Exception e) {
                System.err.println("Impossibile caricare wrapped_stats.json: " + e.getMessage());
            }
        }
        return new WrappedStats();
    }

    public synchronized void save() {
        try {
            Files.createDirectories(savePath.getParent());
            JsonHelper.JsonObject json = new JsonHelper.JsonObject();
            json.put("total_listening_seconds", stats.totalListeningSeconds);
            json.put("total_tracks_completed", stats.totalTracksCompleted);
            json.put("total_tracks_skipped", stats.totalTracksSkipped);
            json.put("streak_days", stats.streakDays);
            json.put("last_active_date", stats.lastActiveDate);
            json.put("first_recorded_date", stats.firstRecordedDate);

            JsonHelper.JsonObject ac = new JsonHelper.JsonObject();
            stats.artistsCount.forEach(ac::put);
            json.put("artists_count", ac);

            JsonHelper.JsonObject ad = new JsonHelper.JsonObject();
            stats.artistsDurationSecs.forEach(ad::put);
            json.put("artists_duration_secs", ad);

            JsonHelper.JsonObject tc = new JsonHelper.JsonObject();
            stats.tracksCount.forEach(tc::put);
            json.put("tracks_count", tc);

            JsonHelper.JsonObject td = new JsonHelper.JsonObject();
            stats.tracksDurationSecs.forEach(td::put);
            json.put("tracks_duration_secs", td);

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

    public synchronized void recordTrack(TrackInfo track, long playedMs) {
        if (track == null || track.getTitle().isEmpty() || track.getArtist().isEmpty()) {
            return;
        }

        long playedSecs = playedMs / 1000;
        long totalSecs = track.getDurationMs() / 1000;

        // Regola ufficiale Spotify Wrapped:
        // Ascolto >= 30 secondi (o >= 50% per brani < 60 secondi)
        long thresholdMs = (track.getDurationMs() > 0 && track.getDurationMs() < 60_000)
                ? (track.getDurationMs() / 2)
                : 30_000;

        boolean qualified = playedMs >= thresholdMs;
        LocalDate todayDate = LocalDate.now();
        String today = todayDate.format(DateTimeFormatter.ISO_LOCAL_DATE);

        if (qualified) {
            stats.totalTracksCompleted++;
            sessionTracksCompleted++;
            stats.totalListeningSeconds += playedSecs;
            sessionListeningSeconds += playedSecs;

            // Statistiche Artista
            stats.artistsCount.merge(track.getArtist(), 1, Integer::sum);
            stats.artistsDurationSecs.merge(track.getArtist(), playedSecs, Long::sum);

            // Statistiche Brano
            String trackKey = track.getArtist() + " - " + track.getTitle();
            stats.tracksCount.merge(trackKey, 1, Integer::sum);
            stats.tracksDurationSecs.merge(trackKey, playedSecs, Long::sum);

            // Calcolo corretto dello streak giornaliero (bug corretto rispetto al codice Rust originale!)
            if (stats.lastActiveDate == null || stats.lastActiveDate.isEmpty()) {
                stats.streakDays = 1;
                stats.lastActiveDate = today;
            } else if (!stats.lastActiveDate.equals(today)) {
                try {
                    LocalDate lastDate = LocalDate.parse(stats.lastActiveDate, DateTimeFormatter.ISO_LOCAL_DATE);
                    long daysDiff = ChronoUnit.DAYS.between(lastDate, todayDate);
                    if (daysDiff == 1) {
                        stats.streakDays++;
                    } else if (daysDiff > 1) {
                        // Se sono passati più giorni consecutivi senza attività, reimposta a 1
                        stats.streakDays = 1;
                    }
                } catch (Exception e) {
                    stats.streakDays = 1;
                }
                stats.lastActiveDate = today;
            }
        } else {
            stats.totalTracksSkipped++;
        }

        // Aggiungi alla cronologia recente (mantenendo massimo 50 voci)
        PlayedTrackEntry entry = new PlayedTrackEntry(
                LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                track.getTitle(),
                track.getArtist(),
                track.getAlbum(),
                playedSecs,
                totalSecs,
                qualified
        );

        stats.recentHistory.add(0, entry);
        if (stats.recentHistory.size() > 50) {
            stats.recentHistory.subList(50, stats.recentHistory.size()).clear();
        }

        save();
    }

    public synchronized List<LeaderEntry> topArtists(int limit) {
        List<LeaderEntry> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : stats.artistsCount.entrySet()) {
            long dur = stats.artistsDurationSecs.getOrDefault(e.getKey(), 0L);
            list.add(new LeaderEntry(e.getKey(), e.getValue(), dur));
        }
        list.sort((a, b) -> {
            int cmp = Integer.compare(b.count(), a.count());
            return (cmp != 0) ? cmp : Long.compare(b.durationSecs(), a.durationSecs());
        });
        if (list.size() > limit) return new ArrayList<>(list.subList(0, limit));
        return list;
    }

    public synchronized List<LeaderEntry> topTracks(int limit) {
        List<LeaderEntry> list = new ArrayList<>();
        for (Map.Entry<String, Integer> e : stats.tracksCount.entrySet()) {
            long dur = stats.tracksDurationSecs.getOrDefault(e.getKey(), 0L);
            list.add(new LeaderEntry(e.getKey(), e.getValue(), dur));
        }
        list.sort((a, b) -> {
            int cmp = Integer.compare(b.count(), a.count());
            return (cmp != 0) ? cmp : Long.compare(b.durationSecs(), a.durationSecs());
        });
        if (list.size() > limit) return new ArrayList<>(list.subList(0, limit));
        return list;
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
