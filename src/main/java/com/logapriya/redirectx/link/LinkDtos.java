package com.logapriya.redirectx.link;

import java.time.Instant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class LinkDtos {

    private LinkDtos() {}

    public record CreateLinkRequest(
            @NotBlank @Size(max = 2048) String destinationUrl,
            @Size(max = 32) String customAlias,
            Instant expiresAt) {}

    /** Partial update: null fields are left unchanged. {@code clearExpiry=true} removes the expiry. */
    public record UpdateLinkRequest(
            @Size(max = 2048) String destinationUrl,
            Instant expiresAt,
            Boolean clearExpiry) {}

    /** effectiveStatus = stored status, or EXPIRED when an ACTIVE link is past expires_at. */
    public record LinkResponse(
            Long id,
            String shortCode,
            String shortUrl,
            String destinationUrl,
            boolean customAlias,
            String status,
            String effectiveStatus,
            Instant expiresAt,
            Instant createdAt,
            Instant updatedAt) {}

    public record PageResponse<T>(java.util.List<T> items, int page, int size, long totalItems, int totalPages) {}
}
