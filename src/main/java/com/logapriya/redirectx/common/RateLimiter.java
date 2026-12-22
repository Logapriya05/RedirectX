package com.logapriya.redirectx.common;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Fixed-window rate limiter on Redis: one counter per (bucket, key, window), created with INCR and
 * expired with the window, in a single Lua call so the two steps cannot be split by a crash.
 *
 * <p>Fails OPEN: if Redis is unavailable the request is allowed and counted in
 * {@code redirectx.ratelimit.errors}. Availability of redirects matters more than limiting during
 * a cache outage. A limit of 0 disables that bucket. It shares the Redis {@link CircuitBreaker}
 * with the cache: while the circuit is open the check is skipped (allowed) without touching Redis,
 * so a redirect never waits out the Redis timeout twice.
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);
    private static final DefaultRedisScript<List> INCR_WINDOW = new DefaultRedisScript<>("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return {n, redis.call('PTTL', KEYS[1])}
            """, List.class);

    public record Decision(boolean allowed, long retryAfterSeconds) {}

    private final StringRedisTemplate redis;
    private final MeterRegistry metrics;
    private final CircuitBreaker breaker;

    public RateLimiter(StringRedisTemplate redis, MeterRegistry metrics, CircuitBreaker breaker) {
        this.redis = redis;
        this.metrics = metrics;
        this.breaker = breaker;
    }

    public Decision check(String bucket, String key, int limit, Duration window) {
        if (limit <= 0) return new Decision(true, 0);
        long windowIndex = System.currentTimeMillis() / window.toMillis();
        String redisKey = "rl:" + bucket + ":" + key + ":" + windowIndex;
        if (!breaker.tryAcquire()) { // Redis known to be down: fail open immediately
            metrics.counter("redirectx.ratelimit.errors", "bucket", bucket).increment();
            return new Decision(true, 0);
        }
        List<?> res;
        try {
            res = redis.execute(INCR_WINDOW, List.of(redisKey), String.valueOf(window.toMillis()));
            breaker.onSuccess();
        } catch (Exception e) {
            breaker.onFailure();
            metrics.counter("redirectx.ratelimit.errors", "bucket", bucket).increment();
            log.debug("Rate limiter unavailable, allowing request: {}", e.toString());
            return new Decision(true, 0);
        }
        long count = ((Number) res.get(0)).longValue();
        long pttl = ((Number) res.get(1)).longValue();
        if (count > limit) {
            metrics.counter("redirectx.ratelimit.rejected", "bucket", bucket).increment();
            return new Decision(false, Math.max(1, (pttl + 999) / 1000));
        }
        return new Decision(true, 0);
    }

    /** Throws 429 (with Retry-After) when the limit is exceeded. */
    public void enforce(String bucket, String key, int limit, Duration window) {
        Decision d = check(bucket, key, limit, window);
        if (!d.allowed()) throw new RateLimitedException(d.retryAfterSeconds());
    }
}
