package com.spotlite.util;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

public class PkceHelper {

    public static final String[] SPOTIFY_OAUTH_SCOPES = {
            "streaming",
            "user-read-playback-state",
            "user-modify-playback-state",
            "user-read-currently-playing",
            "app-remote-control",
            "playlist-read-private",
            "playlist-read-collaborative",
            "playlist-modify-public",
            "playlist-modify-private",
            "user-library-read",
            "user-library-modify",
            "user-read-email",
            "user-read-private",
            "user-top-read",
            "user-read-recently-played",
            "user-read-playback-position",
            "user-follow-read",
            "user-follow-modify"
    };

    public record PkcePair(String verifier, String challenge) {}

    /**
     * Generates a cryptographically secure PKCE pair (RFC 7636 compliant).
     * Verifier is 64 secure random bytes Base64-URL-encoded without padding.
     * Challenge is SHA-256 hash of the verifier, Base64-URL-encoded without padding.
     */
    public static PkcePair generatePkcePair() {
        SecureRandom random = new SecureRandom();
        byte[] bytes = new byte[64];
        random.nextBytes(bytes);

        String verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(verifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            return new PkcePair(verifier, challenge);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 non disponibile nella JVM", e);
        }
    }

    public static String buildAuthUrl(String clientId, String redirectUri, String codeChallenge) {
        String scopesJoined = String.join(" ", SPOTIFY_OAUTH_SCOPES);
        String encodedScopes = urlEncode(scopesJoined);
        String encodedRedirect = urlEncode(redirectUri);

        return "https://accounts.spotify.com/authorize?"
                + "client_id=" + clientId
                + "&response_type=code"
                + "&redirect_uri=" + encodedRedirect
                + "&code_challenge_method=S256"
                + "&code_challenge=" + codeChallenge
                + "&scope=" + encodedScopes;
    }

    public static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /**
     * Extracts the OAuth 'code' query parameter from either a full URL,
     * query string, or returns the raw input if it is already just the code.
     */
    public static String extractCodeFromInput(String input) {
        if (input == null) return "";
        String trimmed = input.trim();

        try {
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://") || trimmed.startsWith("/")) {
                URI uri = URI.create(trimmed.startsWith("/") ? "http://dummy" + trimmed : trimmed);
                String query = uri.getQuery();
                if (query != null) {
                    for (String param : query.split("&")) {
                        String[] pair = param.split("=", 2);
                        if (pair.length == 2 && "code".equalsIgnoreCase(pair[0])) {
                            return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
                        }
                    }
                }
            }
        } catch (Exception ignored) {}

        if (trimmed.contains("code=")) {
            int pos = trimmed.indexOf("code=");
            String sub = trimmed.substring(pos + 5);
            int amp = sub.indexOf('&');
            if (amp != -1) sub = sub.substring(0, amp);
            return URLDecoder.decode(sub, StandardCharsets.UTF_8);
        }

        return trimmed;
    }
}
