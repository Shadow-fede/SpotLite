package com.spotlite.models;

/**
 * Risultato di un'operazione di riproduzione (play/pause/playlist).
 */
public record PlayResult(
        boolean success,
        String message,
        boolean noDevice,
        int statusCode
) {
    public static PlayResult ok(String message) {
        return new PlayResult(true, message, false, 200);
    }

    public static PlayResult error(String message, int statusCode) {
        return new PlayResult(false, message, false, statusCode);
    }

    public static PlayResult noDevice(String message) {
        return new PlayResult(false, message, true, 404);
    }
}
