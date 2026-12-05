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
    // Ascolto effettivo (Wrapped): somma dei normali avanzamenti di posizione, esclusi salti e pause
    private long listenedMs = 0;
    private long lastSamplePos = -1;
    private long lastSampleWall = 0;
    private long startedAtWall = 0;
    private boolean preview = false;

    /** Tolleranza tra avanzamento della posizione e tempo reale (ritardi delle letture di stato). */
    private static final long PROGRESS_SLACK_MS = 2_500;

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

    /**
     * Nuova posizione letta dal player. Conta come ascolto solo l'avanzamento compatibile con il tempo trascorso:
     * un salto in avanti (seek) o indietro non aggiunge secondi, una pausa non fa avanzare la posizione.
     */
    public void updatePosition(long posMs) {
        updatePosition(posMs, System.currentTimeMillis());
    }

    public void updatePosition(long posMs, long nowWall) {
        if (lastSamplePos >= 0) {
            long dPos = posMs - lastSamplePos;
            long dWall = nowWall - lastSampleWall;
            if (dPos > 0 && dPos <= dWall + PROGRESS_SLACK_MS) listenedMs += dPos;
        }
        if (startedAtWall == 0 && posMs > 0) startedAtWall = nowWall - posMs;
        lastSamplePos = posMs;
        lastSampleWall = nowWall;
        this.positionMs = posMs;
        // Regola di Spotify Wrapped: almeno 30 secondi di ascolto (o metà brano se dura meno di un minuto)
        if (!preview && listenedMs >= wrappedThresholdMs()) {
            this.wrappedEligible = true;
        }
    }

    public long wrappedThresholdMs() {
        return (durationMs > 0 && durationMs < 60_000) ? (durationMs / 2) : 30_000;
    }

    /** Millisecondi ascoltati davvero (senza salti né pause). */
    public long getListenedMs() { return listenedMs; }

    /** Ora (epoch ms) in cui è iniziato l'ascolto del brano, 0 se non ancora nota. */
    public long getStartedAtWall() { return startedAtWall; }

    /** Anteprima di 30 secondi riprodotta in locale: non conta per il Wrapped. */
    public boolean isPreview() { return preview; }
    public void setPreview(boolean preview) {
        this.preview = preview;
        if (preview) this.wrappedEligible = false;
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
    /** Posizione impostata da un comando (seek): non conta come ascolto. */
    public void setPositionMs(long positionMs) {
        this.positionMs = positionMs;
        this.lastSamplePos = positionMs;
        this.lastSampleWall = System.currentTimeMillis();
    }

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
        copy.listenedMs = this.listenedMs;
        copy.lastSamplePos = this.lastSamplePos;
        copy.lastSampleWall = this.lastSampleWall;
        copy.startedAtWall = this.startedAtWall;
        copy.preview = this.preview;
        return copy;
    }
}
