package com.logapriya.redirectx.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;

import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.link.LinkDtos.CreateLinkRequest;
import com.logapriya.redirectx.support.IntegrationTestBase;

class LinkCreationIT extends IntegrationTestBase {

    /** Deterministic generator: returns scripted codes so collisions can be forced. */
    static class ScriptedGenerator implements ShortCodeGenerator {
        final ConcurrentLinkedQueue<String> script = new ConcurrentLinkedQueue<>();
        final SecureRandomShortCodeGenerator fallback;
        ScriptedGenerator(SecureRandomShortCodeGenerator fallback) { this.fallback = fallback; }
        @Override public String next() {
            String s = script.poll();
            return s != null ? s : fallback.next();
        }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary
        ScriptedGenerator scriptedGenerator(SecureRandomShortCodeGenerator real) { return new ScriptedGenerator(real); }
    }

    @Autowired ScriptedGenerator generator;
    @Autowired LinkService linkService;

    private long userId() throws Exception {
        registerAndGetToken("owner@x.com");
        return jdbc.queryForObject("SELECT id FROM users", Long.class);
    }

    @Test
    void collisionIsRetriedWithANewCandidate() throws Exception {
        long owner = userId();
        generator.script.add("AAAAAAA");
        linkService.create(owner, new CreateLinkRequest("https://a.example", null, null));
        generator.script.addAll(List.of("AAAAAAA", "AAAAAAA", "BBBBBBB"));
        var created = linkService.create(owner, new CreateLinkRequest("https://b.example", null, null));
        assertThat(created.shortCode()).isEqualTo("BBBBBBB");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM links", Long.class)).isEqualTo(2);
    }

    @Test
    void retriesAreBoundedAndFailCleanly() throws Exception {
        long owner = userId();
        generator.script.add("CCCCCCC");
        linkService.create(owner, new CreateLinkRequest("https://a.example", null, null));
        for (int i = 0; i < 5; i++) generator.script.add("CCCCCCC");
        assertThatThrownBy(() -> linkService.create(owner, new CreateLinkRequest("https://b.example", null, null)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(generator.script).isEmpty(); // exactly maxAttempts (5) candidates consumed
        assertThat(jdbc.queryForObject("SELECT count(*) FROM links", Long.class)).isEqualTo(1);
    }

    @Test
    void customAliasCannotCollideWithGeneratedCode() throws Exception {
        long owner = userId();
        generator.script.add("promo01");
        linkService.create(owner, new CreateLinkRequest("https://a.example", null, null));
        assertThatThrownBy(() -> linkService.create(owner, new CreateLinkRequest("https://b.example", "promo01", null)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("alias_taken"));
    }

    @Test
    void concurrentCustomAliasCreationYieldsExactlyOneWinner() throws Exception {
        long owner = userId();
        int threads = 16;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int n = i;
            results.add(pool.submit(() -> {
                start.await();
                try {
                    linkService.create(owner, new CreateLinkRequest("https://x" + n + ".example", "launch", null));
                    return "created";
                } catch (ApiException e) {
                    return e.code();
                }
            }));
        }
        start.countDown();
        List<String> outcomes = new ArrayList<>();
        for (Future<String> f : results) outcomes.add(f.get());
        pool.shutdown();
        assertThat(outcomes).filteredOn("created"::equals).hasSize(1);
        assertThat(outcomes).filteredOn("alias_taken"::equals).hasSize(threads - 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM links WHERE short_code='launch'", Long.class)).isEqualTo(1);
    }
}
