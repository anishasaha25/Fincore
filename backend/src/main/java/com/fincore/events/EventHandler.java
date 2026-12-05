package com.fincore.events;

/**
 * A consumer of domain events. Delivery is at-least-once in both modes, so every handler
 * must be idempotent (see processed_events).
 */
public interface EventHandler {
    String name();

    boolean accepts(String eventType);

    void handle(EventEnvelope event);
}
