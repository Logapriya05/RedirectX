package com.logapriya.redirectx.link;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import com.logapriya.redirectx.support.IntegrationTestBase;

class OwnershipIT extends IntegrationTestBase {

    @Test
    void ownerBCannotReadOrModifyOwnerALinksOrAnalytics() throws Exception {
        String a = registerAndGetToken("a@x.com");
        String b = registerAndGetToken("b@x.com");
        long id = createLink(a, "{\"destinationUrl\":\"https://a.example\"}").get("id").asLong();

        mvc.perform(get("/api/v1/links/" + id).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/links/" + id).header("Authorization", bearer(b)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"destinationUrl\":\"https://evil.example\"}")).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/links/" + id + "/disable").header("Authorization", bearer(b))).andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/links/" + id).header("Authorization", bearer(b))).andExpect(status().isNotFound());
        for (String p : new String[]{"summary", "timeseries", "referrers", "devices"}) {
            mvc.perform(get("/api/v1/links/" + id + "/analytics/" + p).header("Authorization", bearer(b)))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(get("/api/v1/links").header("Authorization", bearer(b))).andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/v1/links/" + id).header("Authorization", bearer(a)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.destinationUrl").value("https://a.example"));
    }

    @Test
    void unauthenticatedAndForgedTokensAreRejected() throws Exception {
        mvc.perform(get("/api/v1/links")).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("unauthorized"));
        mvc.perform(get("/api/v1/links").header("Authorization", "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.forged"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void validationErrorsUseProblemDetails() throws Exception {
        String a = registerAndGetToken("a@x.com");
        mvc.perform(post("/api/v1/links").header("Authorization", bearer(a)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"destinationUrl\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.destinationUrl").exists());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@x.com\",\"password\":\"wrong-password\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("invalid_credentials"));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"A@X.com\",\"password\":\"password123\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void listSupportsStatusFilterAndPagination() throws Exception {
        String a = registerAndGetToken("a@x.com");
        for (int i = 0; i < 3; i++) createLink(a, "{\"destinationUrl\":\"https://e" + i + ".example\"}");
        long id = createLink(a, "{\"destinationUrl\":\"https://d.example\"}").get("id").asLong();
        mvc.perform(post("/api/v1/links/" + id + "/disable").header("Authorization", bearer(a))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/links?status=DISABLED").header("Authorization", bearer(a)))
                .andExpect(jsonPath("$.totalItems").value(1));
        mvc.perform(get("/api/v1/links?status=ACTIVE&size=2&page=1").header("Authorization", bearer(a)))
                .andExpect(jsonPath("$.totalItems").value(3)).andExpect(jsonPath("$.items.length()").value(1));
    }
}
