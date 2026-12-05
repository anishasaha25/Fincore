package com.fincore.events;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Local-mode delivery: hands the event straight to the handlers. Same outbox, same relay,
 * same idempotent handlers as Kafka mode; only the transport differs.
 */
@Component
@ConditionalOnProperty(name = "fincore.events.mode", havingValue = "inprocess", matchIfMissing = true)
public class InProcessEventPublisher implements EventPublisher {
    private final EventDispatcher dispatcher;

    public InProcessEventPublisher(EventDispatcher dispatcher) { this.dispatcher = dispatcher; }

    @Override
    public void publish(EventEnvelope event) {
        dispatcher.dispatch(event);
    }

    @Override
    public String mode() { return "inprocess"; }
}
