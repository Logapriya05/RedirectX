package com.logapriya.redirectx.redirect;

import java.time.Instant;

import com.logapriya.redirectx.link.Link;
import com.logapriya.redirectx.link.LinkStatus;

/** What the redirect path needs about a link. Stored in Redis as JSON; status and expiry are always re-checked. */
public record CachedLink(long linkId, String destination, LinkStatus status, Instant expiresAt, long version) {

    public static CachedLink of(Link l) {
        return new CachedLink(l.getId(), l.getDestinationUrl(), l.getStatus(), l.getExpiresAt(), l.getVersion());
    }
}
