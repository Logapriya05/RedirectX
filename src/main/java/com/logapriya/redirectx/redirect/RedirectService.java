package com.logapriya.redirectx.redirect;

import java.time.Clock;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;

import org.springframework.stereotype.Service;

import com.logapriya.redirectx.link.LinkRepository;
import com.logapriya.redirectx.link.LinkStatus;
import com.logapriya.redirectx.link.UrlPolicy;

/**
 * Resolves a short code. Order: validate format -> Redis -> PostgreSQL on miss/error -> status and
 * expiry check. Expiry is checked on every request, even on a cache hit, so a cached entry can
 * never redirect after expires_at.
 *
 * <p>Cache-miss coalescing: when many requests miss on the same code at once (a link going viral right
 * after creation, or right after its cache entry expired), only the first one queries PostgreSQL and
 * the others wait for that result. This is per instance; with N instances at most N loads run per code.
 */
@Service
public class RedirectService {

    public enum Result { REDIRECT, NOT_FOUND, GONE_DISABLED, GONE_EXPIRED, MALFORMED }

    public record Resolution(Result result, CachedLink link) {}

    private final LinkCache cache;
    private final LinkRepository links;
    private final Clock clock;
    private final ConcurrentHashMap<String, CompletableFuture<CachedLink>> inFlight = new ConcurrentHashMap<>();

    public RedirectService(LinkCache cache, LinkRepository links, Clock clock) {
        this.cache = cache;
        this.links = links;
        this.clock = clock;
    }

    public Resolution resolve(String code) {
        if (code == null || !UrlPolicy.CODE_PATTERN.matcher(code).matches()) {
            return new Resolution(Result.MALFORMED, null);
        }
        LinkCache.Lookup lookup = cache.get(code);
        CachedLink link = lookup.value();
        if (lookup.outcome() != LinkCache.Outcome.HIT) {
            link = loadOnce(code);
            if (link == null) return new Resolution(Result.NOT_FOUND, null);
            if (lookup.outcome() == LinkCache.Outcome.MISS) {
                cache.populate(code, link); // skip when Redis just failed: don't pile on a sick dependency
            }
        }
        return new Resolution(decide(link, clock.instant()), link);
    }

    /** One DB load per code at a time; concurrent callers share it. A failed load fails all waiters (each gets the 503). */
    private CachedLink loadOnce(String code) {
        var mine = new CompletableFuture<CachedLink>();
        var existing = inFlight.putIfAbsent(code, mine);
        if (existing != null) return join(existing);
        try {
            mine.complete(links.findByShortCode(code).map(CachedLink::of).orElse(null));
        } catch (RuntimeException e) {
            mine.completeExceptionally(e);
        } finally {
            inFlight.remove(code, mine);
        }
        return join(mine);
    }

    private static CachedLink join(CompletableFuture<CachedLink> f) {
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) throw re;
            throw new IllegalStateException(e.getCause());
        }
    }

    static Result decide(CachedLink link, Instant now) {
        if (link.status() == LinkStatus.DELETED) return Result.NOT_FOUND;
        if (link.status() == LinkStatus.DISABLED) return Result.GONE_DISABLED;
        if (link.expiresAt() != null && !link.expiresAt().isAfter(now)) return Result.GONE_EXPIRED;
        return Result.REDIRECT;
    }
}
