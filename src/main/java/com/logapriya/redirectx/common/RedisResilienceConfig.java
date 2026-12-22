package com.logapriya.redirectx.common;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.micrometer.core.instrument.MeterRegistry;

/** The single Redis circuit breaker shared by LinkCache and RateLimiter (ADR-013). */
@Configuration
public class RedisResilienceConfig {

    @Bean
    CircuitBreaker redisCircuitBreaker(AppProperties props, Clock clock, MeterRegistry metrics) {
        var breaker = new CircuitBreaker(props.cache().breakerFailureThreshold(), props.cache().breakerOpenFor(), clock);
        metrics.gauge("redirectx.cache.circuit_open", breaker, b -> b.state() == CircuitBreaker.State.CLOSED ? 0 : 1);
        return breaker;
    }
}
