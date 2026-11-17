package com.spotlite.models;

public enum PlaybackState {
    STOPPED("⏹ STOPPED"),
    PLAYING("▶ PLAYING"),
    PAUSED("⏸ PAUSED"),
    LOADING("⏳ LOADING");

    private final String label;

    PlaybackState(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }
}
