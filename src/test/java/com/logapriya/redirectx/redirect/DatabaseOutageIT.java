package com.logapriya.redirectx.redirect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.support.Await;
import com.logapriya.redirectx.support.IntegrationTestBase;

/**
 * PostgreSQL stops answering (container paused = a network partition, not a clean shutdown).
 * Cached links must keep redirecting, cache misses must fail fast with 503 rather than hang,
 * and everything must recover by itself when the database comes back.
 */
class DatabaseOutageIT extends IntegrationTestBase {

    @Test
    void cachedLinksKeepRedirectingMissesFailFastAndServiceRecovers() throws Exception {
        String t = registerAndGetToken("db@x.com");
        createLink(t, "{\"destinationUrl\":\"https://cached.example\",\"customAlias\":\"warm01\"}");
        createLink(t, "{\"destinationUrl\":\"https://cold.example\",\"customAlias\":\"cold01\"}");
        mvc.perform(get("/r/warm01")).andExpect(status().isFound()); // now in Redis
        redis.delete("link:v1:cold01");                                // make sure this one is not

        var docker = POSTGRES.getDockerClient();
        docker.pauseContainerCmd(POSTGRES.getContainerId()).exec();
        try {
            long start = System.nanoTime();
            mvc.perform(get("/r/warm01")).andExpect(status().isFound())
                    .andExpect(header().string("Location", "https://cached.example"));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("cache hit does not touch the DB").isLessThan(Duration.ofSeconds(1));

            start = System.nanoTime();
            mvc.perform(get("/r/cold01")).andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("storage_unavailable"));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).as("miss fails within the timeouts, no hang")
                    .isLessThan(Duration.ofSeconds(15));
        } finally {
            docker.unpauseContainerCmd(POSTGRES.getContainerId()).exec();
        }

        // Broken pooled connections are evicted and replaced; no restart needed
        Await.until(Duration.ofSeconds(30), "cold link resolves again after recovery", () -> {
            try {
                return mvc.perform(get("/r/cold01")).andReturn().getResponse().getStatus() == 302;
            } catch (Exception e) {
                return false;
            }
        });
    }
}
