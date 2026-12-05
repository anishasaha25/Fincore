package com.fincore.fraud;

import java.time.Duration;
import java.time.Instant;

/**
 * Sliding-window counter of outgoing transfers per account. Recording is idempotent on
 * {@code eventId}: a redelivered event does not count twice.
 */
public interface VelocityStore {
    /** Records the event at {@code at}, drops entries older than the window, returns the count left. */
    long recordAndCount(String account, String eventId, Instant at, Duration window);
}
