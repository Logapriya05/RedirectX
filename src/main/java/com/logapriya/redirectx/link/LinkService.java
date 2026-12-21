package com.logapriya.redirectx.link;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.logapriya.redirectx.common.ApiException;
import com.logapriya.redirectx.common.AppProperties;
import com.logapriya.redirectx.common.AuditLog;
import com.logapriya.redirectx.link.LinkDtos.CreateLinkRequest;
import com.logapriya.redirectx.link.LinkDtos.LinkResponse;
import com.logapriya.redirectx.link.LinkDtos.PageResponse;
import com.logapriya.redirectx.link.LinkDtos.UpdateLinkRequest;

import io.micrometer.core.instrument.MeterRegistry;

@Service
public class LinkService {

    private static final Logger log = LoggerFactory.getLogger(LinkService.class);
    static final String SHORT_CODE_CONSTRAINT = "uq_links_short_code";
    private static final int MAX_PAGE_SIZE = 100;

    private final LinkRepository links;
    private final ShortCodeGenerator generator;
    private final UrlPolicy urlPolicy;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final AppProperties props;
    private final MeterRegistry metrics;
    private final JdbcTemplate jdbc;
    private final AuditLog audit;

    public LinkService(LinkRepository links, ShortCodeGenerator generator, UrlPolicy urlPolicy,
                       TransactionTemplate tx, ApplicationEventPublisher events, AppProperties props,
                       MeterRegistry metrics, JdbcTemplate jdbc, AuditLog audit) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.links = links;
        this.generator = generator;
        this.urlPolicy = urlPolicy;
        this.tx = tx;
        this.events = events;
        this.props = props;
        this.metrics = metrics;
    }

    /**
     * Collision-safe creation. Each attempt is its own transaction because a failed INSERT
     * marks the transaction rollback-only. The unique constraint is the arbiter: we never
     * "check then insert" (that races). Generated codes retry up to maxAttempts; a taken
     * custom alias fails immediately with 409.
     */
    public LinkResponse create(long ownerId, CreateLinkRequest req) {
        String destination = urlPolicy.validateDestination(req.destinationUrl());
        Instant now = Instant.now();
        if (req.expiresAt() != null && !req.expiresAt().isAfter(now)) {
            throw ApiException.badRequest("invalid_expiry", "expiresAt must be in the future");
        }
        boolean custom = req.customAlias() != null && !req.customAlias().isBlank();
        String alias = custom ? urlPolicy.validateAlias(req.customAlias().trim()) : null;

        int maxAttempts = custom ? 1 : props.shortcode().maxAttempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            String code = custom ? alias : generator.next();
            try {
                Link saved = tx.execute(s -> {
                    enforceQuota(ownerId);
                    Link l = links.saveAndFlush(new Link(ownerId, code, destination, custom, req.expiresAt()));
                    audit.record(ownerId, "LINK_CREATED", l.getId(), null);
                    return l;
                });
                if (attempt > 1) metrics.counter("redirectx.shortcode.retries").increment(attempt - 1);
                return toResponse(saved);
            } catch (DataIntegrityViolationException e) {
                if (!isShortCodeConflict(e)) throw e;
                if (custom) {
                    throw new ApiException(HttpStatus.CONFLICT, "alias_taken", "This alias is already in use");
                }
                metrics.counter("redirectx.shortcode.collisions").increment();
                log.warn("Short code collision on attempt {}/{}", attempt, maxAttempts);
            }
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "code_generation_failed",
                "Could not allocate a unique short code, please retry");
    }

    /**
     * Locks the owner's user row, so concurrent creates by the same user serialise on it and the
     * count below cannot be raced past the limit. Other users are not blocked.
     */
    private void enforceQuota(long ownerId) {
        int max = props.quota().maxLinksPerUser();
        if (max <= 0) return;
        jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE", Long.class, ownerId);
        Long count = jdbc.queryForObject("SELECT count(*) FROM links WHERE owner_id = ? AND status <> 'DELETED'", Long.class, ownerId);
        if (count != null && count >= max) {
            throw new ApiException(HttpStatus.FORBIDDEN, "quota_exceeded",
                    "Link quota reached (" + max + "). Delete unused links to create new ones.");
        }
    }

    static boolean isShortCodeConflict(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConstraintViolationException cve
                    && SHORT_CODE_CONSTRAINT.equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            if (t.getMessage() != null && t.getMessage().contains(SHORT_CODE_CONSTRAINT)) return true;
        }
        return false;
    }

    @Transactional(readOnly = true)
    public PageResponse<LinkResponse> list(long ownerId, int page, int size, String statusFilter, String sort) {
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Sort order = switch (sort == null ? "createdAt,desc" : sort) {
            case "createdAt,asc" -> Sort.by("createdAt").ascending();
            case "expiresAt,asc" -> Sort.by(Sort.Order.asc("expiresAt").nullsLast());
            case "expiresAt,desc" -> Sort.by(Sort.Order.desc("expiresAt").nullsLast());
            case "createdAt,desc" -> Sort.by("createdAt").descending();
            default -> throw ApiException.badRequest("invalid_sort",
                    "sort must be one of createdAt,desc | createdAt,asc | expiresAt,asc | expiresAt,desc");
        };
        Specification<Link> spec = ownedBy(ownerId).and(statusSpec(statusFilter, Instant.now()));
        Page<Link> result = links.findAll(spec, PageRequest.of(Math.max(page, 0), safeSize, order.and(Sort.by("id"))));
        List<LinkResponse> items = new ArrayList<>();
        result.forEach(l -> items.add(toResponse(l)));
        return new PageResponse<>(items, result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    private static Specification<Link> ownedBy(long ownerId) {
        return (root, q, cb) -> cb.and(
                cb.equal(root.get("ownerId"), ownerId),
                cb.notEqual(root.get("status"), LinkStatus.DELETED));
    }

    private static Specification<Link> statusSpec(String filter, Instant now) {
        if (filter == null || filter.isBlank()) return (root, q, cb) -> cb.conjunction();
        return switch (filter.toUpperCase()) {
            case "ACTIVE" -> (root, q, cb) -> cb.and(cb.equal(root.get("status"), LinkStatus.ACTIVE),
                    cb.or(cb.isNull(root.get("expiresAt")), cb.greaterThan(root.get("expiresAt"), now)));
            case "EXPIRED" -> (root, q, cb) -> cb.and(cb.equal(root.get("status"), LinkStatus.ACTIVE),
                    cb.lessThanOrEqualTo(root.get("expiresAt"), now));
            case "DISABLED" -> (root, q, cb) -> cb.equal(root.get("status"), LinkStatus.DISABLED);
            default -> throw ApiException.badRequest("invalid_status", "status must be ACTIVE, EXPIRED or DISABLED");
        };
    }

    /** Ownership check: another user's link is reported as 404, so ids cannot be probed. */
    @Transactional(readOnly = true)
    public Link getOwned(long ownerId, long linkId) {
        return links.findByIdAndOwnerId(linkId, ownerId)
                .filter(l -> l.getStatus() != LinkStatus.DELETED)
                .orElseThrow(() -> ApiException.notFound("Link"));
    }

    @Transactional(readOnly = true)
    public LinkResponse get(long ownerId, long linkId) {
        return toResponse(getOwned(ownerId, linkId));
    }

    @Transactional
    public LinkResponse update(long ownerId, long linkId, UpdateLinkRequest req) {
        Link link = getOwned(ownerId, linkId);
        audit.record(ownerId, "LINK_UPDATED", linkId, null);
        if (req.destinationUrl() != null) {
            link.changeDestination(urlPolicy.validateDestination(req.destinationUrl()));
        }
        if (Boolean.TRUE.equals(req.clearExpiry())) {
            link.changeExpiry(null);
        } else if (req.expiresAt() != null) {
            if (!req.expiresAt().isAfter(Instant.now())) {
                throw ApiException.badRequest("invalid_expiry", "expiresAt must be in the future");
            }
            link.changeExpiry(req.expiresAt());
        }
        return saveAndNotify(link);
    }

    @Transactional
    public LinkResponse disable(long ownerId, long linkId) {
        Link link = getOwned(ownerId, linkId);
        link.disable();
        audit.record(ownerId, "LINK_DISABLED", linkId, null);
        return saveAndNotify(link);
    }

    /** Moderation: disables any user's link. Caller must be an admin (enforced by SecurityConfig). */
    @Transactional
    public void adminDisable(long adminId, long linkId, String reason) {
        Link link = links.findById(linkId).orElseThrow(() -> ApiException.notFound("Link"));
        if (link.getStatus() == LinkStatus.ACTIVE) {
            link.disable();
            saveAndNotify(link);
        }
        audit.record(adminId, "LINK_DISABLED_BY_ADMIN", linkId, reason);
    }

    /** Soft delete: the row and its code stay, so the code can never be reissued to another owner. */
    @Transactional
    public void delete(long ownerId, long linkId) {
        Link link = getOwned(ownerId, linkId);
        link.delete();
        audit.record(ownerId, "LINK_DELETED", linkId, null);
        saveAndNotify(link);
    }

    private LinkResponse saveAndNotify(Link link) {
        try {
            Link saved = links.saveAndFlush(link); // flush bumps @Version now, so the event carries it
            events.publishEvent(new LinkChangedEvent(saved));
            return toResponse(saved);
        } catch (ObjectOptimisticLockingFailureException e) {
            throw new ApiException(HttpStatus.CONFLICT, "concurrent_modification", "Link was modified concurrently, retry");
        }
    }

    LinkResponse toResponse(Link l) {
        String effective = l.getStatus() == LinkStatus.ACTIVE && l.isExpired(Instant.now())
                ? "EXPIRED" : l.getStatus().name();
        return new LinkResponse(l.getId(), l.getShortCode(), shortUrl(l.getShortCode()), l.getDestinationUrl(),
                l.isCustomAlias(), l.getStatus().name(), effective, l.getExpiresAt(), l.getCreatedAt(), l.getUpdatedAt());
    }

    public String shortUrl(String code) {
        return props.publicBaseUrl().replaceAll("/+$", "") + "/r/" + code;
    }
}
