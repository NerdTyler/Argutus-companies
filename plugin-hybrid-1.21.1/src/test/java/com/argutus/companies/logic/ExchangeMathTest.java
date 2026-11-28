package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit A-1 regression, as REDIRECTED by Tyler's realism directive
 * (2026-11-27 23:37 EST): the company exchange is funded by the
 * company's OWN treasury - these tests replace the 1.3.1
 * Jobs-counter routing tests. The scenarios are the audit's own
 * arithmetic, re-run against a treasury: no money is created, the
 * seller's gain is the company's expense, the state tax slice is
 * taken out of the funded gross, and a short treasury fills
 * PARTIALLY (reported by the caller, never silent).
 */
class ExchangeMathTest {

    /** Per-item prices for {@code count} items at base {@code base} x rate 1.05. */
    private static List<Double> units(int count, double base) {
        List<Double> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(base * 1.05);
        }
        return out;
    }

    @Test
    void auditWheatScenarioPartialFillAgainstShortTreasury() {
        // 2,500 wheat @ 2 x 1.05 = 5,250 gross, against a treasury
        // of 1,000: the fill pays out EXACTLY 1,000 in total
        // (seller net + state tax), the treasury ends at 0, and
        // money is conserved to the cent.
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(2500, 2), 1000, 0.0);
        assertEquals(1000, f.treasurySpent(), 0.001);
        assertEquals(1000, f.grossFunded(), 0.001);
        assertEquals(1000, f.playerNet() + f.stateTax(), 0.001);
        assertEquals(0, 1000 - f.treasurySpent(), 0.001); // treasury -> 0
        assertTrue(f.itemsFilled() < 2500);               // partial, not full
        assertEquals(476, f.itemsFilled());               // 476 whole items at 2.10 list
    }

    @Test
    void auditWheatScenarioPartialFillSplitsTaxOutOfTheFundedGross() {
        // Same wheat, 5% state tax: net + tax still equals exactly
        // the 1,000 the treasury spent - the tax is not minted
        // beside the sale, it is taken out of the funded gross.
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(2500, 2), 1000, 0.05);
        assertEquals(1000, f.treasurySpent(), 0.001);
        assertEquals(50, f.stateTax(), 0.001);
        assertEquals(950, f.playerNet(), 0.001);
        assertEquals(f.treasurySpent(), f.playerNet() + f.stateTax(), 0.001);
    }

    @Test
    void auditWheatScenarioPaysInFullAgainstFundedTreasury() {
        // Treasury >= 5,250: the whole harvest sells and the total
        // credited (net + tax) equals the treasury's spend exactly.
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(2500, 2), 5250, 0.05);
        assertEquals(2500, f.itemsFilled());
        assertEquals(5250, f.grossFunded(), 0.001);
        assertEquals(262.50, f.stateTax(), 0.001);
        assertEquals(4987.50, f.playerNet(), 0.001);
        assertEquals(f.treasurySpent(), f.playerNet() + f.stateTax(), 0.001);
    }

    @Test
    void auditGunpowderScenarioPartialAndFull() {
        // 2,000 gunpowder @ 4 x 1.05 = 8,400 gross.
        ExchangeMath.FundedFill partial = ExchangeMath.fundedFill(units(2000, 4), 1000, 0.0);
        assertTrue(partial.itemsFilled() < 2000);
        assertEquals(partial.treasurySpent(), partial.playerNet() + partial.stateTax(), 0.001);
        assertTrue(partial.treasurySpent() <= 1000 + 1e-9);

        ExchangeMath.FundedFill full = ExchangeMath.fundedFill(units(2000, 4), 8400, 0.10);
        assertEquals(2000, full.itemsFilled());
        assertEquals(8400, full.grossFunded(), 0.001);
        assertEquals(840, full.stateTax(), 0.001);
        assertEquals(7560, full.playerNet(), 0.001);
        assertEquals(full.treasurySpent(), full.playerNet() + full.stateTax(), 0.001);
    }

    @Test
    void emptyTreasuryBuysNothing() {
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(2500, 2), 0, 0.05);
        assertEquals(0, f.itemsFilled());
        assertEquals(0, f.treasurySpent(), 0.001);
        assertEquals(0, f.playerNet(), 0.001);
        assertEquals(0, f.stateTax(), 0.001);
    }

    @Test
    void treasuryBelowOneItemBuysNothing() {
        // Cheapest item is 2.10; a treasury of 2.00 covers nothing.
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(10, 2), 2.00, 0.0);
        assertEquals(0, f.itemsFilled());
        assertEquals(0, f.treasurySpent(), 0.001);
    }

    @Test
    void fillNeverExceedsTreasuryOrGross() {
        ExchangeMath.FundedFill f = ExchangeMath.fundedFill(units(100, 2), 10000, 0.05);
        assertEquals(100, f.itemsFilled());
        assertEquals(210, f.treasurySpent(), 0.001);
        assertTrue(f.treasurySpent() <= 10000 + 1e-9);
    }
}
