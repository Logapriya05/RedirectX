package com.logapriya.redirectx.abuse;

import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class AbuseDtos {

    private AbuseDtos() {}

    public enum Reason { PHISHING, MALWARE, SPAM, ILLEGAL, OTHER }

    public enum Action { DISABLE_LINK, DISMISS }

    public record CreateReportRequest(
            @NotBlank @Size(max = 32) String shortCode,
            @NotNull Reason reason,
            @Size(max = 1000) String details) {}

    public record ReportCreated(long id, String status) {}

    /** Admin view. Includes the destination so a moderator can judge it without following it. */
    public record ReportView(long id, String shortCode, long linkId, String destinationUrl, String linkStatus,
                             String reason, String details, String status, String resolution,
                             Instant createdAt, Instant resolvedAt, long openReportsForLink) {}

    public record ResolveRequest(@NotNull Action action) {}

    public record ReportPage(List<ReportView> items, int page, int size, long totalItems) {}
}
