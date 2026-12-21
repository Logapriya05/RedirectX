package com.logapriya.redirectx.analytics;

/**
 * Where the outbox publisher delivers events. Must throw if delivery is not confirmed, so the
 * outbox row stays pending and is retried.
 */
public interface ClickEventTransport {
    void publish(String key, String payload) throws Exception;
}
