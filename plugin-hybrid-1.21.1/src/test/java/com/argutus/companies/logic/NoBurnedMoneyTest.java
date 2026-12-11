package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** SPEC 25: money never disappears - every charge names its recipient. */
class NoBurnedMoneyTest {

    @Test
    void penaltySharesConserveToLender() {
        BankMath.Config cfg = BankMath.Config.defaults();
        double[] split = BankMath.penaltySplit(50, cfg);
        // Both legacy shares now land on the lender: sum == penalty.
        assertEquals(50, split[0] + split[1], 1e-9);
    }

    @Test
    void tributeAndUpkeepMath() {
        assertEquals(30, UpkeepMath.tribute(3, 10), 1e-9);
        assertEquals(1, UpkeepMath.claimUpkeep(2, 0.5), 1e-9);
        assertEquals(2, UpkeepMath.claimUpkeep(2, 0), 1e-9);
    }
}
