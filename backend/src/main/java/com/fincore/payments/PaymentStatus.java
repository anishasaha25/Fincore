package com.fincore.payments;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Payment state machine.
 * <pre>
 * INITIATED → VALIDATED → PROCESSING → SUCCESS → REVERSED
 *     └──────────┴────────────┴──→ FAILED
 * </pre>
 * Transitions are enforced in SQL with a compare-and-set on the current status, so an
 * illegal or concurrent transition fails instead of silently overwriting state.
 */
public enum PaymentStatus {
    INITIATED, VALIDATED, PROCESSING, SUCCESS, FAILED, REVERSED;

    private static final Map<PaymentStatus, Set<PaymentStatus>> NEXT = Map.of(
            INITIATED, EnumSet.of(VALIDATED, FAILED),
            VALIDATED, EnumSet.of(PROCESSING, FAILED),
            PROCESSING, EnumSet.of(SUCCESS, FAILED),
            SUCCESS, EnumSet.of(REVERSED),
            FAILED, EnumSet.noneOf(PaymentStatus.class),
            REVERSED, EnumSet.noneOf(PaymentStatus.class));

    public boolean canMoveTo(PaymentStatus next) {
        return NEXT.get(this).contains(next);
    }

    public boolean isTerminal() {
        return NEXT.get(this).isEmpty();
    }
}
