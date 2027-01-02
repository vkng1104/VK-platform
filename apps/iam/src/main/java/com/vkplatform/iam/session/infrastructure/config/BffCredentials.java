package com.vkplatform.iam.session.infrastructure.config;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/** Checks the HTTP Basic credentials that prove a request comes from the web server. */
final class BffCredentials {
    private BffCredentials() {
    }

    static boolean present(HttpServletRequest request, SessionProperties properties) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            return false;
        }
        byte[] supplied;
        try {
            supplied = Base64.getDecoder().decode(authorization.substring(6).strip());
        } catch (IllegalArgumentException exception) {
            return false;
        }
        String expected = properties.bffClientId() + ":" + properties.bffClientSecret();
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), supplied);
    }
}
