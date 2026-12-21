package com.logapriya.redirectx.redirect;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.logapriya.redirectx.link.LinkChangedEvent;

/** Updates Redis only after the DB transaction commits, so a rolled-back edit never reaches the cache. */
@Component
public class LinkCacheSync {

    private final LinkCache cache;

    public LinkCacheSync(LinkCache cache) {
        this.cache = cache;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onLinkChanged(LinkChangedEvent event) {
        cache.publishState(event.link().getShortCode(), CachedLink.of(event.link()));
    }
}
