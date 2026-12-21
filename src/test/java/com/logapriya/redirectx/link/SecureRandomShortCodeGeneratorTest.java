package com.logapriya.redirectx.link;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.common.AppProperties;

class SecureRandomShortCodeGeneratorTest {

    @Test
    void producesFixedLengthBase62Codes() {
        var props = new AppProperties("http://localhost:8080", null, null, new AppProperties.Shortcode(7, 5), null, null, null, null, null);
        var gen = new SecureRandomShortCodeGenerator(props);
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 20_000; i++) {
            String c = gen.next();
            assertThat(c).hasSize(7).matches("[0-9A-Za-z]{7}");
            seen.add(c);
        }
        // 20k draws from 3.5e12: expected collisions ≈ n²/2N ≈ 0.00006, so all distinct in practice.
        // Uniqueness is still NOT assumed in production; the DB constraint + retry handles it.
        assertThat(seen).hasSize(20_000);
    }
}
