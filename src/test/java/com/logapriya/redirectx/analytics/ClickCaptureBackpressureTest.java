package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.logapriya.redirectx.common.AppProperties;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** The capture queue is the bulkhead between redirects and analytics: when full it sheds, it never blocks. */
class ClickCaptureBackpressureTest {

    @Test
    void fullQueueDropsAndCountsInsteadOfBlockingTheRedirect() {
        var props = new AppProperties(null, null, null, null, null,
                new AppProperties.Analytics("local", "t", 2, "secret", null), null, null, null);
        var metrics = new SimpleMeterRegistry();
        // Writer thread never started, so nothing drains the queue
        var capture = new ClickCaptureService(props, new RequestClassifier(props), new ClickEventCodec(new ObjectMapper()),
                mock(JdbcTemplate.class), metrics);
        var req = new MockHttpServletRequest("GET", "/r/abc1234");

        long start = System.nanoTime();
        for (int i = 0; i < 5; i++) capture.capture(1L, req);
        assertThat((System.nanoTime() - start) / 1_000_000).as("capture never waits").isLessThan(500);

        assertThat(metrics.counter("redirectx.clicks.captured").count()).isEqualTo(2);
        assertThat(metrics.counter("redirectx.clicks.dropped").count()).isEqualTo(3);
    }
}
