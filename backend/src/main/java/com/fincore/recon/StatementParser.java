package com.fincore.recon;

import com.fincore.common.ApiException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses a bank-statement CSV: header row with columns date, amount, reference (any order,
 * case-insensitive). Amounts are signed from the account's point of view: credits positive,
 * debits negative. Rejects the whole file with line numbers if any row is invalid.
 */
public final class StatementParser {
    public record Line(int lineNo, LocalDate date, BigDecimal amount, String reference) {}

    public static final int MAX_ROWS = 50_000;

    private StatementParser() {}

    public static List<Line> parse(InputStream in) {
        List<Line> out = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String header = r.readLine();
            if (header == null) throw ApiException.unprocessable("empty-statement", "The file is empty");
            String[] cols = split(header.replace("﻿", ""));
            int di = -1, ai = -1, ri = -1;
            for (int i = 0; i < cols.length; i++) {
                switch (cols[i].trim().toLowerCase(Locale.ROOT)) {
                    case "date", "value_date" -> di = i;
                    case "amount" -> ai = i;
                    case "reference", "ref", "description" -> ri = i;
                    default -> { }
                }
            }
            if (di < 0 || ai < 0) {
                throw ApiException.unprocessable("bad-statement-header", "The header must include date and amount columns (reference is optional)");
            }
            String row;
            int lineNo = 1;
            while ((row = r.readLine()) != null) {
                lineNo++;
                if (row.isBlank()) continue;
                if (out.size() >= MAX_ROWS) throw ApiException.unprocessable("statement-too-large", "Statements are limited to " + MAX_ROWS + " rows");
                String[] f = split(row);
                try {
                    LocalDate date = LocalDate.parse(f[di].trim());
                    BigDecimal amount = new BigDecimal(f[ai].trim().replace(",", ""));
                    if (amount.signum() == 0 || amount.stripTrailingZeros().scale() > 2) throw new NumberFormatException();
                    String ref = ri >= 0 && ri < f.length ? f[ri].trim() : "";
                    out.add(new Line(lineNo, date, amount.setScale(2), ref.isEmpty() ? null : ref));
                } catch (DateTimeParseException | NumberFormatException | ArrayIndexOutOfBoundsException e) {
                    if (errors.size() < 10) errors.add("line " + lineNo);
                }
            }
        } catch (IOException e) {
            throw ApiException.badRequest("unreadable-statement", "The file could not be read");
        }
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("invalid-statement-rows",
                    "Fix the date (YYYY-MM-DD) or amount (non-zero, up to 2 decimals) on " + String.join(", ", errors));
        }
        if (out.isEmpty()) throw ApiException.unprocessable("empty-statement", "The file has a header but no rows");
        return out;
    }

    /** Minimal CSV split with double-quote support. */
    static String[] split(String line) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else quoted = !quoted;
            } else if (c == ',' && !quoted) {
                parts.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        parts.add(cur.toString());
        return parts.toArray(String[]::new);
    }
}
