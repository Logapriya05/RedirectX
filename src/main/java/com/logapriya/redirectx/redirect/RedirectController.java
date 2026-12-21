package com.logapriya.redirectx.redirect;

import java.net.URI;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.analytics.ClickCaptureService;
import com.logapriya.redirectx.common.GlobalExceptionHandler;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * Public redirect endpoint. 302 (temporary) + Cache-Control: no-store, because a 301 would be
 * cached by browsers/proxies and later edits or disables would silently stop taking effect.
 */
@RestController
public class RedirectController {

    private final RedirectService redirectService;
    private final ClickCaptureService clickCapture;
    private final MeterRegistry metrics;

    public RedirectController(RedirectService redirectService, ClickCaptureService clickCapture, MeterRegistry metrics) {
        this.redirectService = redirectService;
        this.clickCapture = clickCapture;
        this.metrics = metrics;
    }

    @GetMapping("/r/{code}")
    public ResponseEntity<?> redirect(@PathVariable String code, HttpServletRequest request) {
        Timer.Sample sample = Timer.start(metrics);
        RedirectService.Resolution res = redirectService.resolve(code);
        ResponseEntity<?> response = switch (res.result()) {
            case REDIRECT -> {
                // Non-blocking enqueue: the response never waits for analytics.
                clickCapture.capture(res.link().linkId(), request);
                yield ResponseEntity.status(HttpStatus.FOUND)
                        .location(URI.create(res.link().destination()))
                        .cacheControl(CacheControl.noStore())
                        .build();
            }
            case MALFORMED -> error(HttpStatus.BAD_REQUEST, "malformed_code", "Short code format is invalid");
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "link_not_found", "Short link not found");
            case GONE_DISABLED -> error(HttpStatus.GONE, "link_disabled", "This short link has been disabled");
            case GONE_EXPIRED -> error(HttpStatus.GONE, "link_expired", "This short link has expired");
        };
        sample.stop(metrics.timer("redirectx.redirect", "outcome", res.result().name().toLowerCase()));
        return response;
    }

    private static ResponseEntity<ProblemDetail> error(HttpStatus status, String code, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(GlobalExceptionHandler.problem(status, code, detail));
    }
}
