package com.logapriya.redirectx.link;

/** Stored status. EXPIRED is not stored: it is derived from expires_at at read time. */
public enum LinkStatus { ACTIVE, DISABLED, DELETED }
