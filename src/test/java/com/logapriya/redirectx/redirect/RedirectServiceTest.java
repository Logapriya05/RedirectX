package com.logapriya.redirectx.redirect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.logapriya.redirectx.link.LinkRepository;
import com.logapriya.redirectx.link.LinkStatus;
import com.logapriya.redirectx.redirect.LinkCache.Lookup;
import com.logapriya.redirectx.redirect.LinkCache.Outcome;
import com.logapriya.redirectx.redirect.RedirectService.Result;

class RedirectServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-21T12:00:00Z");
    private final LinkCache cache = mock(LinkCache.class);
    private final LinkRepository repo = mock(LinkRepository.class);
    private final RedirectService service = new RedirectService(cache, repo, Clock.fixed(NOW, ZoneOffset.UTC));

    private static CachedLink link(LinkStatus s, Instant expiresAt) {
        return new CachedLink(1, "https://example.com", s, expiresAt, 0);
    }

    private static com.logapriya.redirectx.link.Link activeEntity() {
        var l = mock(com.logapriya.redirectx.link.Link.class);
        when(l.getId()).thenReturn(1L);
        when(l.getDestinationUrl()).thenReturn("https://example.com");
        when(l.getStatus()).thenReturn(LinkStatus.ACTIVE);
        return l;
    }

    @Test
    void decidesByStatusAndExpiry() {
        assertThat(RedirectService.decide(link(LinkStatus.ACTIVE, null), NOW)).isEqualTo(Result.REDIRECT);
        assertThat(RedirectService.decide(link(LinkStatus.ACTIVE, NOW.plusSeconds(1)), NOW)).isEqualTo(Result.REDIRECT);
        assertThat(RedirectService.decide(link(LinkStatus.ACTIVE, NOW), NOW)).isEqualTo(Result.GONE_EXPIRED);
        assertThat(RedirectService.decide(link(LinkStatus.DISABLED, null), NOW)).isEqualTo(Result.GONE_DISABLED);
        assertThat(RedirectService.decide(link(LinkStatus.DELETED, null), NOW)).isEqualTo(Result.NOT_FOUND);
    }

    @Test
    void malformedCodeNeverTouchesCacheOrDb() {
        assertThat(service.resolve("bad code!").result()).isEqualTo(Result.MALFORMED);
        assertThat(service.resolve("x".repeat(33)).result()).isEqualTo(Result.MALFORMED);
        verifyNoInteractions(cache, repo);
    }

    @Test
    void cachedButExpiredEntryDoesNotRedirect() {
        when(cache.get("abc")).thenReturn(new Lookup(Outcome.HIT, link(LinkStatus.ACTIVE, NOW.minusSeconds(5))));
        assertThat(service.resolve("abc").result()).isEqualTo(Result.GONE_EXPIRED);
        verifyNoInteractions(repo);
    }

    @Test
    void redisErrorFallsBackToDatabaseWithoutRepopulating() {
        when(cache.get("abc")).thenReturn(new Lookup(Outcome.ERROR, null));
        var entity = activeEntity();
        when(repo.findByShortCode("abc")).thenReturn(Optional.of(entity));
        assertThat(service.resolve("abc").result()).isEqualTo(Result.REDIRECT);
        verify(cache, never()).populate(anyString(), any());
    }

    @Test
    void missPopulatesCacheAndUnknownIs404() {
        when(cache.get(anyString())).thenReturn(new Lookup(Outcome.MISS, null));
        var entity = activeEntity();
        when(repo.findByShortCode("abc")).thenReturn(Optional.of(entity));
        when(repo.findByShortCode("nope")).thenReturn(Optional.empty());
        assertThat(service.resolve("abc").result()).isEqualTo(Result.REDIRECT);
        verify(cache).populate(anyString(), any());
        assertThat(service.resolve("nope").result()).isEqualTo(Result.NOT_FOUND);
    }
}
