package com.logapriya.redirectx.auth;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Reads the authenticated user id from the verified JWT. Never from request bodies or params. */
public final class CurrentUser {

    private CurrentUser() {}

    public static long id() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            return Long.parseLong(jwt.getToken().getSubject());
        }
        throw new IllegalStateException("No authenticated user");
    }

    /** For endpoints that work with or without a login (e.g. abuse reports). */
    public static Long idOrNull() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth instanceof JwtAuthenticationToken jwt ? Long.valueOf(jwt.getToken().getSubject()) : null;
    }
}
