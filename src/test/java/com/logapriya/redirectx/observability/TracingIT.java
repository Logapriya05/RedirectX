package com.logapriya.redirectx.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import com.logapriya.redirectx.support.IntegrationTestBase;

import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.data.SpanData;

/**
 * With tracing on, one cold redirect is ONE trace: the HTTP server span with the Redis lookup and
 * the PostgreSQL query as children. Spans go to an in-memory exporter instead of Jaeger.
 */
@AutoConfigureObservability
@TestPropertySource(properties = {
        "management.tracing.enabled=true",
        "management.tracing.sampling.probability=1.0",
        "jdbc.datasource-proxy.enabled=true",
        "management.otlp.tracing.endpoint=http://localhost:1/unused"
})
@Import(TracingIT.Exporter.class)
class TracingIT extends IntegrationTestBase {

    @TestConfiguration
    static class Exporter {
        @Bean
        InMemorySpanExporter inMemorySpanExporter() {
            return InMemorySpanExporter.create();
        }
    }

    @Autowired InMemorySpanExporter spans;

    @BeforeEach
    void reset() {
        spans.reset();
    }

    @Test
    void coldRedirectIsOneTraceWithRedisAndPostgresChildren() throws Exception {
        String t = registerAndGetToken("trace@x.com");
        createLink(t, "{\"destinationUrl\":\"https://example.com\",\"customAlias\":\"trace1\"}");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb(); // force a cache miss
        spans.reset();

        mvc.perform(get("/r/trace1")).andExpect(status().isFound());

        SpanData server = Await.serverSpan(spans, "/r/{code}");
        List<SpanData> sameTrace = spans.getFinishedSpanItems().stream()
                .filter(s -> s.getTraceId().equals(server.getTraceId())).toList();
        Set<String> names = sameTrace.stream().map(SpanData::getName).collect(Collectors.toSet());

        assertThat(names).as("span names in the redirect trace").anyMatch(n -> n.equalsIgnoreCase("hget"));
        assertThat(names).anyMatch(n -> n.equals("query"));
        // No security filter spans (disabled to keep traces readable)
        assertThat(names).noneMatch(n -> n.startsWith("security"));
        // Every JDBC span has a parent: background queries don't become stray one-span traces
        assertThat(spans.getFinishedSpanItems()).filteredOn(s -> s.getName().equals("query"))
                .allMatch(s -> s.getParentSpanContext().isValid());
    }

    @Test
    void actuatorRequestsAreNotTraced() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/r/missing1")).andExpect(status().isNotFound());
        Await.serverSpan(spans, "/r/{code}"); // a later request has been exported
        assertThat(spans.getFinishedSpanItems()).noneMatch(s -> s.getName().contains("actuator"));
    }

    /** The server span finishes after the response is written; wait briefly for it. */
    static final class Await {
        static SpanData serverSpan(InMemorySpanExporter spans, String route) throws InterruptedException {
            for (int i = 0; i < 150; i++) { // up to 15 s: the batch span processor exports every few seconds
                for (SpanData s : spans.getFinishedSpanItems()) {
                    if (s.getName().contains(route)) return s;
                }
                Thread.sleep(100);
            }
            throw new AssertionError("no server span for " + route + "; got "
                    + spans.getFinishedSpanItems().stream().map(SpanData::getName).toList());
        }
    }
}
