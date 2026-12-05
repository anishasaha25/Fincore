package com.fincore.recon;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Pure matching logic, no I/O, so it is unit-testable and fast.
 *
 * <ol>
 *   <li><b>Duplicate</b>: a statement row identical (date, amount, reference) to an earlier row.</li>
 *   <li><b>Exact</b>: reference equals the transaction's public ref and the signed amount matches.</li>
 *   <li><b>Fuzzy</b>: same signed amount, value date within ±{@code toleranceDays}, and exactly one
 *       unclaimed candidate. Ambiguity is left unmatched rather than guessed.</li>
 * </ol>
 * Each ledger transaction can be claimed by at most one statement row.
 */
public final class Matcher {
    public record Candidate(UUID transactionId, String ref, LocalDate date, BigDecimal signedAmount) {}
    public record Result(StatementParser.Line line, String outcome, UUID transactionId, String note) {}

    private Matcher() {}

    public static List<Result> match(List<StatementParser.Line> lines, List<Candidate> candidates, int toleranceDays) {
        Map<String, Candidate> byRef = new HashMap<>();
        Map<BigDecimal, List<Candidate>> byAmount = new HashMap<>();
        for (Candidate c : candidates) {
            if (c.ref() != null) byRef.put(c.ref(), c);
            byAmount.computeIfAbsent(c.signedAmount(), k -> new ArrayList<>()).add(c);
        }
        Set<UUID> claimed = new HashSet<>();
        Set<String> seen = new HashSet<>();
        Result[] out = new Result[lines.size()];

        // pass 1: duplicates and exact matches
        for (int i = 0; i < lines.size(); i++) {
            var l = lines.get(i);
            String key = l.date() + "|" + l.amount().toPlainString() + "|" + (l.reference() == null ? "" : l.reference());
            if (!seen.add(key)) {
                out[i] = new Result(l, "DUPLICATE", null, "same date, amount and reference as an earlier row");
                continue;
            }
            Candidate c = l.reference() == null ? null : byRef.get(l.reference());
            if (c != null && c.signedAmount().compareTo(l.amount()) == 0 && !claimed.contains(c.transactionId())) {
                claimed.add(c.transactionId());
                out[i] = new Result(l, "EXACT", c.transactionId(), null);
            }
        }
        // pass 2: fuzzy on what is left
        for (int i = 0; i < lines.size(); i++) {
            if (out[i] != null) continue;
            var l = lines.get(i);
            List<Candidate> fits = byAmount.getOrDefault(l.amount(), List.of()).stream()
                    .filter(c -> !claimed.contains(c.transactionId()))
                    .filter(c -> Math.abs(ChronoUnit.DAYS.between(c.date(), l.date())) <= toleranceDays)
                    .toList();
            if (fits.size() == 1) {
                claimed.add(fits.get(0).transactionId());
                out[i] = new Result(l, "FUZZY", fits.get(0).transactionId(), "amount and date within " + toleranceDays + " days");
            } else {
                out[i] = new Result(l, "UNMATCHED", null, fits.isEmpty() ? "no ledger entry with this amount near this date"
                        : fits.size() + " possible matches, needs manual review");
            }
        }
        return List.of(out);
    }
}
