package com.spotlite.models;

public class TrackInfo {
    private String uri = "";
    private String title = "In attesa di riproduzione...";
    private String artist = "Connettiti tramite Spotify Connect o Login";
    private String album = "";
    private long durationMs = 0;
    private long positionMs = 0;
    private boolean wrappedEligible = false;
    private boolean scrobbled = false;
    private String previewUrl = "";
    private String imageUrl = "";

    public TrackInfo() {}

    public TrackInfo(String uri, String title, String artist, String album, long durationMs) {
        this.uri = uri != null ? uri : "";
        this.title = title != null ? title : "";
        this.artist = artist != null ? artist : "";
        this.album = album != null ? album : "";
        this.durationMs = durationMs;
        this.positionMs = 0;
        this.wrappedEligible = false;
        this.scrobbled = false;
        this.previewUrl = "";
    }

    public void updatePosition(long posMs) {
        this.positionMs = posMs;
        // Regola ufficiale Spotify Wrapped:
        // Il brano viene conteggiato se ascoltato per almeno 30 secondi (o il 50% se brano < 60s)
        long threshold = (durationMs > 0 && durationMs < 60_000) ? (durationMs / 2) : 30_000;
        if (this.positionMs >= threshold) {
            this.wrappedEligible = true;
        }
    }

    public String getUri() { return uri; }
    public void setUri(String uri) { this.uri = uri; }

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getArtist() { return artist; }
    public void setArtist(String artist) { this.artist = artist; }

    public String getAlbum() { return album; }
    public void setAlbum(String album) { this.album = album; }

    public long getDurationMs() { return durationMs; }
    public void setDurationMs(long durationMs) { this.durationMs = durationMs; }

    public long getPositionMs() { return positionMs; }
    public void setPositionMs(long positionMs) { this.positionMs = positionMs; }

    public boolean isWrappedEligible() { return wrappedEligible; }
    public void setWrappedEligible(boolean wrappedEligible) { this.wrappedEligible = wrappedEligible; }

    public boolean isScrobbled() { return scrobbled; }
    public void setScrobbled(boolean scrobbled) { this.scrobbled = scrobbled; }

    public String getPreviewUrl() { return previewUrl; }
    public void setPreviewUrl(String previewUrl) { this.previewUrl = previewUrl; }

    public String getImageUrl() { return imageUrl; }
    public void setImageUrl(String imageUrl) { this.imageUrl = imageUrl != null ? imageUrl : ""; }

    public TrackInfo copy() {
        TrackInfo copy = new TrackInfo(this.uri, this.title, this.artist, this.album, this.durationMs);
        copy.positionMs = this.positionMs;
        copy.wrappedEligible = this.wrappedEligible;
        copy.scrobbled = this.scrobbled;
        copy.previewUrl = this.previewUrl;
        copy.imageUrl = this.imageUrl;
        return copy;
    }
}
