package com.logapriya.redirectx.analytics;

import java.util.Set;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

@Component
public class ClickEventCodec {

    private static final Set<String> DEVICES = Set.of("mobile", "desktop", "tablet", "bot", "other");
    private final ObjectMapper mapper;

    public ClickEventCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public String encode(ClickEvent e) {
        try {
            return mapper.writeValueAsString(e);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** Parses and validates; anything unusable becomes InvalidEventException (poison message). */
    public ClickEvent decode(String json) {
        ClickEvent e;
        try {
            e = mapper.readValue(json, ClickEvent.class);
        } catch (Exception ex) {
            throw new InvalidEventException("Unparseable click event", ex);
        }
        if (e.schemaVersion() != ClickEvent.CURRENT_VERSION) {
            throw new InvalidEventException("Unsupported schemaVersion " + e.schemaVersion(), null);
        }
        if (e.eventId() == null || e.linkId() <= 0 || e.occurredAt() == null || e.visitorKey() == null
                || e.deviceCategory() == null || !DEVICES.contains(e.deviceCategory())) {
            throw new InvalidEventException("Click event is missing required fields", null);
        }
        return e;
    }
}
