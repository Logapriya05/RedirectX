package com.logapriya.redirectx.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.support.IntegrationTestBase;

class ApiContractIT extends IntegrationTestBase {

    @Test
    void openApiSpecDescribesThePublicContract() throws Exception {
        String json = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        var spec = mapper.readTree(json);
        var paths = spec.get("paths");
        for (String p : new String[]{"/api/v1/auth/register", "/api/v1/auth/login", "/api/v1/links", "/api/v1/links/{linkId}", 
                "/api/v1/links/{linkId}/disable", "/api/v1/links/{linkId}/analytics/summary", "/api/v1/abuse-reports", "/r/{code}"}) {
            assertThat(paths.has(p)).as("spec documents %s", p).isTrue();
        }
        assertThat(spec.at("/components/securitySchemes/bearer/scheme").asText()).isEqualTo("bearer");
        // Keep a copy for reviewers who do not run the app (docs/openapi.json is refreshed from this file)
        Files.writeString(Path.of("target", "openapi.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(spec));
        mvc.perform(get("/swagger-ui/index.html")).andExpect(status().isOk());
    }

    @Test
    void everyResponseCarriesARequestIdForLogCorrelation() throws Exception {
        mvc.perform(get("/r/zzzzzzz")).andExpect(status().isNotFound()).andExpect(header().exists(RequestIdFilter.HEADER));
        mvc.perform(get("/api/v1/links").header(RequestIdFilter.HEADER, "support-ticket-42"))
                .andExpect(status().isUnauthorized()).andExpect(header().string(RequestIdFilter.HEADER, "support-ticket-42"));
    }

    @Test
    void browserSecurityHeadersAreSent() throws Exception {
        mvc.perform(get("/r/zzzzzzz"))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("script-src 'self'")))
                .andExpect(header().string("Content-Security-Policy", org.hamcrest.Matchers.containsString("frame-ancestors 'none'")))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }
}
