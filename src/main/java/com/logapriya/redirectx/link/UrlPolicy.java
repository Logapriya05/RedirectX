package com.logapriya.redirectx.link;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.common.AppProperties;

/** Destination-URL and alias rules. Only absolute http/https URLs are accepted. */
@Component
public class UrlPolicy {

    public static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    private static final Pattern ALIAS_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{3,32}$");
    private static final Set<String> RESERVED = Set.of(
            "api", "r", "admin", "login", "logout", "register", "signup", "dashboard", "actuator",
            "health", "metrics", "static", "assets", "help", "about", "settings", "abuse", "report");
    static final int MAX_URL_LENGTH = 2048;

    private final String ownHost;

    public UrlPolicy(AppProperties props) {
        this.ownHost = URI.create(props.publicBaseUrl()).getHost();
    }

    public String validateDestination(String raw) {
        if (raw == null || raw.isBlank()) throw ApiException.badRequest("invalid_url", "Destination URL is required");
        String url = raw.trim();
        if (url.length() > MAX_URL_LENGTH) throw ApiException.badRequest("invalid_url", "Destination URL is too long");
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw ApiException.badRequest("invalid_url", "Destination URL is not a valid URI");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        // Blocks javascript:, data:, file:, ftp: etc.
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw ApiException.badRequest("unsafe_url", "Only http and https destinations are allowed");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw ApiException.badRequest("invalid_url", "Destination URL must include a host");
        }
        // https://google.com@evil.example looks like google but goes to evil.example
        if (uri.getRawUserInfo() != null) {
            throw ApiException.badRequest("unsafe_url", "Credentials in URLs are not allowed");
        }
        if (uri.getHost().equalsIgnoreCase(ownHost)) {
            throw ApiException.badRequest("unsafe_url", "Short links cannot point to this service (redirect loop)");
        }
        return url;
    }

    public String validateAlias(String alias) {
        if (!ALIAS_PATTERN.matcher(alias).matches()) {
            throw ApiException.badRequest("invalid_alias", "Alias must be 3-32 characters: letters, digits, '-' or '_'");
        }
        if (RESERVED.contains(alias.toLowerCase(Locale.ROOT))) {
            throw ApiException.badRequest("reserved_alias", "This alias is reserved");
        }
        return alias;
    }
}
