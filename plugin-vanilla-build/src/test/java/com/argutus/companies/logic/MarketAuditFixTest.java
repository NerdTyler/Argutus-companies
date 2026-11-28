package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Balance-audit regression tests, section C (stock market):
 * C-1 net closes + squeeze MAX, C-2 pledge clamp, C-4 citizen
 * value check, C-5 citizen majority vs the related-party defence,
 * C-7 redemption price sanity, C-8 book-only machine pricing.
 * Simulations over the pure math, the same rules MarketManager
 * applies at the close.
 */
class MarketAuditFixTest {

    private final MarketMath.Config cfg = MarketMath.Config.defaults();

    private static String key(MarketMath.HolderType t) {
        return new MarketMath.Holder(t, UUID.randomUUID()).key();
    }

    // ---------- C-1: the loan-timing squeeze attack dies ----------

    /**
     * The audit's worked example: VictimCo, treasury steady 7,000,
     * N = 1,000, price 7.00, CEO 600 / minority 400. A 7,000 loan at
     * 0% lands the day before a close. On NET closes the principal
     * and the debt cancel in the same sample: the close does not
     * move, and the squeeze MAX over the window is still 7.00, so
     * the buyout costs the fair 2,800 - not 400.
     */
    @Test
    void loanAroundTheCloseCannotDepressTheSqueezePrice() {
        List<Double> netCloses = new ArrayList<>(
                List.of(7000.0, 7000.0, 7000.0, 7000.0, 7000.0, 7000.0));
        List<Double> priceHistory = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            double cap = MarketMath.marketCapNet(MarketMath.average(netCloses), false, 0, 0, 0, cfg);
            priceHistory.add(MarketMath.price(cap, 1000, cfg));
        }
        // Loan day: treasury 14,000, debt 7,000 -> NET close still 7,000.
        netCloses.add(14000.0 - 7000.0);
        double capAfterLoan = MarketMath.marketCapNet(
                MarketMath.average(netCloses), false, 0, 0, 0, cfg);
        double priceAfterLoan = MarketMath.price(capAfterLoan, 1000, cfg);
        priceHistory.add(priceAfterLoan);
        assertEquals(7.00, priceAfterLoan, 0.001); // the old live-debt read printed 1.00 here

        double squeeze = MarketMath.squeezePrice(priceHistory, priceAfterLoan);
        assertEquals(7.00, squeeze, 0.001);
        String ceo = key(MarketMath.HolderType.PLAYER);
        Map<String, Integer> holdings = Map.of(ceo, 600, key(MarketMath.HolderType.PLAYER), 400);
        MarketMath.SqueezeQuote q = MarketMath.squeezeQuote(holdings, ceo, squeeze);
        assertEquals(2800.00, q.totalCost(), 0.001); // fair value, not the 400 theft
    }

    /**
     * The withdrawal leg: the CEO drains the treasury and grinds the
     * average down over the window. The squeeze MAX still reads the
     * best close in the window, so the slow leg fails too.
     */
    @Test
    void withdrawalGrindCannotCheapenSqueezeBelowWindowMax() {
        // Prices as the averaged net close falls 7000 -> 700 over 7 closes.
        List<Double> history = List.of(7.00, 6.10, 5.20, 4.30, 3.40, 2.50, 1.60, 0.70);
        double squeeze = MarketMath.squeezePrice(history, 0.70);
        assertEquals(7.00, squeeze, 0.001);
        assertEquals(0.70, MarketMath.squeezePrice(List.of(0.70), 0.70), 0.001);
    }

    // ---------- C-2: pledge percent/float clamp (kept in 1.3.2; the
    // draw order itself is pledgor-first since Tyler's realism
    // directive - covered in RealismDirectiveTest) ----------

    @Test
    void escrowWantedClampsPercentAndFloat() {
        assertEquals(600, MarketMath.escrowWanted(60, 1000, 1000));
        assertEquals(1000, MarketMath.escrowWanted(250, 1000, 1000)); // 250% clamps to 100%
        assertEquals(400, MarketMath.escrowWanted(100, 1000, 400));   // never past the free float
        assertEquals(0, MarketMath.escrowWanted(-10, 1000, 1000));
        assertEquals(0, MarketMath.escrowWanted(60, 1000, 0));
    }

    // ---------- C-4: citizens are not forced buyers ----------

    @Test
    void citizenValueCheckRefusesPumpedAndShellPrices() {
        // Settled book 9.00/share: buying at the close is fine, a
        // pumped 90.00 close is refused at the 1.0x default multiple.
        assertTrue(MarketMath.citizenValueOk(9.00, 9.00, cfg.citizenMaxPriceMultiple()));
        assertFalse(MarketMath.citizenValueOk(90.00, 9.00, cfg.citizenMaxPriceMultiple()));
        // A shell with no book value has no reference: refuse.
        assertFalse(MarketMath.citizenValueOk(0.01, 0, cfg.citizenMaxPriceMultiple()));
        // A configured 2x multiple tolerates a 2x premium, no more.
        assertTrue(MarketMath.citizenValueOk(18.00, 9.00, 2.0));
        assertFalse(MarketMath.citizenValueOk(18.01, 9.00, 2.0));
    }

    // ---------- C-5: citizen majority never becomes the controller ----------

    @Test
    void citizenMajorityLeavesCeoInTheControllerSet() {
        String ceo = key(MarketMath.HolderType.PLAYER);
        String citizenA = key(MarketMath.HolderType.CITIZEN);
        String citizenB = key(MarketMath.HolderType.CITIZEN);
        Map<String, Integer> holdings = new LinkedHashMap<>();
        holdings.put(ceo, 300);
        holdings.put(citizenA, 400);
        holdings.put(citizenB, 300);
        // Citizens together hold 700 of 1000, one citizen is the
        // single largest holder - yet the controller set for
        // related-party purposes is the CEO (and never a citizen).
        Set<String> controllers = MarketMath.controllerKeys(holdings, ceo);
        assertTrue(controllers.contains(ceo));
        assertFalse(controllers.contains(citizenA));
        assertFalse(controllers.contains(citizenB));
        assertTrue(MarketMath.isCitizenKey(citizenA));
        assertFalse(MarketMath.isCitizenKey(ceo));
    }

    @Test
    void playerMajorityStillJoinsTheControllerSet() {
        String ceo = key(MarketMath.HolderType.PLAYER);
        String whale = key(MarketMath.HolderType.PLAYER);
        Map<String, Integer> holdings = Map.of(ceo, 200, whale, 800);
        Set<String> controllers = MarketMath.controllerKeys(holdings, ceo);
        assertTrue(controllers.contains(ceo));
        assertTrue(controllers.contains(whale));
    }

    // ---------- C-7: redemption-lag spike is capped ----------

    /**
     * The audit's husk: treasury 10,000 redeemed down to 500, N from
     * 1,000 to 50. The lagged formula wants 172.86/share; the live
     * fundamental is 10.00/share, so the usable price caps at
     * 1.5 x 10.00 = 15.00 - the machine harvest is gone.
     */
    @Test
    void redemptionSpikeCapsAtFundamentalMultiple() {
        double fundamental = MarketMath.fundamentalPrice(500, false, 0, 0, 0, 50, cfg);
        assertEquals(10.00, fundamental, 0.001);
        double capped = MarketMath.cappedPrice(172.86, fundamental, cfg);
        assertEquals(15.00, capped, 0.001);
        // An ordinary price under the bound is untouched.
        assertEquals(12.00, MarketMath.cappedPrice(12.00, fundamental, cfg), 0.001);
        // The floor survives even a zero fundamental.
        assertEquals(cfg.minPrice(), MarketMath.cappedPrice(50, 0, cfg), 0.001);
    }

    // ---------- C-8: machines price on book only ----------

    /**
     * A pumped earnings ring (950/day sustained) capitalises to
     * +28.50/share in the published formula - and is worth exactly
     * NOTHING to the machine step: the settled BOOK price reads the
     * net closes only, so the pump has no machine exit.
     */
    @Test
    void settledBookPriceIgnoresTheEarningsRing() {
        List<Double> netCloses = List.of(1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0);
        double book = MarketMath.settledBookPrice(netCloses, false, 0, 0, 1000, cfg);
        assertEquals(1.00, book, 0.001);
        double pumpedCap = MarketMath.marketCapNet(1000, false, 0, 0, 950, cfg);
        assertEquals(29.50, MarketMath.price(pumpedCap, 1000, cfg), 0.001); // formula sees the pump
        assertEquals(1.00, book, 0.001);                                     // machines never do
    }
}
