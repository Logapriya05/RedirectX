package com.logapriya.redirectx.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.logapriya.redirectx.analytics.ClickCaptureService;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Runs against real PostgreSQL and Redis started by Testcontainers (Docker required).
 * {@code @ServiceConnection} points Spring's datasource and Redis settings at the containers.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    @ServiceConnection
    protected static final PostgreSQLContainer<?> POSTGRES = Containers.POSTGRES;

    @ServiceConnection(name = "redis")
    protected static final GenericContainer<?> REDIS = Containers.REDIS;

    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected StringRedisTemplate redis;
    @Autowired protected ObjectMapper mapper;
    @Autowired private ClickCaptureService clickCapture;

    @BeforeEach
    void cleanState() {
        clickCapture.drainNow(); // clicks still queued from the previous test must not land after the truncate
        jdbc.execute("TRUNCATE audit_events, abuse_reports, link_daily_visitors, link_referrer_daily_stats, link_hourly_stats, link_daily_stats, "
                + "click_events, outbox_events, links, users RESTART IDENTITY CASCADE");
        redis.getConnectionFactory().getConnection().serverCommands().flushDb();
    }

    protected String registerAndGetToken(String email) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"password123\"}"))
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("accessToken").asText();
    }

    protected JsonNode createLink(String token, String json) throws Exception {
        var res = mvc.perform(post("/api/v1/links").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(json)).andReturn().getResponse();
        if (res.getStatus() != 201) throw new AssertionError("create failed: " + res.getStatus() + " " + res.getContentAsString());
        return mapper.readTree(res.getContentAsString());
    }

    protected static String bearer(String token) { return "Bearer " + token; }
}
