package com.spotlite.api;

public class SpotifyApiException extends Exception {
    private final int statusCode;
    private final String errorReason;
    private final long retryAfterSeconds;

    public SpotifyApiException(int statusCode, String message) {
        this(statusCode, message, "", 0);
    }

    public SpotifyApiException(int statusCode, String message, String errorReason, long retryAfterSeconds) {
        super(formatMessage(statusCode, message, errorReason, retryAfterSeconds));
        this.statusCode = statusCode;
        this.errorReason = errorReason != null ? errorReason : "";
        this.retryAfterSeconds = retryAfterSeconds;
    }

    private static String formatMessage(int statusCode, String message, String reason, long retrySecs) {
        StringBuilder sb = new StringBuilder();
        sb.append("Spotify API Error (HTTP ").append(statusCode).append("): ").append(message);
        if (reason != null && !reason.isBlank()) {
            sb.append(" [Reason: ").append(reason).append("]");
        }
        if (retrySecs > 0) {
            sb.append(" [Retry-After: ").append(retrySecs).append("s]");
        }
        return sb.toString();
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getErrorReason() {
        return errorReason;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }

    public boolean isTokenExpired() {
        return statusCode == 401;
    }

    public boolean isInvalidGrant() {
        return statusCode == 400 && "invalid_grant".equalsIgnoreCase(errorReason);
    }

    public boolean isRateLimited() {
        return statusCode == 429;
    }
}
