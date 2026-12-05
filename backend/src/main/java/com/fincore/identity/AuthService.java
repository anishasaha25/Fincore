package com.fincore.identity;

import com.fincore.common.ApiException;
import com.fincore.identity.CustomerRepository.Customer;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {
    private static final Logger log = LoggerFactory.getLogger(AuthService.class);
    private static final ApiException BAD_CREDENTIALS =
            new ApiException(HttpStatus.UNAUTHORIZED, "invalid-credentials", "Invalid credentials or account temporarily locked");

    private final CustomerRepository customers;
    private final PasswordEncoder encoder;
    private final TokenService tokens;
    private final JdbcClient jdbc;
    private final SecurityProperties props;
    /** Used to spend the same time when the e-mail is unknown, so timing does not reveal accounts. */
    private final String dummyHash;

    public AuthService(CustomerRepository customers, PasswordEncoder encoder, TokenService tokens,
                       JdbcClient jdbc, SecurityProperties props) {
        this.customers = customers;
        this.encoder = encoder;
        this.tokens = tokens;
        this.jdbc = jdbc;
        this.props = props;
        this.dummyHash = encoder.encode("timing-equaliser-not-a-password");
    }

    @Transactional
    public long register(String email, String password, String fullName) {
        if (customers.emailExists(email)) {
            throw ApiException.conflict("email-taken", "An account with this e-mail already exists");
        }
        long id = customers.insert(email.trim(), encoder.encode(password), fullName.trim(), "CUSTOMER");
        log.info("customer registered id={} email={}", id, email);
        return id;
    }

    /**
     * noRollbackFor: a failed attempt must still commit the incremented failure counter,
     * otherwise brute-force attempts would never trigger the lockout.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public TokenService.Tokens login(String email, String password) {
        Instant now = Instant.now();
        Customer c = customers.findByEmailForUpdate(email).orElse(null);
        if (c == null) {
            encoder.matches(password, dummyHash);
            throw BAD_CREDENTIALS;
        }
        if (c.lockedAt(now) || !"ACTIVE".equals(c.status())) {
            throw BAD_CREDENTIALS;
        }
        if (!encoder.matches(password, c.passwordHash())) {
            int failures = c.failedLogins() + 1;
            Instant lock = failures >= props.maxFailedLogins() ? now.plus(props.lockout()) : null;
            customers.recordFailure(c.id(), lock != null ? 0 : failures, lock);
            if (lock != null) log.warn("login lockout id={}", c.id());
            throw BAD_CREDENTIALS;
        }
        customers.resetFailures(c.id());
        return tokens.issue(c.id(), c.role());
    }

    /** Rotation with reuse detection: presenting an already-rotated token revokes the whole family. */
    @Transactional(noRollbackFor = ApiException.class)
    public TokenService.Tokens refresh(String refreshToken) {
        record Row(long id, long customerId, OffsetDateTime expiresAt, OffsetDateTime revokedAt) {}
        Row row = jdbc.sql("SELECT id, customer_id, expires_at, revoked_at FROM refresh_tokens WHERE token_hash = :h FOR UPDATE")
                .param("h", TokenService.sha256(refreshToken)).query(Row.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid-refresh-token", "Refresh token is not valid"));
        if (row.revokedAt() != null) {
            jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE customer_id = :c AND revoked_at IS NULL")
                    .param("c", row.customerId()).update();
            log.warn("refresh token reuse detected customer={}", row.customerId());
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid-refresh-token", "Refresh token is not valid");
        }
        if (row.expiresAt().toInstant().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid-refresh-token", "Refresh token is not valid");
        }
        Customer c = customers.findById(row.customerId()).filter(x -> "ACTIVE".equals(x.status()))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid-refresh-token", "Refresh token is not valid"));
        TokenService.Tokens next = tokens.issue(c.id(), c.role());
        jdbc.sql("""
                UPDATE refresh_tokens SET revoked_at = :now,
                       replaced_by = (SELECT id FROM refresh_tokens WHERE token_hash = :nh)
                WHERE id = :id
                """)
                .param("now", Timestamp.from(Instant.now())).param("nh", TokenService.sha256(next.refreshToken())).param("id", row.id())
                .update();
        return next;
    }
}
