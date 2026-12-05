package com.fincore.recon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.PostgresIntegrationTest;
import com.fincore.TestData;
import com.fincore.common.Actor;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class ReconIntegrationTest extends PostgresIntegrationTest {
    @Autowired ReconService recon;
    @Autowired TestData data;
    @Autowired JdbcClient jdbc;

    @Test
    @DisplayName("10,000-row statement: exact, fuzzy, duplicate and unmatched counts, with timing recorded")
    void tenThousandRows() {
        Actor owner = data.customer("CUSTOMER");
        Actor admin = data.customer("ADMIN");
        long acct = data.account(owner);
        long cash = jdbc.sql("SELECT id FROM accounts WHERE number = 'SYS-CASH-INR'").query(Long.class).single();

        // 10,000 credits over 50 days, inserted set-based (the ledger trigger blocks only UPDATE/DELETE).
        jdbc.sql("""
                WITH g AS (SELECT n, gen_random_uuid() AS id FROM generate_series(1, 10000) n),
                t AS (
                  INSERT INTO transactions (id, public_ref, kind, initiated_by, source_account_id, dest_account_id, amount, currency, status, created_at)
                  SELECT id, 'txn_R' || lpad(n::text, 7, '0'), 'DEPOSIT', :admin, :cash, :acct, 100 + n, 'INR', 'SUCCESS',
                         (date '2026-09-01' + (n % 50)) + time '12:00' AT TIME ZONE 'Asia/Kolkata'
                  FROM g RETURNING id, amount, created_at)
                INSERT INTO ledger_entries (transaction_id, account_id, direction, amount, balance_after, created_at)
                SELECT id, :acct, 'CREDIT', amount, 0, created_at FROM t
                UNION ALL
                SELECT id, :cash, 'DEBIT', amount, 0, created_at FROM t
                """).param("admin", admin.id()).param("cash", cash).param("acct", acct).update();

        StringBuilder csv = new StringBuilder("date,amount,reference\n");
        for (int n = 1; n <= 10000; n++) {
            LocalDate d = LocalDate.of(2026, 9, 1).plusDays(n % 50);
            String amt = (100 + n) + ".00";
            if (n % 10 == 0) continue;                                             // 1,000 missing from statement
            String line = n % 7 == 0
                    ? d.plusDays(1) + "," + amt + ",\n"                               // fuzzy: no ref, date +1
                    : d + "," + amt + ",txn_R" + String.format("%07d", n) + "\n";       // exact
            csv.append(line);
            if (n % 500 == 1) csv.append(line);                                    // 20 duplicated rows
        }
        for (int k = 0; k < 25; k++) csv.append("2026-09-10,-").append(37 + k).append(".00,BANK FEE\n"); // unknown

        var run = recon.run(admin, acct, "statement.csv", csv.toString().getBytes(StandardCharsets.UTF_8));
        System.out.printf("[evidence] reconciliation of %d rows: exact=%d fuzzy=%d duplicates=%d unmatched=%d missing=%d in %d ms%n",
                run.rowCount(), run.matchedExact(), run.matchedFuzzy(), run.duplicates(), run.unmatched(), run.missingFromStatement(), run.durationMs());

        // 9,000 ledger rows appear (n % 10 != 0). Fuzzy = multiples of 7 (1,428) minus multiples of 70 (142) = 1,286.
        assertThat(run.rowCount()).isEqualTo(9000 + 20 + 25);
        assertThat(run.matchedFuzzy()).isEqualTo(1286);
        assertThat(run.matchedExact()).isEqualTo(9000 - 1286);
        assertThat(run.duplicates()).isEqualTo(20);
        assertThat(run.unmatched()).isEqualTo(25);
        // 1,000 ledger rows are absent from the file, but "missing" only counts the statement's own
        // date range. Every n with n % 50 == 0 is dated 1 Sep and is also a multiple of 10, so the
        // statement starts on 2 Sep and those 200 rows fall outside it: 1,000 - 200 = 800.
        assertThat(run.periodFrom()).isEqualTo(LocalDate.of(2026, 9, 2));
        assertThat(run.missingFromStatement()).isEqualTo(800);
        assertThat(run.durationMs()).isNotNull();
        assertThat(recon.reportCsv(run.id())).contains("MISSING_FROM_STATEMENT").contains("BANK FEE");
    }

    @Test
    @DisplayName("Duplicates in the statement are detected")
    void duplicates() {
        Actor owner = data.customer("CUSTOMER");
        Actor admin = data.customer("ADMIN");
        long acct = data.fundedAccount(owner, "500.00");
        String ref = jdbc.sql("SELECT t.public_ref FROM transactions t WHERE t.dest_account_id = :a").param("a", acct).query(String.class).single();
        String today = LocalDate.now(ZoneId.of("Asia/Kolkata")).toString();
        String csv = "date,amount,reference\n" + today + ",500.00," + ref + "\n" + today + ",500.00," + ref + "\n";
        var run = recon.run(admin, acct, "s.csv", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(run.matchedExact()).isEqualTo(1);
        assertThat(run.duplicates()).isEqualTo(1);
        assertThat(run.missingFromStatement()).isZero();
    }
}
