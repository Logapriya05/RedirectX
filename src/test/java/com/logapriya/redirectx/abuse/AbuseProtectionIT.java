package com.logapriya.redirectx.abuse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;

import com.logapriya.redirectx.analytics.ClickRetentionJob;
import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.link.LinkDtos.CreateLinkRequest;
import com.logapriya.redirectx.link.LinkService;
import com.logapriya.redirectx.support.IntegrationTestBase;

@TestPropertySource(properties = {
        "app.rate-limits.link-create-per-user-per-minute=3",
        "app.rate-limits.auth-per-ip-per-minute=5",
        "app.rate-limits.redirect-per-ip-per-minute=4",
        "app.rate-limits.abuse-report-per-ip-per-hour=2",
        "app.quota.max-links-per-user=2"})
class AbuseProtectionIT extends IntegrationTestBase {

    @Autowired LinkService linkService;
    @Autowired ClickRetentionJob retention;

    private String json(String destination) {
        return "{\"destinationUrl\":\"" + destination + "\"}";
    }

    @Test
    void linkCreationIsRateLimitedPerUser() throws Exception {
        String t = registerAndGetToken("a@x.com");
        // Quota is 2, so delete after each create to isolate the rate limit (3 per minute)
        for (int i = 0; i < 3; i++) {
            long id = createLink(t, json("https://e" + i + ".example")).get("id").asLong();
            mvc.perform(delete("/api/v1/links/" + id).header("Authorization", bearer(t)));
        }
        mvc.perform(post("/api/v1/links").header("Authorization", bearer(t)).contentType(MediaType.APPLICATION_JSON)
                        .content(json("https://e4.example")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("rate_limited"));
    }

    @Test
    void authEndpointsAreRateLimitedPerIp() throws Exception {
        registerAndGetToken("a@x.com"); // 1
        for (int i = 0; i < 4; i++) {   // 2..5
            mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"a@x.com\",\"password\":\"wrong-pass\"}")).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@x.com\",\"password\":\"password123\"}"))
                .andExpect(status().isTooManyRequests()); // even the right password waits
    }

    @Test
    void redirectsAreRateLimitedPerIpButOtherIpsAreNot() throws Exception {
        String t = registerAndGetToken("a@x.com");
        createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"rl-1\"}");
        for (int i = 0; i < 4; i++) mvc.perform(get("/r/rl-1")).andExpect(status().isFound());
        mvc.perform(get("/r/rl-1")).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        mvc.perform(get("/r/rl-1").with(r -> { r.setRemoteAddr("203.0.113.9"); return r; })).andExpect(status().isFound());
    }

    @Test
    void quotaCountsNonDeletedLinksAndFreesUpOnDelete() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long first = createLink(t, json("https://a.example")).get("id").asLong();
        createLink(t, json("https://b.example"));
        mvc.perform(post("/api/v1/links").header("Authorization", bearer(t)).contentType(MediaType.APPLICATION_JSON)
                        .content(json("https://c.example")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("quota_exceeded"));
        mvc.perform(delete("/api/v1/links/" + first).header("Authorization", bearer(t))).andExpect(status().isNoContent());
        // The rejected attempt also used a slot of the 3/minute create limit; reset it to test only the quota
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
        createLink(t, json("https://c.example"));
    }

    @Test
    void concurrentCreatesCannotExceedQuota() throws Exception {
        registerAndGetToken("a@x.com");
        long owner = jdbc.queryForObject("SELECT id FROM users", Long.class);
        var pool = Executors.newFixedThreadPool(10);
        var start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int n = i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    linkService.create(owner, new CreateLinkRequest("https://x" + n + ".example", null, null));
                    return "created";
                } catch (ApiException e) {
                    return e.code();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (var f : results) outcomes.add(f.get());
        pool.shutdown();
        assertThat(outcomes).filteredOn("created"::equals).hasSize(2);
        assertThat(outcomes).filteredOn("quota_exceeded"::equals).hasSize(8);
    }

    @Test
    void abuseReportModerationFlow() throws Exception {
        String owner = registerAndGetToken("owner@x.com");
        long linkId = createLink(owner, "{\"destinationUrl\":\"https://phish.example\",\"customAlias\":\"bad-1\"}").get("id").asLong();

        // Anonymous report, then one from a logged-in user
        mvc.perform(post("/api/v1/abuse-reports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shortCode\":\"bad-1\",\"reason\":\"PHISHING\",\"details\":\"fake bank login\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("OPEN"));
        mvc.perform(post("/api/v1/abuse-reports").header("Authorization", bearer(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shortCode\":\"bad-1\",\"reason\":\"SPAM\"}"))
                .andExpect(status().isAccepted());
        mvc.perform(post("/api/v1/abuse-reports").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"shortCode\":\"nope\",\"reason\":\"SPAM\"}"))
                .andExpect(status().isTooManyRequests()); // 3rd report from this IP within the hour
        assertThat(jdbc.queryForObject("SELECT reporter_id FROM abuse_reports ORDER BY id LIMIT 1", Long.class)).isNull();

        // A normal user cannot see the moderation queue
        mvc.perform(get("/api/v1/admin/abuse-reports").header("Authorization", bearer(owner))).andExpect(status().isForbidden());

        // Promote an admin (done via SQL in real life too), log in to get a token with the role
        String admin = registerAndGetToken("admin@x.com");
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE email = 'admin@x.com'");
        mvc.perform(get("/api/v1/admin/abuse-reports").header("Authorization", bearer(admin))).andExpect(status().isForbidden()); // old token
        String adminToken = mapper.readTree(mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"admin@x.com\",\"password\":\"password123\"}")).andReturn().getResponse().getContentAsString())
                .get("accessToken").asText();

        String list = mvc.perform(get("/api/v1/admin/abuse-reports").header("Authorization", bearer(adminToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[0].destinationUrl").value("https://phish.example"))
                .andExpect(jsonPath("$.items[0].openReportsForLink").value(2))
                .andReturn().getResponse().getContentAsString();
        long reportId = mapper.readTree(list).get("items").get(0).get("id").asLong();

        mvc.perform(get("/r/bad-1")).andExpect(status().isFound());
        mvc.perform(post("/api/v1/admin/abuse-reports/" + reportId + "/resolve").header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"DISABLE_LINK\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("LINK_DISABLED"))
                .andExpect(jsonPath("$.linkStatus").value("DISABLED"));
        mvc.perform(get("/r/bad-1")).andExpect(status().isGone()); // cache updated too
        assertThat(jdbc.queryForObject("SELECT count(*) FROM abuse_reports WHERE status = 'OPEN'", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'LINK_DISABLED_BY_ADMIN' AND link_id = ?",
                Long.class, linkId)).isEqualTo(1);
        mvc.perform(post("/api/v1/admin/abuse-reports/" + reportId + "/resolve").header("Authorization", bearer(adminToken))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"DISMISS\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void retentionDeletesOldRawClicksButKeepsAggregates() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, json("https://a.example")).get("id").asLong();
        jdbc.update("""
                INSERT INTO click_events (event_id, link_id, occurred_at, device_category, visitor_key)
                VALUES (gen_random_uuid(), ?, now() - interval '100 days', 'desktop', 'old'),
                       (gen_random_uuid(), ?, now() - interval '1 day', 'desktop', 'new')""", id, id);
        jdbc.update("INSERT INTO link_daily_visitors VALUES (?, current_date - 100, 'old'), (?, current_date - 1, 'new')", id, id);
        jdbc.update("INSERT INTO link_daily_stats (link_id, stat_date, total_clicks) VALUES (?, current_date - 100, 1)", id);

        retention.purge();

        assertThat(jdbc.queryForList("SELECT visitor_key FROM click_events", String.class)).containsExactly("new");
        assertThat(jdbc.queryForList("SELECT visitor_key FROM link_daily_visitors", String.class)).containsExactly("new");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM link_daily_stats", Long.class)).isEqualTo(1);
    }
}
