package com.fincore.recon;

import com.fincore.common.Actor;
import com.fincore.common.ApiException;
import com.fincore.common.AuditLog;
import com.fincore.banking.BankingProperties;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReconService {
    public static final int TOLERANCE_DAYS = 2;

    public record RunView(long id, long accountId, String accountNumber, String fileName, int rowCount, int matchedExact,
                          int matchedFuzzy, int unmatched, int duplicates, int missingFromStatement, Long durationMs,
                          LocalDate periodFrom, LocalDate periodTo, String startedBy, OffsetDateTime createdAt) {}
    public record LineView(int lineNo, LocalDate valueDate, BigDecimal amount, String reference, String outcome,
                           UUID transactionId, String ref, String note) {}
    public record MissingView(UUID transactionId, String ref, LocalDate date, BigDecimal amount, String kind) {}

    private static final String RUN_SQL = """
            SELECT r.id, r.account_id, a.number AS account_number, r.file_name, r.row_count, r.matched_exact, r.matched_fuzzy,
                   r.unmatched, r.duplicates, r.missing_from_statement, r.duration_ms, r.period_from, r.period_to,
                   c.full_name AS started_by, r.created_at
            FROM recon_runs r JOIN accounts a ON a.id = r.account_id JOIN customers c ON c.id = r.started_by
            """;

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final AuditLog audit;
    private final BankingProperties banking;

    public ReconService(JdbcClient jdbc, JdbcTemplate template, AuditLog audit, BankingProperties banking) {
        this.jdbc = jdbc;
        this.template = template;
        this.audit = audit;
        this.banking = banking;
    }

    @Transactional
    public RunView run(Actor actor, long accountId, String fileName, byte[] content) {
        long started = System.nanoTime();
        jdbc.sql("SELECT id FROM accounts WHERE id = :a AND kind <> 'SYSTEM'").param("a", accountId).query(Long.class)
                .optional().orElseThrow(() -> ApiException.notFound("Account"));
        List<StatementParser.Line> lines = StatementParser.parse(new ByteArrayInputStream(content));
        LocalDate from = lines.stream().map(StatementParser.Line::date).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = lines.stream().map(StatementParser.Line::date).max(Comparator.naturalOrder()).orElseThrow();

        List<Matcher.Candidate> candidates = candidates(accountId, from.minusDays(TOLERANCE_DAYS), to.plusDays(TOLERANCE_DAYS));
        List<Matcher.Result> results = Matcher.match(lines, candidates, TOLERANCE_DAYS);

        Map<String, Long> counts = results.stream().collect(java.util.stream.Collectors.groupingBy(Matcher.Result::outcome, java.util.stream.Collectors.counting()));
        long runId = jdbc.sql("""
                INSERT INTO recon_runs (account_id, file_name, file_sha256, row_count, matched_exact, matched_fuzzy, unmatched,
                                        duplicates, started_by, period_from, period_to)
                VALUES (:a, :f, :h, :n, :e, :z, :u, :d, :by, :pf, :pt) RETURNING id
                """)
                .param("a", accountId).param("f", fileName).param("h", sha256(content))
                .param("n", lines.size()).param("e", counts.getOrDefault("EXACT", 0L)).param("z", counts.getOrDefault("FUZZY", 0L))
                .param("u", counts.getOrDefault("UNMATCHED", 0L)).param("d", counts.getOrDefault("DUPLICATE", 0L))
                .param("by", actor.id()).param("pf", from).param("pt", to)
                .query(Long.class).single();

        // One round trip per 1,000 rows instead of one per row.
        template.batchUpdate("""
                INSERT INTO recon_lines (run_id, line_no, value_date, amount, reference, outcome, transaction_id, note)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, results, 1000, (ps, r) -> {
            ps.setLong(1, runId);
            ps.setInt(2, r.line().lineNo());
            ps.setObject(3, r.line().date());
            ps.setBigDecimal(4, r.line().amount());
            ps.setString(5, r.line().reference());
            ps.setString(6, r.outcome());
            ps.setObject(7, r.transactionId());
            ps.setString(8, r.note());
        });

        int missing = missing(runId).size();
        long ms = (System.nanoTime() - started) / 1_000_000;
        jdbc.sql("UPDATE recon_runs SET duration_ms = :ms, missing_from_statement = :m WHERE id = :id")
                .param("ms", ms).param("m", missing).param("id", runId).update();
        RunView view = get(runId);
        audit.record(actor, "RECON.RUN", "recon_run", Long.toString(runId), null,
                Map.of("rows", view.rowCount(), "exact", view.matchedExact(), "fuzzy", view.matchedFuzzy(),
                        "unmatched", view.unmatched(), "duplicates", view.duplicates(), "durationMs", ms));
        return view;
    }

    /** Ledger entries for the account in the window, signed from the account's point of view. */
    List<Matcher.Candidate> candidates(long accountId, LocalDate from, LocalDate to) {
        return jdbc.sql("""
                SELECT t.id AS transaction_id, t.public_ref AS ref,
                       (le.created_at AT TIME ZONE :zone)::date AS date,
                       CASE le.direction WHEN 'CREDIT' THEN le.amount ELSE -le.amount END AS signed_amount
                FROM ledger_entries le JOIN transactions t ON t.id = le.transaction_id
                WHERE le.account_id = :a
                  AND le.created_at >= (CAST(:from AS date)::timestamp AT TIME ZONE :zone)
                  AND le.created_at <  ((CAST(:to AS date) + 1)::timestamp AT TIME ZONE :zone)
                """)
                .param("a", accountId).param("from", from).param("to", to).param("zone", banking.businessZone().getId())
                .query((rs, i) -> new Matcher.Candidate(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, LocalDate.class), rs.getBigDecimal(4).setScale(2)))
                .list();
    }

    public RunView get(long id) {
        return jdbc.sql(RUN_SQL + " WHERE r.id = :id").param("id", id).query(RunView.class).optional()
                .orElseThrow(() -> ApiException.notFound("Reconciliation run"));
    }

    public List<RunView> list() {
        return jdbc.sql(RUN_SQL + " ORDER BY r.id DESC LIMIT 50").query(RunView.class).list();
    }

    public List<LineView> lines(long runId, String outcome) {
        return jdbc.sql("""
                SELECT l.line_no, l.value_date, l.amount, l.reference, l.outcome, l.transaction_id, t.public_ref AS ref, l.note
                FROM recon_lines l LEFT JOIN transactions t ON t.id = l.transaction_id
                WHERE l.run_id = :r AND (CAST(:o AS VARCHAR) IS NULL OR l.outcome = :o)
                ORDER BY l.line_no
                """).param("r", runId).param("o", outcome).query(LineView.class).list();
    }

    /** In the ledger for the statement period but on no statement line. */
    public List<MissingView> missing(long runId) {
        RunView run = get(runId);
        return jdbc.sql("""
                SELECT t.id AS transaction_id, t.public_ref AS ref, (le.created_at AT TIME ZONE :zone)::date AS date,
                       CASE le.direction WHEN 'CREDIT' THEN le.amount ELSE -le.amount END AS amount, t.kind
                FROM ledger_entries le JOIN transactions t ON t.id = le.transaction_id
                WHERE le.account_id = :a
                  AND le.created_at >= (CAST(:from AS date)::timestamp AT TIME ZONE :zone)
                  AND le.created_at <  ((CAST(:to AS date) + 1)::timestamp AT TIME ZONE :zone)
                  AND NOT EXISTS (SELECT 1 FROM recon_lines l WHERE l.run_id = :r AND l.transaction_id = t.id)
                ORDER BY le.created_at
                """)
                .param("a", run.accountId()).param("from", run.periodFrom()).param("to", run.periodTo())
                .param("zone", banking.businessZone().getId()).param("r", runId)
                .query(MissingView.class).list();
    }

    /** CSV report: every statement line with its outcome, then ledger entries missing from the statement. */
    public String reportCsv(long runId) {
        StringBuilder sb = new StringBuilder("section,line,date,amount,reference,outcome,matched_ref,note\n");
        for (LineView l : lines(runId, null)) {
            sb.append("statement,").append(l.lineNo()).append(',').append(l.valueDate()).append(',').append(l.amount().toPlainString())
                    .append(',').append(csv(l.reference())).append(',').append(l.outcome()).append(',').append(csv(l.ref()))
                    .append(',').append(csv(l.note())).append('\n');
        }
        for (MissingView m : missing(runId)) {
            sb.append("ledger,,").append(m.date()).append(',').append(m.amount().setScale(2).toPlainString()).append(",,MISSING_FROM_STATEMENT,")
                    .append(m.ref()).append(',').append(m.kind()).append('\n');
        }
        return sb.toString();
    }

    /**
     * Demo helper: builds a statement from the account's real ledger for the last N days, then
     * injects realistic noise (a dropped reference, a shifted date, a duplicate row, a bank fee
     * the ledger does not know about, and a missing entry) so every outcome is exercised.
     */
    public String sampleStatement(long accountId, int days) {
        LocalDate to = LocalDate.now(banking.businessZone());
        List<Matcher.Candidate> c = candidates(accountId, to.minusDays(days), to);
        if (c.isEmpty()) throw ApiException.unprocessable("no-ledger-activity", "This account has no ledger activity in the last " + days + " days");
        StringBuilder sb = new StringBuilder("date,amount,reference\n");
        for (int i = 0; i < c.size(); i++) {
            Matcher.Candidate x = c.get(i);
            if (i == 1 && c.size() > 3) continue;                                         // missing from statement
            String ref = i % 4 == 2 ? "" : x.ref();                                       // bank dropped the reference
            LocalDate d = i % 5 == 3 ? x.date().plusDays(1) : x.date();                   // value date shifted
            sb.append(d).append(',').append(x.signedAmount().toPlainString()).append(',').append(ref).append('\n');
            if (i == 0) sb.append(d).append(',').append(x.signedAmount().toPlainString()).append(',').append(ref).append('\n'); // duplicate
        }
        sb.append(to).append(",-118.00,BANK CHARGES Q3\n");                                // unknown to the ledger
        return sb.toString();
    }

    private static String sha256(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String csv(String s) {
        if (s == null) return "";
        return s.contains(",") || s.contains("\"") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }
}
