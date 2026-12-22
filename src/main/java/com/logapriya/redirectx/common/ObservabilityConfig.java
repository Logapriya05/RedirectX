package com.logapriya.redirectx.common;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.ClientResourcesBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import org.springframework.http.server.observation.ServerRequestObservationContext;

import io.lettuce.core.tracing.MicrometerTracing;
import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;

/**
 * Tracing wiring (ADR-015). HTTP, Kafka and JDBC spans come from Spring Boot and
 * datasource-micrometer; this class adds Redis spans and keeps traces focused.
 */
@Configuration
public class ObservabilityConfig {

    /**
     * JDBC observations are only recorded inside an existing span (an HTTP request, a Kafka send
     * or receive). Background polling queries (outbox publisher, retention jobs) would otherwise
     * each become a one-span trace and bury the redirect traces. Checks the current span rather
     * than the parent observation, because disabled observations (Spring Security) leave a no-op
     * parent in between.
     */
    @Bean
    ObservationPredicate jdbcOnlyInsideASpan(ObjectProvider<Tracer> tracer) {
        return (name, context) -> {
            if (!name.startsWith("jdbc.")) return true;
            Tracer t = tracer.getIfAvailable();
            return t != null && t.currentSpan() != null;
        };
    }

    /** Prometheus scrapes and health probes every few seconds would drown out real requests. */
    @Bean
    ObservationPredicate noActuatorRequests() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext server
                && server.getCarrier().getRequestURI().startsWith("/actuator"));
    }

    /**
     * Spring Boot 3.5 records Lettuce metrics but not spans. Lettuce's own Micrometer integration
     * turns each Redis command (HGET, EVALSHA, ...) into a child span of the current request.
     * Only when tracing is on, so the default setup does not pay for per-command observations.
     */
    @Bean
    @ConditionalOnProperty(name = "management.tracing.enabled", havingValue = "true")
    ClientResourcesBuilderCustomizer lettuceTracing(ObservationRegistry observations) {
        return builder -> builder.tracing(new MicrometerTracing(observations, "redis"));
    }
}
