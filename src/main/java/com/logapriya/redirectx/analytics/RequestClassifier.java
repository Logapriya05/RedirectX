package com.logapriya.redirectx.analytics;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;

/** Turns raw request data into privacy-preserving, coarse analytics attributes. */
@Component
public class RequestClassifier {

    private static final Logger log = LoggerFactory.getLogger(RequestClassifier.class);
    private final byte[] secret;

    public RequestClassifier(AppProperties props) {
        String s = props.analytics().visitorHashSecret();
        if (s == null || s.isBlank()) {
            log.warn("VISITOR_HASH_SECRET is not set; using an ephemeral key (unique-visitor counts reset on restart)");
            this.secret = new byte[32];
            new SecureRandom().nextBytes(secret);
        } else {
            this.secret = s.getBytes(StandardCharsets.UTF_8);
        }
    }

    public static String deviceCategory(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return "other";
        String ua = userAgent.toLowerCase(Locale.ROOT);
        if (ua.matches(".*(bot|crawler|spider|slurp|curl|wget|python-requests|httpclient|okhttp|headless).*")) return "bot";
        if (ua.contains("ipad") || ua.contains("tablet") || (ua.contains("android") && !ua.contains("mobile"))) return "tablet";
        if (ua.contains("mobi") || ua.contains("iphone") || ua.contains("android")) return "mobile";
        if (ua.contains("windows") || ua.contains("macintosh") || ua.contains("x11") || ua.contains("linux")) return "desktop";
        return "other";
    }

    /**
     * Host of the Referer header, lowercased, without "www."; null when absent, unparseable or not a
     * plausible DNS name. Only the host is kept (no path or query, which can carry tokens), and
     * URI.getHost() only returns hostname characters, so nothing script-like reaches the DB or the UI.
     */
    public static String referrerDomain(String referer) {
        if (referer == null || referer.isBlank()) return null;
        try {
            String host = URI.create(referer.trim()).getHost();
            if (host == null || host.length() > 253) return null; // DNS limit; also fits VARCHAR(255)
            host = host.toLowerCase(Locale.ROOT);
            return host.startsWith("www.") ? host.substring(4) : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * HMAC-SHA256(secret, date|ip|userAgent), first 32 hex chars. The date in the input rotates the
     * key daily, so the same visitor cannot be linked across days and the raw IP is never stored.
     */
    public String visitorKey(LocalDate day, String ip, String userAgent) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal((day + "|" + ip + "|" + (userAgent == null ? "" : userAgent))
                    .getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
