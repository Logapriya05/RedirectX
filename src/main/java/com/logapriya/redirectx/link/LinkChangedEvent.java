package com.logapriya.redirectx.link;

/** Published inside the transaction; the cache listener acts only after commit. */
public record LinkChangedEvent(Link link) {}
