package com.logapriya.redirectx.analytics;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Where the outbox publisher delivers events. A message counts as delivered only when the
 * transport confirms it; everything else is reported as failed and stays pending for retry.
 */
public interface ClickEventTransport {

    record Message(long id, String key, String payload) {}

    record Result(Set<Long> delivered, Map<Long, String> failed) {}

    Result publish(List<Message> batch);
}
