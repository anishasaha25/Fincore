package com.fincore.fraud;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Local-mode stand-in for {@link RedisVelocityStore} with identical semantics (single JVM only). */
@Component
@ConditionalOnProperty(name = "fincore.fraud.velocity-store", havingValue = "memory", matchIfMissing = true)
public class InMemoryVelocityStore implements VelocityStore {
    private final Map<String, TreeMap<String, Long>> byAccount = new ConcurrentHashMap<>();

    @Override
    public long recordAndCount(String account, String eventId, Instant at, Duration window) {
        TreeMap<String, Long> events = byAccount.computeIfAbsent(account, k -> new TreeMap<>());
        synchronized (events) {
            long now = at.toEpochMilli(), from = now - window.toMillis();
            events.put(eventId, now);
            events.values().removeIf(t -> t < from);
            return events.values().stream().filter(t -> t >= from && t <= now).count();
        }
    }
}
