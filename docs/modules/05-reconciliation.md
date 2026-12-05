# Module 05: Reconciliation
**Status:** Done · **Schema:** present (`recon_runs`, `recon_lines`)

**Scope.** An operator uploads a bank-statement CSV (`value_date, amount, reference`). The
file's SHA-256 blocks a re-import of the same file. Matching runs in passes:

1. **Duplicates** within the file: the same (date, amount, reference) appearing more than once.
2. **Exact**: reference equals `transactions.public_ref`, and the amount matches.
3. **Fuzzy**: same amount, value date within ±2 days, and one unclaimed candidate only.
   Ambiguous rows stay unmatched rather than being guessed.

**Output.** Matched, unmatched and duplicate CSV exports, plus run totals and `duration_ms`.

**Performance target.** A 10,000-row file processed set-based: `COPY` into a staging table,
then the matches run as SQL joins. Timing is recorded in the run row and in the README.
