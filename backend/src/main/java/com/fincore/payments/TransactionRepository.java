package com.fincore.payments;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class TransactionRepository {
    public record Txn(UUID id, String publicRef, String kind, long initiatedBy, long sourceAccountId, long destAccountId,
                      BigDecimal amount, String currency, String reference, PaymentStatus status, String failureCode,
                      UUID reversesId, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record StatusChange(String fromStatus, String toStatus, String note, OffsetDateTime at) {}

    private static final String COLS = """
            id, public_ref, kind, initiated_by, source_account_id, dest_account_id, amount, currency,
            reference, status, failure_code, reverses_id, created_at, updated_at""";

    private final JdbcClient jdbc;

    public TransactionRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public void insert(UUID id, String ref, String kind, long by, long src, long dst, BigDecimal amount,
                       String currency, String reference, UUID reversesId) {
        jdbc.sql("""
                INSERT INTO transactions (id, public_ref, kind, initiated_by, source_account_id, dest_account_id,
                                          amount, currency, reference, status, reverses_id)
                VALUES (:id, :ref, :kind, :by, :src, :dst, :amt, :cur, :reference, 'INITIATED', :rev)
                """)
                .param("id", id).param("ref", ref).param("kind", kind).param("by", by).param("src", src)
                .param("dst", dst).param("amt", amount).param("cur", currency).param("reference", reference)
                .param("rev", reversesId)
                .update();
        history(id, null, PaymentStatus.INITIATED, null);
    }

    /** Compare-and-set transition. Throws if the row is not in {@code from}. */
    public void transition(UUID id, PaymentStatus from, PaymentStatus to, String failureCode, String note) {
        if (!from.canMoveTo(to)) {
            throw new IllegalStateException("illegal transition " + from + " -> " + to);
        }
        int n = jdbc.sql("""
                UPDATE transactions SET status = :to, failure_code = :fc, updated_at = now()
                WHERE id = :id AND status = :from
                """)
                .param("to", to.name()).param("fc", failureCode).param("id", id).param("from", from.name())
                .update();
        if (n != 1) {
            throw new IllegalStateException("transaction " + id + " was not in status " + from);
        }
        history(id, from, to, note);
    }

    private void history(UUID id, PaymentStatus from, PaymentStatus to, String note) {
        jdbc.sql("INSERT INTO transaction_status_history (transaction_id, from_status, to_status, note) VALUES (:id, :f, :t, :n)")
                .param("id", id).param("f", from == null ? null : from.name()).param("t", to.name()).param("n", note)
                .update();
    }

    public Optional<Txn> find(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM transactions WHERE id = :id").param("id", id).query(Txn.class).optional();
    }

    public Optional<Txn> lock(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM transactions WHERE id = :id FOR NO KEY UPDATE").param("id", id).query(Txn.class).optional();
    }

    /** Settled outgoing transfers today. Served by the partial index ix_txn_limit_window. */
    public BigDecimal outgoingSince(long sourceAccountId, OffsetDateTime since) {
        return jdbc.sql("""
                SELECT COALESCE(SUM(amount), 0) FROM transactions
                WHERE source_account_id = :src AND created_at >= :since AND status = 'SUCCESS' AND kind = 'TRANSFER'
                """)
                .param("src", sourceAccountId).param("since", since).query(BigDecimal.class).single();
    }

    public List<StatusChange> history(UUID id) {
        return jdbc.sql("SELECT from_status, to_status, note, at FROM transaction_status_history WHERE transaction_id = :id ORDER BY id")
                .param("id", id).query(StatusChange.class).list();
    }

    public List<Txn> recentVisibleTo(long customerId, int limit) {
        return jdbc.sql("SELECT " + COLS + """
                 FROM transactions t
                WHERE t.source_account_id IN (SELECT id FROM accounts WHERE customer_id = :c)
                   OR t.dest_account_id   IN (SELECT id FROM accounts WHERE customer_id = :c)
                ORDER BY t.created_at DESC
                LIMIT :lim
                """)
                .param("c", customerId).param("lim", limit).query(Txn.class).list();
    }

    public void ledgerEntry(UUID txnId, long accountId, String direction, BigDecimal amount, BigDecimal balanceAfter) {
        jdbc.sql("""
                INSERT INTO ledger_entries (transaction_id, account_id, direction, amount, balance_after)
                VALUES (:t, :a, :d, :amt, :bal)
                """)
                .param("t", txnId).param("a", accountId).param("d", direction).param("amt", amount).param("bal", balanceAfter)
                .update();
    }
}
