package me.lovelace.loveclans.manager;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChestTaxRulesTest {
    @Test
    void graceExpiresOnlyForAnOldEnoughDebt() {
        assertFalse(ChestTaxRules.graceExpired(0L, 1_000_000L, 10L));
        assertFalse(ChestTaxRules.graceExpired(100L, 109L, 10L));
        assertTrue(ChestTaxRules.graceExpired(100L, 110L, 10L));
    }
}
