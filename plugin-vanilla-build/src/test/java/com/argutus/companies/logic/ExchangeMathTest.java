package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit A-1 regression: the company exchange routes through the
 * shared Jobs daily counter (1,000/day). The scenarios are the
 * audit's own arithmetic: the same harvest that fills the Jobs cap
 * must NOT pay again at the exchange, and the state tax slice is
 * capped by the same counter instead of being minted beside it.
 * The fake counter below mirrors Core's JobBook semantics: money =
 * min(amount, room left today), the rest overflows to banked XP.
 */
class ExchangeMathTest {

    private static final double CAP = 1000;

    /** What Core's counter would allow as money for a sale of {@code gross}. */
    private static double counterMoney(double gross, double alreadyEarnedToday) {
        return Math.min(gross, Math.max(0, CAP - alreadyEarnedToday));
    }

    @Test
    void auditWheatScenarioCapsAtTheSharedCounter() {
        // 2,500 wheat @ 2 x 1.05 = 5,250 exchange value. The harvest
        // already filled the Jobs cap... even on a FRESH counter the
        // exchange may credit at most the 1,000 cap in total.
        double gross = 2500 * 2 * 1.05;
        assertEquals(5250, gross, 0.001);
        ExchangeMath.Split s = ExchangeMath.splitCapped(gross, 0.05, counterMoney(gross, 0));
        assertEquals(1000, s.totalCredited(), 0.001);
        assertEquals(50, s.stateTax(), 0.001);
        assertEquals(950, s.playerNet(), 0.001);
    }

    @Test
    void auditGunpowderScenarioCapsAtTheSharedCounter() {
        // 2,000 gunpowder @ 4 x 1.05 = 8,400/day farm output.
        double gross = 2000 * 4 * 1.05;
        assertEquals(8400, gross, 0.001);
        ExchangeMath.Split s = ExchangeMath.splitCapped(gross, 0.0, counterMoney(gross, 0));
        assertEquals(1000, s.totalCredited(), 0.001);
        assertEquals(1000, s.playerNet(), 0.001);
        assertEquals(0, s.stateTax(), 0.001);
    }

    @Test
    void counterAlreadyPartlyUsedLeavesOnlyTheRoom() {
        // 600 already earned from Jobs today: the exchange gets 400.
        double gross = 5250;
        ExchangeMath.Split s = ExchangeMath.splitCapped(gross, 0.10, counterMoney(gross, 600));
        assertEquals(400, s.totalCredited(), 0.001);
        assertEquals(40, s.stateTax(), 0.001);
        assertEquals(360, s.playerNet(), 0.001);
    }

    @Test
    void capExhaustedPaysNothingAndTaxMintsNothing() {
        ExchangeMath.Split s = ExchangeMath.splitCapped(8400, 0.10, counterMoney(8400, 1000));
        assertEquals(0, s.totalCredited(), 0.001);
        assertEquals(0, s.playerNet(), 0.001);
        assertEquals(0, s.stateTax(), 0.001);
    }

    @Test
    void smallSaleUnderTheCapPaysInFull() {
        ExchangeMath.Split s = ExchangeMath.splitCapped(210, 0.05, counterMoney(210, 0));
        assertEquals(210, s.totalCredited(), 0.001);
        assertEquals(10.50, s.stateTax(), 0.001);
        assertEquals(199.50, s.playerNet(), 0.001);
    }

    @Test
    void splitNeverExceedsGrossOrCounterMoney() {
        ExchangeMath.Split s = ExchangeMath.splitCapped(100, 0.05, 5000);
        assertTrue(s.totalCredited() <= 100 + 1e-9);
        assertEquals(100, s.totalCredited(), 0.001);
    }
}
