package com.spotlite.models;

public record SpotifyDevice(
        String id,
        String name,
        String type,
        boolean isActive,
        boolean isRestricted,
        int volumePercent
) {}
