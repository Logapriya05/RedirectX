package com.logapriya.redirectx.common;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The client address used for per-IP limits. Uses the socket address only; behind a reverse proxy
 * enable server.forward-headers-strategy so Spring resolves X-Forwarded-For from trusted proxies.
 */
public final class ClientIp {

    private ClientIp() {}

    public static String of(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
