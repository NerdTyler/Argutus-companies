package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UpkeepMathTest {

    @Test
    void subsidyForgivesAFraction() {
        assertEquals(2.0, UpkeepMath.claimUpkeep(2, 0), 0.001);
        assertEquals(1.0, UpkeepMath.claimUpkeep(2, 0.5), 0.001); // Fascist subsidy
        assertEquals(0.0, UpkeepMath.claimUpkeep(2, 1.5), 0.001); // clamped
        assertEquals(2.0, UpkeepMath.claimUpkeep(2, -1), 0.001);  // clamped
    }

    @Test
    void tributeIsFlatPerClaim() {
        assertEquals(0, UpkeepMath.tribute(0, 1), 0.001);
        assertEquals(12, UpkeepMath.tribute(12, 1), 0.001);
        assertEquals(0, UpkeepMath.tribute(5, 0), 0.001);
    }

    @Test
    void totalsNeverNegative() {
        assertEquals(5, UpkeepMath.totalDue(5, 0), 0.001);
        assertEquals(0, UpkeepMath.totalDue(-3, -1), 0.001);
    }
}
