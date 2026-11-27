package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TierMathTest {

    private final TierMath.Thresholds t = TierMath.Thresholds.defaults();

    @Test
    void tierUnlocksAtEitherThreshold() {
        assertEquals(1, TierMath.tierOf(0, 0, t));
        assertEquals(1, TierMath.tierOf(9, 4999, t));
        assertEquals(2, TierMath.tierOf(10, 0, t));
        assertEquals(2, TierMath.tierOf(0, 5000, t));
        assertEquals(3, TierMath.tierOf(25, 0, t));
        assertEquals(3, TierMath.tierOf(0, 25000, t));
        assertEquals(2, TierMath.tierOf(24, 24999, t));
    }

    @Test
    void capsAndBonuses() {
        assertEquals(10, TierMath.claimCap(10, 1, t));
        assertEquals(20, TierMath.claimCap(10, 2, t));
        assertEquals(35, TierMath.claimCap(10, 3, t));
        assertEquals(0, TierMath.bonusPoints(1, t));
        assertEquals(5, TierMath.bonusPoints(2, t));
        assertEquals(10, TierMath.bonusPoints(3, t));
    }
}
