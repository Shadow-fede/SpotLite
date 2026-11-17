package com.spotlite.wrapped;

public record PlayedTrackEntry(
        String timestamp,
        String title,
        String artist,
        String album,
        long playedSeconds,
        long totalSeconds,
        boolean qualifiedForWrapped
) {}
