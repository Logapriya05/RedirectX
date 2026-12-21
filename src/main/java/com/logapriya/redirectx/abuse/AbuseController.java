package com.logapriya.redirectx.abuse;

import java.time.Duration;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.abuse.AbuseDtos.CreateReportRequest;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportCreated;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportPage;
import com.logapriya.redirectx.abuse.AbuseDtos.ReportView;
import com.logapriya.redirectx.abuse.AbuseDtos.ResolveRequest;
import com.logapriya.redirectx.auth.CurrentUser;
import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.common.ClientIp;
import com.logapriya.redirectx.common.RateLimiter;

@RestController
@RequestMapping("/api/v1")
public class AbuseController {

    private final AbuseService abuse;
    private final RateLimiter rateLimiter;
    private final AppProperties props;

    public AbuseController(AbuseService abuse, RateLimiter rateLimiter, AppProperties props) {
        this.abuse = abuse;
        this.rateLimiter = rateLimiter;
        this.props = props;
    }

    /** Public. Rate limited per IP so the queue cannot be flooded. */
    @PostMapping("/abuse-reports")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ReportCreated report(@Valid @RequestBody CreateReportRequest req, HttpServletRequest http) {
        rateLimiter.enforce("abuse-report", ClientIp.of(http), props.rateLimits().abuseReportPerIpPerHour(), Duration.ofHours(1));
        return abuse.report(CurrentUser.idOrNull(), req);
    }

    /** ADMIN only (SecurityConfig). */
    @GetMapping("/admin/abuse-reports")
    public ReportPage list(@RequestParam(defaultValue = "OPEN") String status,
                           @RequestParam(defaultValue = "0") int page,
                           @RequestParam(defaultValue = "20") int size) {
        return abuse.list(status, page, size);
    }

    /** ADMIN only (SecurityConfig). */
    @PostMapping("/admin/abuse-reports/{id}/resolve")
    public ReportView resolve(@PathVariable long id, @Valid @RequestBody ResolveRequest req) {
        return abuse.resolve(CurrentUser.id(), id, req.action());
    }
}
