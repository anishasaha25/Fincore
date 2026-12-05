package com.fincore.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money rules in one place: two decimal places for customer-facing amounts, no floats. */
public final class Money {
    public static final int SCALE = 2;

    private Money() {}

    /** Rejects amounts with more precision than paise instead of silently rounding them. */
    public static BigDecimal requirePositive(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw ApiException.unprocessable("invalid-amount", "Amount must be greater than zero");
        }
        if (amount.stripTrailingZeros().scale() > SCALE) {
            throw ApiException.unprocessable("invalid-amount", "Amount supports at most 2 decimal places");
        }
        return amount.setScale(SCALE, RoundingMode.UNNECESSARY);
    }

    public static BigDecimal of(BigDecimal stored) {
        return stored.setScale(SCALE, RoundingMode.HALF_EVEN);
    }
}
