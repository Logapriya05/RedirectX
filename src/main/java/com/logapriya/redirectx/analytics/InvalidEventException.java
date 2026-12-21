package com.logapriya.redirectx.analytics;

/** A message that can never be processed (bad JSON, unknown schema). Not retried; goes to the DLT. */
public class InvalidEventException extends RuntimeException {
    public InvalidEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
