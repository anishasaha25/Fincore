package com.fincore.payments;

import com.fincore.common.ApiException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotency keys live in the same transaction as the money movement they guard.
 *
 * <p>Concurrency: two requests with the same key both run {@code INSERT … ON CONFLICT DO NOTHING}.
 * PostgreSQL makes the second one wait on the unique index until the first commits or rolls back.
 * If the first commits, the second inserts nothing and reads the stored response; if it rolls
 * back, the second's insert succeeds and it processes the request itself. There is no window
 * where both proceed.
 */
@Component
public class IdempotencyStore {
    public record Stored(String requestHash, Integer status, String body) {}

    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9_-]{8,64}$");
    private final JdbcClient jdbc;

    public IdempotencyStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    public static String validate(String key) {
        if (key == null || !KEY.matcher(key).matches()) {
            throw ApiException.badRequest("idempotency-key-required",
                    "Idempotency-Key header is required: 8 to 64 characters of A-Z, a-z, 0-9, '-' or '_'");
        }
        return key;
    }

    /** @return empty if this request now owns the key; otherwise the previously stored outcome. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Stored> claim(long customerId, String key, String requestHash) {
        int inserted = jdbc.sql("""
                INSERT INTO idempotency_keys (customer_id, idem_key, request_hash) VALUES (:c, :k, :h)
                ON CONFLICT (customer_id, idem_key) DO NOTHING
                """)
                .param("c", customerId).param("k", key).param("h", requestHash).update();
        if (inserted == 1) return Optional.empty();

        Stored s = jdbc.sql("SELECT request_hash, response_status AS status, response_body AS body FROM idempotency_keys WHERE customer_id = :c AND idem_key = :k")
                .param("c", customerId).param("k", key).query(Stored.class).single();
        if (!s.requestHash().equals(requestHash)) {
            throw ApiException.unprocessable("idempotency-key-reused",
                    "This Idempotency-Key was already used with a different request body");
        }
        if (s.status() == null) {
            // Only reachable if the owner is still running in another transaction that has not
            // yet stored its result, which the unique-index wait above prevents. Kept as a guard.
            throw ApiException.conflict("request-in-progress", "A request with this key is still being processed");
        }
        return Optional.of(s);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void complete(long customerId, String key, UUID txnId, int status, String body) {
        jdbc.sql("""
                UPDATE idempotency_keys SET transaction_id = :t, response_status = :s, response_body = :b
                WHERE customer_id = :c AND idem_key = :k
                """)
                .param("t", txnId).param("s", status).param("b", body).param("c", customerId).param("k", key)
                .update();
    }
}
