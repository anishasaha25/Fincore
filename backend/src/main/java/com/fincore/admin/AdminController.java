package com.fincore.admin;

import com.fincore.banking.BankingProperties;
import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.identity.Principals;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Operations console reads (ADMIN and AUDITOR) and customer status changes (ADMIN). */
@Tag(name = "Admin · Operations")
@Validated
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    public record DayVolume(LocalDate day, long count, BigDecimal volume, long failed) {}
    public record Overview(long customers, long transactionsToday, BigDecimal volumeToday, long failedToday, BigDecimal successRate,
                           long openFlags, long pendingRefunds, long outboxPending, long outboxDead, List<DayVolume> last14Days) {}
    public record CustomerRow(long id, String fullName, String email, String role, String status, long accounts,
                              BigDecimal totalBalance, long openFlags, OffsetDateTime lockedUntil, OffsetDateTime createdAt) {}
    public record AccountRow(long id, String number, String kind, BigDecimal balance, String status) {}
    public record CustomerDetail(CustomerRow customer, List<AccountRow> accounts) {}
    public record TxnRow(UUID id, String ref, String kind, String status, String failureCode, BigDecimal amount,
                         String fromAccount, String toAccount, String customerName, long flags, OffsetDateTime createdAt) {}
    public record StatusChange(@NotNull @Pattern(regexp = "ACTIVE|SUSPENDED") String status) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final BankingProperties props;

    public AdminController(JdbcClient jdbc, AuditLog audit, BankingProperties props) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.props = props;
    }

    @GetMapping("/overview")
    public Overview overview() {
        String zone = props.businessZone().getId();
        record Today(long n, BigDecimal vol, long failed) {}
        Today t = jdbc.sql("""
                SELECT count(*) AS n, COALESCE(SUM(amount) FILTER (WHERE status IN ('SUCCESS','REVERSED')), 0) AS vol,
                       count(*) FILTER (WHERE status = 'FAILED') AS failed
                FROM transactions WHERE kind IN ('TRANSFER','TRADE','DEPOSIT')
                  AND created_at >= (now() AT TIME ZONE :z)::date::timestamp AT TIME ZONE :z
                """).param("z", zone).query(Today.class).single();
        List<DayVolume> days = jdbc.sql("""
                SELECT d::date AS day, count(t.id) AS count,
                       COALESCE(SUM(t.amount) FILTER (WHERE t.status IN ('SUCCESS','REVERSED')), 0) AS volume,
                       count(t.id) FILTER (WHERE t.status = 'FAILED') AS failed
                FROM generate_series((now() AT TIME ZONE :z)::date - 13, (now() AT TIME ZONE :z)::date, interval '1 day') d
                LEFT JOIN transactions t ON (t.created_at AT TIME ZONE :z)::date = d::date AND t.kind IN ('TRANSFER','TRADE','DEPOSIT')
                GROUP BY d ORDER BY d
                """).param("z", zone).query(DayVolume.class).list();
        long customers = count("SELECT count(*) FROM customers WHERE role = 'CUSTOMER'");
        BigDecimal rate = t.n() == 0 ? BigDecimal.valueOf(100) : BigDecimal.valueOf(100.0 * (t.n() - t.failed()) / t.n()).setScale(1, java.math.RoundingMode.HALF_EVEN);
        return new Overview(customers, t.n(), t.vol(), t.failed(), rate,
                count("SELECT count(*) FROM fraud_flags WHERE status IN ('OPEN','IN_REVIEW')"),
                count("SELECT count(*) FROM refund_requests WHERE status = 'PENDING'"),
                count("SELECT count(*) FROM outbox_events WHERE published_at IS NULL AND dead_at IS NULL"),
                count("SELECT count(*) FROM outbox_events WHERE dead_at IS NOT NULL"), days);
    }

    private static final String CUSTOMER_SQL = """
            SELECT c.id, c.full_name, c.email, c.role, c.status,
                   (SELECT count(*) FROM accounts a WHERE a.customer_id = c.id) AS accounts,
                   (SELECT COALESCE(SUM(balance), 0) FROM accounts a WHERE a.customer_id = c.id) AS total_balance,
                   (SELECT count(*) FROM fraud_flags f JOIN transactions t ON t.id = f.transaction_id
                     WHERE t.initiated_by = c.id AND f.status IN ('OPEN','IN_REVIEW')) AS open_flags,
                   c.locked_until, c.created_at
            FROM customers c
            """;

    @GetMapping("/customers")
    public List<CustomerRow> customers(@RequestParam(required = false) String q) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%";
        return jdbc.sql(CUSTOMER_SQL + """
                 WHERE c.role <> 'SYSTEM'
                   AND (CAST(:q AS VARCHAR) IS NULL OR lower(c.full_name) LIKE :q OR lower(c.email) LIKE :q)
                 ORDER BY c.id DESC LIMIT 200
                """).param("q", like).query(CustomerRow.class).list();
    }

    @GetMapping("/customers/{id}")
    public CustomerDetail customer(@PathVariable long id) {
        CustomerRow c = jdbc.sql(CUSTOMER_SQL + " WHERE c.id = :id AND c.role <> 'SYSTEM'").param("id", id).query(CustomerRow.class)
                .optional().orElseThrow(() -> ApiException.notFound("Customer"));
        List<AccountRow> accounts = jdbc.sql("SELECT id, number, kind, balance, status FROM accounts WHERE customer_id = :id ORDER BY id")
                .param("id", id).query(AccountRow.class).list();
        return new CustomerDetail(c, accounts);
    }

    @PostMapping("/customers/{id}/status")
    @Transactional
    public CustomerDetail setStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable long id, @Valid @RequestBody StatusChange s) {
        Actor actor = Principals.actor(jwt);
        if (actor.id() == id) throw ApiException.unprocessable("self-status", "You cannot change your own status");
        CustomerDetail before = customer(id);
        if ("ADMIN".equals(before.customer().role())) throw ApiException.unprocessable("staff-status", "Staff profiles are managed separately");
        jdbc.sql("UPDATE customers SET status = :s, updated_at = now() WHERE id = :id").param("s", s.status()).param("id", id).update();
        if ("SUSPENDED".equals(s.status())) {
            jdbc.sql("UPDATE refresh_tokens SET revoked_at = now() WHERE customer_id = :id AND revoked_at IS NULL").param("id", id).update();
        }
        audit.record(actor, "CUSTOMER.STATUS", "customer", Long.toString(id), Map.of("status", before.customer().status()), Map.of("status", s.status()));
        return customer(id);
    }

    /** Monitor: every money movement, newest first, keyset-paginated on (created_at, id). */
    @GetMapping("/transactions")
    public List<TxnRow> transactions(@RequestParam(required = false) String status, @RequestParam(required = false) String kind,
                                     @RequestParam(required = false) BigDecimal minAmount, @RequestParam(required = false) String q,
                                     @RequestParam(required = false) OffsetDateTime before,
                                     @RequestParam(defaultValue = "100") @Min(1) @Max(500) int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase() + "%";
        return jdbc.sql("""
                SELECT t.id, t.public_ref AS ref, t.kind, t.status, t.failure_code, t.amount,
                       sa.number AS from_account, da.number AS to_account, c.full_name AS customer_name,
                       (SELECT count(*) FROM fraud_flags f WHERE f.transaction_id = t.id) AS flags, t.created_at
                FROM transactions t
                JOIN accounts sa ON sa.id = t.source_account_id
                JOIN accounts da ON da.id = t.dest_account_id
                JOIN customers c ON c.id = t.initiated_by
                WHERE (CAST(:status AS VARCHAR) IS NULL OR t.status = :status)
                  AND (CAST(:kind AS VARCHAR) IS NULL OR t.kind = :kind)
                  AND (CAST(:min AS NUMERIC) IS NULL OR t.amount >= :min)
                  AND (CAST(:q AS VARCHAR) IS NULL OR lower(t.public_ref) LIKE :q OR lower(c.full_name) LIKE :q
                       OR sa.number LIKE upper(:q) OR da.number LIKE upper(:q))
                  AND (CAST(:before AS TIMESTAMPTZ) IS NULL OR t.created_at < :before)
                ORDER BY t.created_at DESC, t.id
                LIMIT :size
                """)
                .param("status", status).param("kind", kind).param("min", minAmount).param("q", like)
                .param("before", before).param("size", size)
                .query(TxnRow.class).list();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }
}
