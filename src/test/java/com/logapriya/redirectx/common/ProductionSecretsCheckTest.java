package com.logapriya.redirectx.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class ProductionSecretsCheckTest {

    private static AppProperties props(String jwt, String visitor) {
        return new AppProperties(null, null, new AppProperties.Security(jwt, Duration.ofHours(2)), null, null,
                new AppProperties.Analytics("local", "t", 10, visitor, null), null, null, null);
    }

    @Test
    void prodRefusesToStartWithoutSecrets() {
        assertThatThrownBy(() -> new ProductionSecretsCheck(props("", null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET").hasMessageContaining("VISITOR_HASH_SECRET");
        assertThatThrownBy(() -> new ProductionSecretsCheck(props("x".repeat(32), " ")))
                .hasMessageContaining("VISITOR_HASH_SECRET").hasMessageNotContaining("JWT_SECRET");
    }

    @Test
    void startsWhenBothSecretsAreSet() {
        new ProductionSecretsCheck(props("x".repeat(32), "visitor-secret"));
        assertThat(ProductionSecretsCheck.missingSecrets(props("x".repeat(32), "visitor-secret"))).isEmpty();
    }
}
