package com.logapriya.redirectx.redirect;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.redirect.CircuitBreaker.State;

class CircuitBreakerTest {

    /** Clock the test can move forward. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        public ZoneOffset getZone() { return ZoneOffset.UTC; }
        public Clock withZone(java.time.ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }

    final MutableClock clock = new MutableClock();
    final CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(5), clock);

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            assertThat(breaker.tryAcquire()).isTrue();
            breaker.onFailure();
        }
    }

    @Test
    void opensAfterConsecutiveFailuresAndSuccessResetsTheCount() {
        fail(2);
        assertThat(breaker.tryAcquire()).isTrue();
        breaker.onSuccess();       // resets the streak
        fail(2);
        assertThat(breaker.state()).isEqualTo(State.CLOSED);
        fail(1);
        assertThat(breaker.state()).isEqualTo(State.OPEN);
        assertThat(breaker.tryAcquire()).isFalse();
    }

    @Test
    void halfOpenLetsExactlyOneProbeThroughAndClosesOnSuccess() {
        fail(3);
        clock.now = clock.now.plusSeconds(5);
        assertThat(breaker.tryAcquire()).isTrue();   // the probe
        assertThat(breaker.state()).isEqualTo(State.HALF_OPEN);
        assertThat(breaker.tryAcquire()).isFalse();  // everyone else still skips Redis
        breaker.onSuccess();
        assertThat(breaker.state()).isEqualTo(State.CLOSED);
        assertThat(breaker.tryAcquire()).isTrue();
    }

    @Test
    void failedProbeReopensForAnotherFullWindow() {
        fail(3);
        clock.now = clock.now.plusSeconds(5);
        assertThat(breaker.tryAcquire()).isTrue();
        breaker.onFailure();
        assertThat(breaker.state()).isEqualTo(State.OPEN);
        clock.now = clock.now.plusSeconds(4);
        assertThat(breaker.tryAcquire()).isFalse();
        clock.now = clock.now.plusSeconds(1);
        assertThat(breaker.tryAcquire()).isTrue();
    }

    @Test
    void thresholdZeroDisablesTheBreaker() {
        var off = new CircuitBreaker(0, Duration.ofSeconds(5), clock);
        for (int i = 0; i < 10; i++) {
            assertThat(off.tryAcquire()).isTrue();
            off.onFailure();
        }
        assertThat(off.state()).isEqualTo(State.CLOSED);
    }
}
