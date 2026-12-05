package com.fincore.ai;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Deterministic categories. Most transactions never need a model: trades, deposits, refunds and
 * moves between a person's own accounts are known from the ledger alone, and a few keywords
 * cover the commonest references. Only the rest go to the model, in batches.
 */
public final class CategoryRules {
    private CategoryRules() {}

    /** Every category FinCore shows. */
    public static final List<String> ALL = List.of("Income", "Rent", "Groceries", "Food & dining", "Shopping", "Travel",
            "Entertainment", "Bills & utilities", "Health", "Education", "Family & friends", "Investing", "Own transfer",
            "Deposit", "Refund", "Other");

    /** The categories a model may choose; the rest are decided by rules. */
    public static final List<String> MODEL_CHOICES = List.of("Rent", "Groceries", "Food & dining", "Shopping", "Travel",
            "Entertainment", "Bills & utilities", "Health", "Education", "Family & friends", "Income", "Other");

    public record Facts(String kind, String reference, boolean sameOwner, boolean brokerage) {}

    private static final Pattern SALARY = Pattern.compile("\\bsalary\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern RENT = Pattern.compile("\\brent\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern GROCERY = Pattern.compile("\\bgrocer", Pattern.CASE_INSENSITIVE);

    /** A category when the facts decide it; empty when only the free-text reference could. */
    public static Optional<String> apply(Facts f) {
        String ref = f.reference() == null ? "" : f.reference().strip();
        if ("REVERSAL".equals(f.kind())) return Optional.of("Refund");
        if ("DEPOSIT".equals(f.kind())) return Optional.of(SALARY.matcher(ref).find() ? "Income" : "Deposit");
        if (f.brokerage()) return Optional.of("Investing");
        if (f.sameOwner()) return Optional.of("Own transfer");
        if (SALARY.matcher(ref).find()) return Optional.of("Income");
        if (RENT.matcher(ref).find()) return Optional.of("Rent");
        if (GROCERY.matcher(ref).find()) return Optional.of("Groceries");
        if (ref.isEmpty()) return Optional.of("Other");
        return Optional.empty();
    }

    /** The model's answer mapped onto an allowed category; anything else becomes Other. */
    public static String normalise(String choice) {
        if (choice == null) return "Other";
        String c = choice.strip().toLowerCase(Locale.ROOT);
        for (String allowed : MODEL_CHOICES) {
            if (allowed.toLowerCase(Locale.ROOT).equals(c)) return allowed;
        }
        return "Other";
    }
}
