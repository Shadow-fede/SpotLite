package com.spotlite.models;

public record SearchResultItem(
        String uri,
        String title,
        String artist,
        String album,
        long durationMs,
        String previewUrl,
        String imageUrl
) {
    public SearchResultItem(String uri, String title, String artist, String album, long durationMs, String previewUrl) {
        this(uri, title, artist, album, durationMs, previewUrl, "");
    }

    public SearchResultItem(String uri, String title, String artist, String album, long durationMs) {
        this(uri, title, artist, album, durationMs, "", "");
    }
}
