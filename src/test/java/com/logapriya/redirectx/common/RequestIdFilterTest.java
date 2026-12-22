package com.logapriya.redirectx.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    private String run(String incoming, AtomicReference<String> seenInMdc) throws Exception {
        var req = new MockHttpServletRequest("GET", "/r/abc");
        if (incoming != null) req.addHeader(RequestIdFilter.HEADER, incoming);
        var res = new MockHttpServletResponse();
        filter.doFilter(req, res, (rq, rs) -> seenInMdc.set(MDC.get(RequestIdFilter.MDC_KEY)));
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).as("MDC cleared after the request").isNull();
        return res.getHeader(RequestIdFilter.HEADER);
    }

    @Test
    void generatesAnIdAndExposesItToLogsAndTheResponse() throws Exception {
        var mdc = new AtomicReference<String>();
        String id = run(null, mdc);
        assertThat(id).hasSize(36);
        assertThat(mdc.get()).isEqualTo(id);
    }

    @Test
    void keepsASafeCallerIdButReplacesAnUnsafeOne() throws Exception {
        assertThat(run("checkout-1234abcd", new AtomicReference<>())).isEqualTo("checkout-1234abcd");
        assertThat(run("bad\nid injected into logs", new AtomicReference<>())).hasSize(36);
        assertThat(run("x".repeat(200), new AtomicReference<>())).hasSize(36);
    }
}
