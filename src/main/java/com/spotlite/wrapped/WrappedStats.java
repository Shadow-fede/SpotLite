package com.spotlite.wrapped;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class WrappedStats {
    public long totalListeningSeconds = 0;
    public long totalTracksCompleted = 0;
    public long totalTracksSkipped = 0;
    public Map<String, Integer> artistsCount = new LinkedHashMap<>();
    public Map<String, Long> artistsDurationSecs = new LinkedHashMap<>();
    public Map<String, Integer> tracksCount = new LinkedHashMap<>();
    public Map<String, Long> tracksDurationSecs = new LinkedHashMap<>();
    public int streakDays = 0;
    public String lastActiveDate = "";
    public String firstRecordedDate = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE);
    public List<PlayedTrackEntry> recentHistory = new ArrayList<>();

    public WrappedStats() {}
}
