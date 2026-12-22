package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import com.logapriya.redirectx.support.IntegrationTestBase;

class AnalyticsPipelineIT extends IntegrationTestBase {

    @Autowired ClickCaptureService capture;
    @Autowired OutboxPublisher publisher;
    @Autowired ClickAggregator aggregator;
    @Autowired ClickEventCodec codec;

    private void awaitOutboxRows(long expected) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            capture.drainNow();
            if (jdbc.queryForObject("SELECT count(*) FROM outbox_events", Long.class) >= expected) return;
            Thread.sleep(100);
        }
        throw new AssertionError("outbox did not reach " + expected + " rows");
    }

    @Test
    void redirectToClickToOutboxToAggregateToDashboard() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"flow1\"}").get("id").asLong();

        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (iPhone; Mobile)").header("Referer", "https://www.google.com/"));
        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (iPhone; Mobile)").header("Referer", "https://www.google.com/"));
        mvc.perform(get("/r/flow1").header("User-Agent", "Mozilla/5.0 (Windows NT 10.0)"));
        awaitOutboxRows(3);
        // Nothing is aggregated until the publisher runs: the redirect did not wait for analytics
        assertThat(jdbc.queryForObject("SELECT count(*) FROM click_events", Long.class)).isZero();

        publisher.publishBatch();

        mvc.perform(get("/api/v1/links/" + id + "/analytics/summary").header("Authorization", bearer(t)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalClicks").value(3))
                .andExpect(jsonPath("$.uniqueVisitors").value(2)); // same IP+UA twice = 1 visitor
        mvc.perform(get("/api/v1/links/" + id + "/analytics/devices").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.mobile").value(2)).andExpect(jsonPath("$.desktop").value(1));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/referrers").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$[0].referrer").value("google.com")).andExpect(jsonPath("$[0].clicks").value(2))
                .andExpect(jsonPath("$[1].referrer").value("(direct)"));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/timeseries?interval=day").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.points.length()").value(30))
                .andExpect(jsonPath("$.points[29].clicks").value(3));
        mvc.perform(get("/api/v1/links/" + id + "/analytics/timeseries?interval=hour").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.points.length()").value(48));
        mvc.perform(get("/api/v1/analytics/top-links").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$[0].shortCode").value("flow1")).andExpect(jsonPath("$[0].clicks").value(3));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class)).isZero();
    }

    @Test
    void duplicateEventDoesNotInflateAggregates() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        var e = new ClickEvent(1, UUID.randomUUID(), id, Instant.now(), "t.co", "desktop", "visitor-1");

        assertThat(aggregator.apply(e)).isTrue();
        assertThat(aggregator.apply(e)).isFalse(); // redelivery
        assertThat(aggregator.apply(e)).isFalse();

        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(total_clicks) FROM link_hourly_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT clicks FROM link_referrer_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
    }

    @Test
    void crashAfterSendBeforeMarkPublishedIsSafeToReplay() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"crash1\"}").get("id").asLong();
        mvc.perform(get("/r/crash1"));
        awaitOutboxRows(1);
        publisher.publishBatch();
        // Simulate a crash between "transport delivered" and "UPDATE published_at" committing:
        jdbc.update("UPDATE outbox_events SET published_at = NULL");
        publisher.publishBatch(); // the event is delivered a second time (at-least-once)

        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class)).isZero();
    }

    @Test
    void batchAggregationMatchesPerEventCounts() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long a = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        long b = createLink(t, "{\"destinationUrl\":\"https://b.example\"}").get("id").asLong();
        Instant now = Instant.now();
        var dupe = new ClickEvent(1, UUID.randomUUID(), a, now, "t.co", "mobile", "v1");
        var batch = java.util.List.of(
                dupe, dupe,                                                              // in-batch duplicate
                new ClickEvent(1, UUID.randomUUID(), a, now, "t.co", "desktop", "v1"),   // same visitor again
                new ClickEvent(1, UUID.randomUUID(), a, now, null, "desktop", "v2"),
                new ClickEvent(1, UUID.randomUUID(), b, now, "news.ycombinator.com", "tablet", "v1"));

        assertThat(aggregator.applyBatch(batch)).isEqualTo(4);
        assertThat(aggregator.applyBatch(batch)).isZero(); // full redelivery

        var da = jdbc.queryForMap("SELECT * FROM link_daily_stats WHERE link_id = ?", a);
        assertThat(da).containsEntry("total_clicks", 3L).containsEntry("unique_visitors", 2L)
                .containsEntry("mobile_clicks", 1L).containsEntry("desktop_clicks", 2L);
        assertThat(jdbc.queryForObject("SELECT unique_visitors FROM link_daily_stats WHERE link_id = ?", Long.class, b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT clicks FROM link_referrer_daily_stats WHERE link_id = ? AND referrer_domain = 't.co'", Long.class, a)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT clicks FROM link_referrer_daily_stats WHERE link_id = ? AND referrer_domain = '(direct)'", Long.class, a)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT sum(total_clicks) FROM link_hourly_stats", Long.class)).isEqualTo(4);
    }

    @Test
    void outOfOrderAndLateEventsLandInTheBucketOfWhenTheClickHappened() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        Instant day1 = Instant.parse("2026-12-20T23:59:00Z"), day2 = Instant.parse("2026-12-21T00:01:00Z");
        var early = new ClickEvent(1, UUID.randomUUID(), id, day1, "t.co", "desktop", "v1");
        var later = new ClickEvent(1, UUID.randomUUID(), id, day2, "t.co", "desktop", "v1");
        var lateArrival = new ClickEvent(1, UUID.randomUUID(), id, day1.minusSeconds(3600), null, "mobile", "v2");

        // Delivered newest first, the oldest one in a later batch (e.g. after a Kafka retry)
        aggregator.applyBatch(java.util.List.of(later, early));
        aggregator.apply(lateArrival);

        var byDay = jdbc.queryForList("SELECT stat_date::text AS d, total_clicks, unique_visitors FROM link_daily_stats WHERE link_id = ? ORDER BY stat_date", id);
        assertThat(byDay).hasSize(2);
        assertThat(byDay.get(0)).containsEntry("d", "2026-12-20").containsEntry("total_clicks", 2L).containsEntry("unique_visitors", 2L);
        assertThat(byDay.get(1)).containsEntry("d", "2026-12-21").containsEntry("total_clicks", 1L).containsEntry("unique_visitors", 1L);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM link_hourly_stats WHERE link_id = ?", Long.class, id)).isEqualTo(3);
    }

    @Test
    void oneBadEventDoesNotBlockTheRestOfTheBatch() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        // Event for a link id that does not exist (FK violation) between two good ones
        for (long linkId : new long[]{id, 999_999L, id}) {
            jdbc.update("INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload) VALUES (?, 'link', ?, 'link.clicked', ?)",
                    UUID.randomUUID(), String.valueOf(linkId),
                    codec.encode(new ClickEvent(1, UUID.randomUUID(), linkId, Instant.now(), null, "desktop", "v")));
        }
        assertThat(publisher.publishBatch()).isEqualTo(-1);
        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class)).isEqualTo(1);
    }

    @Test
    void deadRowsAreParkedVisibleToAdminsAndCanBeRequeued() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();
        // A row that already used up its 10 attempts (e.g. broker was down for hours)
        jdbc.update("INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload, attempts, last_error) "
                        + "VALUES (?, 'link', ?, 'link.clicked', ?, 10, 'broker unavailable')",
                UUID.randomUUID(), String.valueOf(id), codec.encode(new ClickEvent(1, UUID.randomUUID(), id, Instant.now(), null, "desktop", "v")));
        assertThat(publisher.publishBatch()).as("dead rows are not retried automatically").isZero();

        mvc.perform(get("/api/v1/admin/outbox").header("Authorization", bearer(t))).andExpect(status().isForbidden());
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = 'a@x.com'");
        String admin = mapper.readTree(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"a@x.com\",\"password\":\"password123\"}")).andReturn().getResponse().getContentAsString())
                .get("accessToken").asText();
        mvc.perform(get("/api/v1/admin/outbox").header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dead").value(1)).andExpect(jsonPath("$.pending").value(0))
                .andExpect(jsonPath("$.recentErrors[0]").value("broker unavailable"));
        mvc.perform(post("/api/v1/admin/outbox/requeue-dead").header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.requeued").value(1));

        assertThat(publisher.publishBatch()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT total_clicks FROM link_daily_stats WHERE link_id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'OUTBOX_REQUEUED'", Long.class)).isEqualTo(1);
    }

    @Test
    void summaryTellsTheDashboardHowManyClicksAreStillInFlight() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"fresh1\"}").get("id").asLong();
        mvc.perform(get("/r/fresh1"));
        awaitOutboxRows(1);
        mvc.perform(get("/api/v1/links/" + id + "/analytics/summary").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.totalClicks").value(0)).andExpect(jsonPath("$.pendingEvents").value(1))
                .andExpect(jsonPath("$.generatedAt").exists());
        publisher.publishBatch();
        mvc.perform(get("/api/v1/links/" + id + "/analytics/summary").header("Authorization", bearer(t)))
                .andExpect(jsonPath("$.totalClicks").value(1)).andExpect(jsonPath("$.pendingEvents").value(0));
    }

    @Test
    void purgeDeletesOnlyOldPublishedRows() {
        for (String publishedAt : new String[]{"now() - interval '2 days'", "now() - interval '1 hour'", "NULL"}) {
            jdbc.update("INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload, published_at) "
                    + "VALUES (?, 'link', '1', 'link.clicked', '{}', " + publishedAt + ")", UUID.randomUUID());
        }
        publisher.purgePublished();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events", Long.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at < now() - interval '1 day'", Long.class)).isZero();
    }

    @Test
    void failedDeliveryStaysPendingWithBackoff() {
        // A poison payload makes the local transport throw: the row must not be marked published
        jdbc.update("""
                INSERT INTO outbox_events (event_id, aggregate_type, aggregate_id, event_type, payload)
                VALUES (?, 'link', '1', 'link.clicked', '{broken')""", UUID.randomUUID());
        assertThat(publisher.publishBatch()).isEqualTo(-1); // batch stops at the first failure
        var row = jdbc.queryForMap("SELECT published_at, attempts, next_attempt_at > now() AS deferred, last_error FROM outbox_events");
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("attempts")).isEqualTo(1);
        assertThat(row.get("deferred")).isEqualTo(true);
        assertThat(row.get("last_error")).isNotNull();
        // Not picked up again before its backoff elapses
        assertThat(publisher.publishBatch()).isZero();
    }
}
