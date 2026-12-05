package com.fincore.payments;

import static com.fincore.payments.PaymentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PaymentStatusTest {
    @Test
    void allowedTransitions() {
        assertThat(INITIATED.canMoveTo(VALIDATED)).isTrue();
        assertThat(VALIDATED.canMoveTo(PROCESSING)).isTrue();
        assertThat(PROCESSING.canMoveTo(SUCCESS)).isTrue();
        assertThat(SUCCESS.canMoveTo(REVERSED)).isTrue();
        assertThat(PROCESSING.canMoveTo(FAILED)).isTrue();
    }

    @Test
    void forbiddenTransitions() {
        assertThat(INITIATED.canMoveTo(SUCCESS)).as("cannot skip processing").isFalse();
        assertThat(FAILED.canMoveTo(SUCCESS)).as("failed is terminal").isFalse();
        assertThat(REVERSED.canMoveTo(SUCCESS)).isFalse();
        assertThat(SUCCESS.canMoveTo(FAILED)).as("settled money is corrected by reversal, not by failing").isFalse();
        assertThat(FAILED.isTerminal()).isTrue();
        assertThat(REVERSED.isTerminal()).isTrue();
    }
}
