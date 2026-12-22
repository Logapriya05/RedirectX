package com.logapriya.redirectx.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class RateLimiterTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final CircuitBreaker breaker = new CircuitBreaker(3, Duration.ofSeconds(5), java.time.Clock.systemUTC());
    private final RateLimiter limiter = new RateLimiter(redis, metrics, breaker);

    @Test
    @SuppressWarnings("unchecked")
    void failsOpenWhenRedisIsDown() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        assertThat(limiter.check("redirect", "1.2.3.4", 10, Duration.ofMinutes(1)).allowed()).isTrue();
        assertThat(metrics.counter("redirectx.ratelimit.errors", "bucket", "redirect").count()).isEqualTo(1);
    }

    @Test
    void zeroLimitDisablesTheBucket() {
        assertThat(limiter.check("redirect", "1.2.3.4", 0, Duration.ofMinutes(1)).allowed()).isTrue();
        verifyNoInteractions(redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void openCircuitSkipsRedisEntirely() {
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new RedisConnectionFailureException("down"));
        for (int i = 0; i < 10; i++) {
            assertThat(limiter.check("redirect", "1.2.3.4", 10, Duration.ofMinutes(1)).allowed()).isTrue();
        }
        // 3 failures open the shared breaker; the other 7 checks never touch Redis
        verify(redis, times(3)).execute(any(RedisScript.class), anyList(), any(Object[].class));
        assertThat(breaker.state()).isEqualTo(CircuitBreaker.State.OPEN);
    }
}
