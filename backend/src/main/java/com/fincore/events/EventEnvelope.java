package com.fincore.events;

import java.util.UUID;

/** One committed domain event, as read from the outbox or a Kafka record. */
public record EventEnvelope(UUID id, String aggregateId, String type, String payload, String correlationId) {}
