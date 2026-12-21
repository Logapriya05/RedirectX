package com.logapriya.redirectx.redirect;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.link.LinkStatus;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * Redis cache-aside for code -> link state. PostgreSQL remains the source of truth.
 *
 * <p>Each entry is a hash {ver, data}. Writes go through a Lua compare-and-set that refuses to
 * replace a newer version with an older one. This closes the classic race where a reader loads
 * ACTIVE from the DB, the owner disables the link (cache updated to DISABLED, version+1), and the
 * slow reader then writes its stale ACTIVE copy back: the script rejects it.
 *
 * <p>Every Redis call is bounded by the client timeout (200 ms by default) and failures degrade
 * to a database lookup instead of failing the redirect. A {@link CircuitBreaker} stops calling
 * Redis after repeated failures, so during an outage redirects skip the timeout entirely.
 */
@Component
public class LinkCache {

    private static final Logger log = LoggerFactory.getLogger(LinkCache.class);
    static final String KEY_PREFIX = "link:v1:";

    private static final DefaultRedisScript<Long> PUT_IF_NEWER = new DefaultRedisScript<>("""
            local cur = redis.call('HGET', KEYS[1], 'ver')
            if cur and tonumber(cur) > tonumber(ARGV[1]) then return 0 end
            redis.call('HSET', KEYS[1], 'ver', ARGV[1], 'data', ARGV[2])
            redis.call('PEXPIRE', KEYS[1], ARGV[3])
            return 1
            """, Long.class);

    public enum Outcome { HIT, MISS, ERROR }

    public record Lookup(Outcome outcome, CachedLink value) {}

    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;
    private final Duration maxTtl;
    private final Counter hits, misses, errors, skipped;
    private final CircuitBreaker breaker;
    /** Invalidations that failed while Redis was unreachable; retried until they succeed. */
    private final Map<String, CachedLink> pendingWrites = new ConcurrentHashMap<>();

    public LinkCache(StringRedisTemplate redis, ObjectMapper mapper, AppProperties props, MeterRegistry metrics,
                     Clock clock) {
        this.redis = redis;
        this.mapper = mapper;
        this.maxTtl = props.cache().maxTtl();
        this.hits = metrics.counter("redirectx.cache.requests", "result", "hit");
        this.misses = metrics.counter("redirectx.cache.requests", "result", "miss");
        this.errors = metrics.counter("redirectx.cache.requests", "result", "error");
        this.skipped = metrics.counter("redirectx.cache.requests", "result", "skipped");
        this.breaker = new CircuitBreaker(props.cache().breakerFailureThreshold(), props.cache().breakerOpenFor(), clock);
        metrics.gauge("redirectx.cache.circuit_open", breaker, b -> b.state() == CircuitBreaker.State.CLOSED ? 0 : 1);
        metrics.gaugeMapSize("redirectx.cache.pending_invalidations", List.of(), pendingWrites);
    }

    static String key(String code) { return KEY_PREFIX + code; }

    public Lookup get(String code) {
        if (!breaker.tryAcquire()) {
            skipped.increment();
            return new Lookup(Outcome.ERROR, null);
        }
        Object data;
        try {
            data = redis.opsForHash().get(key(code), "data");
            breaker.onSuccess();
        } catch (Exception e) {
            breaker.onFailure();
            errors.increment();
            log.warn("Redis lookup failed, falling back to PostgreSQL: {}", e.toString());
            return new Lookup(Outcome.ERROR, null);
        }
        try {
            if (data == null) {
                misses.increment();
                return new Lookup(Outcome.MISS, null);
            }
            hits.increment();
            return new Lookup(Outcome.HIT, mapper.readValue(data.toString(), CachedLink.class));
        } catch (Exception e) { // unreadable entry: treat as a miss so it gets rewritten
            log.warn("Unreadable cache entry for {}: {}", code, e.toString());
            misses.increment();
            return new Lookup(Outcome.MISS, null);
        }
    }

    /** Read-path population. TTL never outlives the link's own expiry. Failures are ignored. */
    public void populate(String code, CachedLink link) {
        ttlFor(link).ifPresent(ttl -> {
            try {
                write(code, link, ttl);
            } catch (Exception e) {
                log.debug("Cache populate skipped: {}", e.toString());
            }
        });
    }

    /**
     * Write-path update after a committed edit/disable/delete. Writes the new state (a tombstone
     * for disabled/deleted links) rather than deleting, so the version guard keeps working.
     */
    public void publishState(String code, CachedLink link) {
        try {
            write(code, link, maxTtl);
            pendingWrites.remove(code, link);
        } catch (Exception e) {
            log.warn("Cache update for {} failed; queued for retry: {}", code, e.toString());
            pendingWrites.merge(code, link, (old, neu) -> neu.version() >= old.version() ? neu : old);
        }
    }

    @Scheduled(fixedDelay = 2000)
    void retryPending() {
        pendingWrites.forEach((code, link) -> {
            try {
                write(code, link, maxTtl);
                pendingWrites.remove(code, link);
            } catch (Exception e) {
                // still down; keep it queued
            }
        });
    }

    int pendingCount() { return pendingWrites.size(); }

    /** Throws if Redis fails or the circuit is open; callers decide whether to queue a retry. */
    private void write(String code, CachedLink link, Duration ttl) throws Exception {
        String json = mapper.writeValueAsString(link);
        if (!breaker.tryAcquire()) throw new IllegalStateException("Redis circuit open");
        try {
            redis.execute(PUT_IF_NEWER, List.of(key(code)),
                    String.valueOf(link.version()), json, String.valueOf(ttl.toMillis()));
            breaker.onSuccess();
        } catch (RuntimeException e) {
            breaker.onFailure();
            throw e;
        }
    }

    CircuitBreaker.State circuitState() { return breaker.state(); }

    Optional<Duration> ttlFor(CachedLink link) {
        Duration ttl = maxTtl;
        if (link.status() == LinkStatus.ACTIVE && link.expiresAt() != null) {
            Duration untilExpiry = Duration.between(Instant.now(), link.expiresAt());
            if (untilExpiry.isNegative() || untilExpiry.isZero()) return Optional.empty();
            if (untilExpiry.compareTo(ttl) < 0) ttl = untilExpiry;
        }
        return Optional.of(ttl);
    }
}
