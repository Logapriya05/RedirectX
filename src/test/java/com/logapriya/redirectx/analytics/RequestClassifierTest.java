package com.logapriya.redirectx.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.common.AppProperties;

class RequestClassifierTest {

    @Test
    void classifiesDevicesCoarsely() {
        assertThat(RequestClassifier.deviceCategory("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0) Mobile/15E148")).isEqualTo("mobile");
        assertThat(RequestClassifier.deviceCategory("Mozilla/5.0 (Linux; Android 14; Pixel 8) Mobile Safari")).isEqualTo("mobile");
        assertThat(RequestClassifier.deviceCategory("Mozilla/5.0 (iPad; CPU OS 17_0)")).isEqualTo("tablet");
        assertThat(RequestClassifier.deviceCategory("Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/120")).isEqualTo("desktop");
        assertThat(RequestClassifier.deviceCategory("Googlebot/2.1")).isEqualTo("bot");
        assertThat(RequestClassifier.deviceCategory("curl/8.5.0")).isEqualTo("bot");
        assertThat(RequestClassifier.deviceCategory(null)).isEqualTo("other");
    }

    @Test
    void extractsReferrerDomain() {
        assertThat(RequestClassifier.referrerDomain("https://www.Google.com/search?q=x")).isEqualTo("google.com");
        assertThat(RequestClassifier.referrerDomain("https://t.co/abc")).isEqualTo("t.co");
        assertThat(RequestClassifier.referrerDomain(null)).isNull();
        assertThat(RequestClassifier.referrerDomain("not a url")).isNull();
    }

    @Test
    void referrerKeepsOnlyASafeHostAndDropsPathQueryAndJunk() {
        assertThat(RequestClassifier.referrerDomain("https://Mail.Example.com/inbox?token=secret#x")).isEqualTo("mail.example.com");
        assertThat(RequestClassifier.referrerDomain("javascript:alert(1)")).isNull();
        assertThat(RequestClassifier.referrerDomain("https://<script>/")).isNull();
        assertThat(RequestClassifier.referrerDomain("https://" + "a".repeat(250) + ".com/")).isNull();
        assertThat(RequestClassifier.referrerDomain("not a url at all")).isNull();
    }

    @Test
    void visitorKeyIsStableWithinADayAndRotatesDaily() {
        var c = new RequestClassifier(new AppProperties(null, null, null, null, null,
                new AppProperties.Analytics("local", "t", 10, "secret", null), null, null, null));
        LocalDate d = LocalDate.of(2026, 12, 21);
        String k1 = c.visitorKey(d, "203.0.113.7", "UA");
        assertThat(k1).hasSize(32).doesNotContain("203.0.113.7");
        assertThat(c.visitorKey(d, "203.0.113.7", "UA")).isEqualTo(k1);
        assertThat(c.visitorKey(d.plusDays(1), "203.0.113.7", "UA")).isNotEqualTo(k1);
        assertThat(c.visitorKey(d, "203.0.113.8", "UA")).isNotEqualTo(k1);
    }
}
