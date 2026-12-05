package com.fincore.events;

/** Delivers an outbox event. Throwing means "not delivered": the relay will retry. */
public interface EventPublisher {
    void publish(EventEnvelope event) throws Exception;

    String mode();
}
