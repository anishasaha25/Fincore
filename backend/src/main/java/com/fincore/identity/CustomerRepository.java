package com.fincore.identity;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class CustomerRepository {
    public record Customer(long id, String email, String passwordHash, String fullName, String role,
                           String status, int failedLogins, OffsetDateTime lockedUntil) {
        public boolean lockedAt(Instant now) { return lockedUntil != null && lockedUntil.toInstant().isAfter(now); }
    }

    private final JdbcClient jdbc;

    public CustomerRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public long insert(String email, String hash, String name, String role) {
        return jdbc.sql("""
                INSERT INTO customers (email, password_hash, full_name, role)
                VALUES (:email, :hash, :name, :role) RETURNING id
                """)
                .param("email", email).param("hash", hash).param("name", name).param("role", role)
                .query(Long.class).single();
    }

    public boolean emailExists(String email) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM customers WHERE lower(email) = lower(:e))")
                .param("e", email).query(Boolean.class).single();
    }

    /** Row lock so concurrent wrong-password attempts count correctly toward lockout. */
    public Optional<Customer> findByEmailForUpdate(String email) {
        return jdbc.sql("""
                SELECT id, email, password_hash, full_name, role, status, failed_logins, locked_until
                FROM customers WHERE lower(email) = lower(:e) AND role <> 'SYSTEM' FOR UPDATE
                """).param("e", email).query(Customer.class).optional();
    }

    public Optional<Customer> findById(long id) {
        return jdbc.sql("""
                SELECT id, email, password_hash, full_name, role, status, failed_logins, locked_until
                FROM customers WHERE id = :id
                """).param("id", id).query(Customer.class).optional();
    }

    public void recordFailure(long id, int failures, Instant lockUntil) {
        jdbc.sql("UPDATE customers SET failed_logins = :f, locked_until = :l, updated_at = now() WHERE id = :id")
                .param("f", failures).param("l", lockUntil == null ? null : java.sql.Timestamp.from(lockUntil)).param("id", id).update();
    }

    public void resetFailures(long id) {
        jdbc.sql("UPDATE customers SET failed_logins = 0, locked_until = NULL, updated_at = now() WHERE id = :id AND failed_logins > 0")
                .param("id", id).update();
    }
}
