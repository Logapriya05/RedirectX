package com.logapriya.redirectx.analytics;

import java.time.LocalDate;
import java.util.List;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.logapriya.redirectx.analytics.AnalyticsDtos.DeviceBreakdown;
import com.logapriya.redirectx.analytics.AnalyticsDtos.ReferrerCount;
import com.logapriya.redirectx.analytics.AnalyticsDtos.Summary;
import com.logapriya.redirectx.analytics.AnalyticsDtos.TimeSeries;
import com.logapriya.redirectx.analytics.AnalyticsDtos.TopLink;
import com.logapriya.redirectx.auth.CurrentUser;

/** Dates are ISO (yyyy-MM-dd), inclusive, UTC. Default range: last 30 days. */
@RestController
@RequestMapping("/api/v1")
public class AnalyticsController {

    private final AnalyticsService analytics;

    public AnalyticsController(AnalyticsService analytics) {
        this.analytics = analytics;
    }

    @GetMapping("/links/{linkId}/analytics/summary")
    public Summary summary(@PathVariable long linkId,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                           @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.summary(CurrentUser.id(), linkId, from, to);
    }

    @GetMapping("/links/{linkId}/analytics/timeseries")
    public TimeSeries timeseries(@PathVariable long linkId,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                 @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                 @RequestParam(defaultValue = "day") String interval) {
        return analytics.timeseries(CurrentUser.id(), linkId, from, to, interval);
    }

    @GetMapping("/links/{linkId}/analytics/referrers")
    public List<ReferrerCount> referrers(@PathVariable long linkId,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.referrers(CurrentUser.id(), linkId, from, to);
    }

    @GetMapping("/links/{linkId}/analytics/devices")
    public DeviceBreakdown devices(@PathVariable long linkId,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return analytics.devices(CurrentUser.id(), linkId, from, to);
    }

    @GetMapping("/analytics/top-links")
    public List<TopLink> topLinks(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                  @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                  @RequestParam(defaultValue = "5") int limit) {
        return analytics.topLinks(CurrentUser.id(), from, to, limit);
    }
}
