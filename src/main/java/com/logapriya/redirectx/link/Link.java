package com.logapriya.redirectx.link;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

@Entity
@Table(name = "links")
public class Link {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Column(name = "short_code", nullable = false, updatable = false)
    private String shortCode;

    @Column(name = "destination_url", nullable = false)
    private String destinationUrl;

    @Column(name = "custom_alias", nullable = false, updatable = false)
    private boolean customAlias;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private LinkStatus status = LinkStatus.ACTIVE;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Optimistic lock: concurrent edits fail instead of silently overwriting each other. */
    @Version
    private long version;

    protected Link() {}

    public Link(Long ownerId, String shortCode, String destinationUrl, boolean customAlias, Instant expiresAt) {
        this.ownerId = ownerId;
        this.shortCode = shortCode;
        this.destinationUrl = destinationUrl;
        this.customAlias = customAlias;
        this.expiresAt = expiresAt;
        this.createdAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS); // Postgres precision
        this.updatedAt = createdAt;
    }

    public boolean isExpired(Instant now) {
        return expiresAt != null && !expiresAt.isAfter(now);
    }

    public void changeDestination(String url) { this.destinationUrl = url; touch(); }
    public void changeExpiry(Instant expiresAt) { this.expiresAt = expiresAt; touch(); }
    public void disable() { this.status = LinkStatus.DISABLED; touch(); }
    public void delete() { this.status = LinkStatus.DELETED; touch(); }
    private void touch() { this.updatedAt = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS); }

    public Long getId() { return id; }
    public Long getOwnerId() { return ownerId; }
    public String getShortCode() { return shortCode; }
    public String getDestinationUrl() { return destinationUrl; }
    public boolean isCustomAlias() { return customAlias; }
    public LinkStatus getStatus() { return status; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public long getVersion() { return version; }
}
