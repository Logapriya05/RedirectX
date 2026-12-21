package com.logapriya.redirectx.link;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.common.AppProperties;

class UrlPolicyTest {

    private final UrlPolicy policy = new UrlPolicy(
            new AppProperties("https://rdx.example", null, null, null, null, null, null, null, null));

    @Test
    void acceptsHttpAndHttps() {
        assertThat(policy.validateDestination(" https://example.com/a?b=c ")).isEqualTo("https://example.com/a?b=c");
        assertThat(policy.validateDestination("http://example.com")).isEqualTo("http://example.com");
    }

    @ParameterizedTest
    @ValueSource(strings = {"javascript:alert(1)", "data:text/html,hi", "file:///etc/passwd", "ftp://x.com",
            "example.com", "https://", "https://user:pw@example.com", "https://google.com@evil.example",
            "https://rdx.example/r/abc", "http://exa mple.com"})
    void rejectsUnsafeOrInvalid(String url) {
        assertThatThrownBy(() -> policy.validateDestination(url)).isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsOverlongUrl() {
        String url = "https://example.com/" + "a".repeat(UrlPolicy.MAX_URL_LENGTH);
        assertThatThrownBy(() -> policy.validateDestination(url)).isInstanceOf(ApiException.class);
    }

    @Test
    void aliasRules() {
        assertThat(policy.validateAlias("my-promo_1")).isEqualTo("my-promo_1");
        assertThatThrownBy(() -> policy.validateAlias("ab")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> policy.validateAlias("has space")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> policy.validateAlias("Admin")).isInstanceOf(ApiException.class);
    }
}
