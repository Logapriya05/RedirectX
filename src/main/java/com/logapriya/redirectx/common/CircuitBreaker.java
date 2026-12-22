package com.logapriya.redirectx.common;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Minimal circuit breaker for Redis (hand-rolled to avoid a new dependency). ONE instance is
 * shared by every Redis caller on the redirect path (cache and rate limiter, see
 * {@link RedisResilienceConfig}): they talk to the same server, so they should agree on whether
 * it is down.
 *
 * <ul>
 *   <li>CLOSED: calls go through. {@code threshold} consecutive failures open the circuit.</li>
 *   <li>OPEN: calls are skipped (callers go straight to PostgreSQL) for {@code openFor}.</li>
 *   <li>HALF_OPEN: after {@code openFor}, exactly one caller is let through as a probe.
 *       Success closes the circuit; failure opens it again for another {@code openFor}.</li>
 * </ul>
 *
 * Why: with Redis down, every Redis call otherwise waits out the 200 ms client timeout. With the
 * circuit open, redirects pay only the database lookup. Thread-safe via synchronized; the critical
 * sections are a few field reads and writes, far cheaper than the network calls they guard.
 */
public class CircuitBreaker {

    public enum State { CLOSED, OPEN, HALF_OPEN }

    private final int threshold;
    private final Duration openFor;
    private final Clock clock;

    private State state = State.CLOSED;
    private int consecutiveFailures;
    private Instant openedAt;
    private boolean probeInFlight;

    public CircuitBreaker(int threshold, Duration openFor, Clock clock) {
        this.threshold = threshold;
        this.openFor = openFor;
        this.clock = clock;
    }

    /** @return true if the caller may try Redis now. Every true must be followed by onSuccess or onFailure. */
    public synchronized boolean tryAcquire() {
        if (threshold <= 0) return true; // disabled
        switch (state) {
            case CLOSED:
                return true;
            case OPEN:
                if (clock.instant().isBefore(openedAt.plus(openFor))) return false;
                state = State.HALF_OPEN;
                probeInFlight = true;
                return true;
            default: // HALF_OPEN: only one probe at a time
                if (probeInFlight) return false;
                probeInFlight = true;
                return true;
        }
    }

    public synchronized void onSuccess() {
        consecutiveFailures = 0;
        probeInFlight = false;
        state = State.CLOSED;
    }

    public synchronized void onFailure() {
        probeInFlight = false;
        if (threshold <= 0) return;
        if (state == State.HALF_OPEN || ++consecutiveFailures >= threshold) {
            state = State.OPEN;
            openedAt = clock.instant();
        }
    }

    public synchronized State state() {
        return state;
    }
}
