package com.logapriya.redirectx.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public final class AnalyticsDtos {

    private AnalyticsDtos() {}

    /** uniqueVisitors is the sum of daily uniques (a visitor on two days counts twice). */
    /**
     * {@code pendingEvents}: this link's clicks already captured but not yet aggregated (waiting in the
     * outbox), so the UI can say the numbers are about to change instead of looking wrong.
     */
    public record Summary(long linkId, LocalDate from, LocalDate to, long totalClicks, long uniqueVisitors,
                          long pendingEvents, Instant generatedAt) {}

    public record Point(Instant bucketStart, long clicks) {}

    public record TimeSeries(long linkId, String interval, List<Point> points) {}

    public record ReferrerCount(String referrer, long clicks) {}

    public record DeviceBreakdown(long mobile, long desktop, long tablet, long bot, long other) {}

    public record TopLink(long linkId, String shortCode, String destinationUrl, long clicks) {}
}
