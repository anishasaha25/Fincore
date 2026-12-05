package com.fincore.recon;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.recon.Matcher.Candidate;
import com.fincore.recon.StatementParser.Line;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MatcherTest {
    static final LocalDate D = LocalDate.of(2026, 11, 2);
    static Candidate c(String ref, int day, String amt) { return new Candidate(UUID.randomUUID(), ref, D.plusDays(day), new BigDecimal(amt)); }
    static Line l(int n, int day, String amt, String ref) { return new Line(n, D.plusDays(day), new BigDecimal(amt), ref); }

    @Test
    void outcomes() {
        Candidate a = c("txn_AAAA0001", 0, "-42000.00");
        Candidate b = c("txn_BBBB0002", 3, "186450.00");
        Candidate x = c("txn_CCCC0003", 5, "-500.00");
        Candidate y = c("txn_DDDD0004", 5, "-500.00");
        var r = Matcher.match(List.of(
                l(2, 0, "-42000.00", "txn_AAAA0001"),   // exact
                l(3, 0, "-42000.00", "txn_AAAA0001"),   // duplicate of line 2
                l(4, 4, "186450.00", null),             // fuzzy: ref dropped, date +1
                l(5, 5, "-500.00", null),               // ambiguous: two candidates
                l(6, 9, "-118.00", "BANK CHARGES")      // unknown to the ledger
        ), List.of(a, b, x, y), 2);
        assertThat(r).extracting(Matcher.Result::outcome).containsExactly("EXACT", "DUPLICATE", "FUZZY", "UNMATCHED", "UNMATCHED");
        assertThat(r.get(0).transactionId()).isEqualTo(a.transactionId());
        assertThat(r.get(2).transactionId()).isEqualTo(b.transactionId());
        assertThat(r.get(3).note()).contains("2 possible matches");
    }

    @Test
    void exactRefWithWrongAmountFallsBackToFuzzyNotExact() {
        Candidate a = c("txn_AAAA0001", 0, "-100.00");
        var r = Matcher.match(List.of(l(2, 0, "-100.50", "txn_AAAA0001")), List.of(a), 2);
        assertThat(r.get(0).outcome()).isEqualTo("UNMATCHED");
    }

    @Test
    void parserReportsBadLines() {
        String csv = "date,amount,reference\n2026-11-02,-42000.00,txn_A\nnot-a-date,5,x\n2026-11-03,0,zero\n";
        try {
            StatementParser.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
            throw new AssertionError("expected failure");
        } catch (com.fincore.common.ApiException e) {
            assertThat(e.getMessage()).contains("line 3").contains("line 4");
        }
    }

    @Test
    void parserHandlesQuotesAndColumnOrder() {
        String csv = "Reference,Amount,Date\n\"Rent, Nov\",\"-42,000.00\",2026-11-02\n";
        var lines = StatementParser.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
        assertThat(lines.get(0).reference()).isEqualTo("Rent, Nov");
        assertThat(lines.get(0).amount()).isEqualByComparingTo("-42000.00");
    }
}
