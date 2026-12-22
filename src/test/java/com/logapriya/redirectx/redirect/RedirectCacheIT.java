package com.logapriya.redirectx.redirect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;

import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.common.CircuitBreaker;
import com.logapriya.redirectx.link.LinkRepository;
import com.logapriya.redirectx.link.LinkStatus;
import com.logapriya.redirectx.support.IntegrationTestBase;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class RedirectCacheIT extends IntegrationTestBase {

    @Autowired LinkCache cache;
    @Autowired LinkRepository links;
    @Autowired AppProperties props;

    @Test
    void redirectPopulatesCacheAndDisableTakesEffectImmediately() throws Exception {
        String t = registerAndGetToken("a@x.com");
        var link = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"hello\"}");
        mvc.perform(get("/r/hello")).andExpect(status().isFound())
                .andExpect(header().string("Location", "https://a.example"))
                .andExpect(header().string("Cache-Control", "no-store"));
        assertThat(redis.hasKey(LinkCache.key("hello"))).isTrue();

        mvc.perform(post("/api/v1/links/" + link.get("id").asLong() + "/disable").header("Authorization", bearer(t)));
        mvc.perform(get("/r/hello")).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("link_disabled"));
    }

    @Test
    void staleReaderCannotResurrectDisabledLink() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"race1\"}").get("id").asLong();
        CachedLink staleActive = CachedLink.of(links.findById(id).orElseThrow()); // version 0, ACTIVE
        mvc.perform(post("/api/v1/links/" + id + "/disable").header("Authorization", bearer(t)));

        cache.populate("race1", staleActive); // slow reader writes its old copy after the disable
        var lookup = cache.get("race1");
        assertThat(lookup.value().status()).isEqualTo(LinkStatus.DISABLED);
        mvc.perform(get("/r/race1")).andExpect(status().isGone());
    }

    @Test
    void editInvalidatesCachedDestination() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://old.example\",\"customAlias\":\"edit1\"}").get("id").asLong();
        mvc.perform(get("/r/edit1")).andExpect(header().string("Location", "https://old.example"));
        mvc.perform(patch("/api/v1/links/" + id).header("Authorization", bearer(t)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationUrl\":\"https://new.example\"}")).andExpect(status().isOk());
        mvc.perform(get("/r/edit1")).andExpect(header().string("Location", "https://new.example"));
        mvc.perform(delete("/api/v1/links/" + id).header("Authorization", bearer(t))).andExpect(status().isNoContent());
        mvc.perform(get("/r/edit1")).andExpect(status().isNotFound());
    }

    @Test
    void cachedLinkStopsRedirectingAtExpiry() throws Exception {
        String t = registerAndGetToken("a@x.com");
        String exp = Instant.now().plusMillis(1500).toString();
        createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"soon\",\"expiresAt\":\"" + exp + "\"}");
        mvc.perform(get("/r/soon")).andExpect(status().isFound());
        Long ttlMs = redis.getExpire(LinkCache.key("soon"), java.util.concurrent.TimeUnit.MILLISECONDS);
        assertThat(ttlMs).isLessThanOrEqualTo(1500); // TTL never outlives the link
        Thread.sleep(1700);
        mvc.perform(get("/r/soon")).andExpect(status().isGone()).andExpect(jsonPath("$.code").value("link_expired"));
    }

    @Test
    void missingAndMalformedCodes() throws Exception {
        mvc.perform(get("/r/doesNotExist")).andExpect(status().isNotFound());
        mvc.perform(get("/r/" + "x".repeat(40))).andExpect(status().isBadRequest());
    }

    @Test
    void realRedisPauseFallsBackAndAppliesQueuedInvalidationOnRecovery() throws Exception {
        String t = registerAndGetToken("a@x.com");
        long id = createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"pause1\"}").get("id").asLong();
        mvc.perform(get("/r/pause1")).andExpect(status().isFound()); // cached as ACTIVE
        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            mvc.perform(get("/r/pause1")).andExpect(status().isFound());       // served from PostgreSQL
            mvc.perform(post("/api/v1/links/" + id + "/disable").header("Authorization", bearer(t))).andExpect(status().isOk());
            mvc.perform(get("/r/pause1")).andExpect(status().isGone());        // DB says disabled
            assertThat(cache.pendingCount()).isEqualTo(1);                     // cache update queued
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        com.logapriya.redirectx.support.Await.until(java.time.Duration.ofSeconds(15), "queued invalidation applied",
                () -> { cache.retryPending(); return cache.pendingCount() == 0; });
        // Redis is back and holds DISABLED, not the stale ACTIVE copy: a cache hit must not redirect
        assertThat(cache.get("pause1").value().status()).isEqualTo(LinkStatus.DISABLED);
        mvc.perform(get("/r/pause1")).andExpect(status().isGone());
    }

    @Autowired CircuitBreaker redisBreaker;

    @Test
    void withRedisDownRedirectsStopWaitingOnceTheSharedBreakerOpens() throws Exception {
        assertThat(props.rateLimits().redirectPerIpPerMinute()).as("rate limiter must be on for this test").isPositive();
        String t = registerAndGetToken("a@x.com");
        createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"brk1\"}");
        var docker = REDIS.getDockerClient();
        docker.pauseContainerCmd(REDIS.getContainerId()).exec();
        try {
            // Each redirect calls Redis twice (rate limiter + cache); both feed the same breaker
            for (int i = 0; i < 3; i++) mvc.perform(get("/r/brk1")).andExpect(status().isFound());
            assertThat(redisBreaker.state()).isEqualTo(CircuitBreaker.State.OPEN);
            long start = System.nanoTime();
            for (int i = 0; i < 10; i++) mvc.perform(get("/r/brk1")).andExpect(status().isFound());
            long avgMs = (System.nanoTime() - start) / 1_000_000 / 10;
            assertThat(avgMs).as("average redirect with the circuit open, ms").isLessThan(50);
        } finally {
            docker.unpauseContainerCmd(REDIS.getContainerId()).exec();
        }
        // After the open window one probe gets through and closes the circuit for later tests
        com.logapriya.redirectx.support.Await.until(Duration.ofSeconds(15), "circuit closed again", () -> {
            cache.get("brk1");
            return redisBreaker.state() == CircuitBreaker.State.CLOSED;
        });
    }

    @Test
    void redisOutageFallsBackToPostgres() throws Exception {
        String t = registerAndGetToken("a@x.com");
        createLink(t, "{\"destinationUrl\":\"https://a.example\",\"customAlias\":\"down1\"}");
        // A Redis client pointed at a closed port, with the same short timeouts as production
        var cfg = new RedisStandaloneConfiguration("localhost", 6399); // nothing listens here
        var factory = new LettuceConnectionFactory(cfg, LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(200)).build());
        factory.afterPropertiesSet();
        var breaker = new CircuitBreaker(props.cache().breakerFailureThreshold(), props.cache().breakerOpenFor(), Clock.systemUTC());
        var deadCache = new LinkCache(new StringRedisTemplate(factory), mapper, props, new SimpleMeterRegistry(), breaker);
        var service = new RedirectService(deadCache, links, Clock.systemUTC());

        long start = System.nanoTime();
        var res = service.resolve("down1");
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertThat(res.result()).isEqualTo(RedirectService.Result.REDIRECT);
        assertThat(res.link().destination()).isEqualTo("https://a.example");
        assertThat(ms).isLessThan(2000);

        // After 5 consecutive failures the circuit opens: redirects stop waiting on Redis at all
        for (int i = 0; i < 4; i++) service.resolve("down1");
        assertThat(deadCache.circuitState()).isEqualTo(CircuitBreaker.State.OPEN);
        start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            assertThat(service.resolve("down1").result()).isEqualTo(RedirectService.Result.REDIRECT);
        }
        long avgMs = (System.nanoTime() - start) / 1_000_000 / 20;
        assertThat(avgMs).as("average redirect with open circuit, ms").isLessThan(50);

        // A failed invalidation is queued and retried, not lost
        deadCache.publishState("down1", new CachedLink(1, "https://a.example", LinkStatus.DISABLED, null, 5));
        assertThat(deadCache.pendingCount()).isEqualTo(1);
        factory.destroy();
    }
}
