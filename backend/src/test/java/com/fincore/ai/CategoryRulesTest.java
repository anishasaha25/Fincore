package com.fincore.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fincore.ai.CategoryRules.Facts;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CategoryRulesTest {
    @Test
    @DisplayName("Ledger facts decide trades, deposits, refunds and own-account moves without a model")
    void factsDecide() {
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "BUY 10 INFY", false, true))).contains("Investing");
        assertThat(CategoryRules.apply(new Facts("DEPOSIT", "Salary · Northwind Labs", false, false))).contains("Income");
        assertThat(CategoryRules.apply(new Facts("DEPOSIT", "Opening deposit", false, false))).contains("Deposit");
        assertThat(CategoryRules.apply(new Facts("REVERSAL", "Fraud confirmed", false, false))).contains("Refund");
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "Monthly budget", true, false))).contains("Own transfer");
    }

    @Test
    @DisplayName("Keywords match whole words only, and unclear references are left for the model")
    void keywords() {
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "Rent November", false, false))).contains("Rent");
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "Groceries", false, false))).contains("Groceries");
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "Gift for parents", false, false))).isEmpty(); // "parents" is not "rent"
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "Laptop deposit", false, false))).isEmpty();
        assertThat(CategoryRules.apply(new Facts("TRANSFER", "", false, false))).contains("Other");
    }

    @Test
    @DisplayName("A model's answer outside the allowed list becomes Other")
    void normalise() {
        assertThat(CategoryRules.normalise("food & DINING")).isEqualTo("Food & dining");
        assertThat(CategoryRules.normalise("Crypto")).isEqualTo("Other");
        assertThat(CategoryRules.normalise("Investing")).as("rule-only categories can't be chosen by the model").isEqualTo("Other");
        assertThat(CategoryRules.normalise(null)).isEqualTo("Other");
    }
}
