package com.fincore.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class MoneyAndMaskingTest {
    @Test
    void normalisesToTwoDecimals() {
        assertThat(Money.requirePositive(new BigDecimal("10"))).isEqualTo(new BigDecimal("10.00"));
        assertThat(Money.requirePositive(new BigDecimal("10.500"))).isEqualTo(new BigDecimal("10.50"));
    }

    @Test
    void rejectsZeroNegativeAndSubPaise() {
        assertThatThrownBy(() -> Money.requirePositive(BigDecimal.ZERO)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Money.requirePositive(new BigDecimal("-1"))).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Money.requirePositive(new BigDecimal("0.001"))).isInstanceOf(ApiException.class);
    }

    @Test
    void masksPii() {
        assertThat(PiiMaskingConverter.mask("login failed for asha.rao@example.com"))
                .isEqualTo("login failed for a***@example.com");
        assertThat(PiiMaskingConverter.mask("account 4000000123 phone 9876543210"))
                .isEqualTo("account ******0123 phone ******3210");
        assertThat(PiiMaskingConverter.mask("txn id 42")).isEqualTo("txn id 42");
    }
}
