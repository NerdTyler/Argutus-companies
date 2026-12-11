package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 24 (1.3.22): deposit-jurisdiction tax apportionment.
 * Rates mirror the climate table defaults (fascist 10%, republic
 * 5%, oligarchy 1%, anarchist/warband/wilderness 0) - the math
 * itself takes rates as a function and invents none.
 */
class DepositTaxMathTest {

    private static final Map<String, Double> RATES = Map.of(
            "fascist", 0.10, "republic", 0.05, "oligarchy", 0.01,
            "anarchist", 0.0, "warband", 0.0);

    private static double rate(String gov) {
        return RATES.getOrDefault(gov, 0.0);
    }

    private static DepositTaxMath.Lot lot(String gov, int units) {
        return new DepositTaxMath.Lot(UUID.randomUUID(), gov, units);
    }

    @Test
    void singleJurisdictionTaxesWholeTotal() {
        var r = DepositTaxMath.apportion(1000, 64, List.of(lot("fascist", 64)), null,
                DepositTaxMathTest::rate);
        assertEquals(100.0, r.totalTax(), 0.001);
        assertEquals(900.0, r.net(), 0.001);
        assertEquals(1, r.slices().size());
        assertEquals(100.0, r.slices().get(0).amount(), 0.001);
    }

    @Test
    void mixedJurisdictionsApportionPerUnit() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        var r = DepositTaxMath.apportion(1000, 100, List.of(
                new DepositTaxMath.Lot(a, "fascist", 25),
                new DepositTaxMath.Lot(b, "republic", 75)), null, DepositTaxMathTest::rate);
        // 1000 * (0.25*0.10 + 0.75*0.05) = 25 + 37.50
        assertEquals(62.50, r.totalTax(), 0.001);
        assertEquals(937.50, r.net(), 0.001);
        assertEquals(25.0, r.slices().get(0).amount(), 0.001);
        assertEquals(a, r.slices().get(0).factionId());
        assertEquals(37.50, r.slices().get(1).amount(), 0.001);
        assertEquals(b, r.slices().get(1).factionId());
    }

    @Test
    void wildernessSharePaysNothing() {
        var r = DepositTaxMath.apportion(1000, 100, List.of(
                new DepositTaxMath.Lot(null, null, 60),
                lot("republic", 40)), null, DepositTaxMathTest::rate);
        assertEquals(20.0, r.totalTax(), 0.001);
        assertEquals(980.0, r.net(), 0.001);
        assertEquals(1, r.slices().size());
    }

    @Test
    void zeroRateGovernmentsPayNothing() {
        var r = DepositTaxMath.apportion(1000, 64, List.of(lot("anarchist", 32), lot("warband", 32)),
                null, DepositTaxMathTest::rate);
        assertEquals(0, r.totalTax(), 0.001);
        assertEquals(1000.0, r.net(), 0.001);
        assertTrue(r.slices().isEmpty());
    }

    @Test
    void legacyShareTaxedAtFallback() {
        // 40 of 100 units lotted at republic; the other 60 are the
        // pre-1.3.22 legacy share at the fallback (fascist).
        var r = DepositTaxMath.apportion(1000, 100, List.of(lot("republic", 40)),
                lot("fascist", 0), DepositTaxMathTest::rate);
        assertEquals(20.0 + 60.0, r.totalTax(), 0.001);
        assertEquals(920.0, r.net(), 0.001);
    }

    @Test
    void legacyShareWithWildernessFallbackPaysNothing() {
        var r = DepositTaxMath.apportion(1000, 100, List.of(lot("republic", 40)),
                new DepositTaxMath.Lot(null, null, 0), DepositTaxMathTest::rate);
        assertEquals(20.0, r.totalTax(), 0.001);
    }

    @Test
    void noLotsAllLegacy() {
        var r = DepositTaxMath.apportion(500, 10, List.of(), lot("oligarchy", 0),
                DepositTaxMathTest::rate);
        assertEquals(5.0, r.totalTax(), 0.001);
        assertEquals(495.0, r.net(), 0.001);
    }

    @Test
    void conservationToTheCent() {
        // Awkward total and split: slices round to cents, net is the
        // remainder, net + slices == funded total exactly.
        var r = DepositTaxMath.apportion(333.33, 7, List.of(
                lot("fascist", 2), lot("republic", 3),
                new DepositTaxMath.Lot(null, null, 1)),
                lot("oligarchy", 0), DepositTaxMathTest::rate);
        double slices = r.slices().stream().mapToDouble(DepositTaxMath.Slice::amount).sum();
        assertEquals(r.totalTax(), slices, 0.001);
        assertEquals(333.33, r.net() + slices, 0.001);
        for (var slice : r.slices()) {
            assertEquals(slice.amount(), DepositTaxMath.roundCents(slice.amount()), 0.0001);
        }
    }

    // ---- SPEC 29 (1.3.27): SERVICE single-jurisdiction tax ----

    @Test
    void servicePlayerAcceptorTaxedAtPosterJurisdiction() {
        // Player acceptor, fascist faction poster: 10% to the poster.
        UUID poster = UUID.randomUUID();
        var r = DepositTaxMath.singleJurisdiction(1000,
                new DepositTaxMath.Lot(poster, "fascist", 1), DepositTaxMathTest::rate);
        assertEquals(100.0, r.totalTax(), 0.001);
        assertEquals(900.0, r.net(), 0.001);
        assertEquals(poster, r.slices().get(0).factionId());
    }

    @Test
    void serviceCompanyAcceptorTaxedAtHqNpcOrPlayerLedAlike() {
        // The company branch makes no NPC/player-led distinction:
        // an NPC-led company HQ'd in a republic pays the same 5%.
        UUID hq = UUID.randomUUID();
        var r = DepositTaxMath.singleJurisdiction(1000,
                new DepositTaxMath.Lot(hq, "republic", 1), DepositTaxMathTest::rate);
        assertEquals(50.0, r.totalTax(), 0.001);
        assertEquals(950.0, r.net(), 0.001);
        assertEquals(hq, r.slices().get(0).factionId());
    }

    @Test
    void serviceWildernessAndZeroRatePayNothing() {
        var wild = DepositTaxMath.singleJurisdiction(1000,
                new DepositTaxMath.Lot(null, null, 1), DepositTaxMathTest::rate);
        assertEquals(0, wild.totalTax(), 0.001);
        assertEquals(1000.0, wild.net(), 0.001);
        var none = DepositTaxMath.singleJurisdiction(1000, null, DepositTaxMathTest::rate);
        assertEquals(1000.0, none.net(), 0.001);
        var anarchist = DepositTaxMath.singleJurisdiction(1000, lot("anarchist", 1),
                DepositTaxMathTest::rate);
        assertEquals(0, anarchist.totalTax(), 0.001);
        assertTrue(anarchist.slices().isEmpty());
    }

    @Test
    void serviceTaxConservesToTheCent() {
        var r = DepositTaxMath.singleJurisdiction(333.33, lot("oligarchy", 1),
                DepositTaxMathTest::rate);
        assertEquals(3.33, r.totalTax(), 0.001);
        assertEquals(333.33, r.net() + r.totalTax(), 0.001);
    }

    @Test
    void overLottedRecordCannotTaxPastTotal() {
        var r = DepositTaxMath.apportion(1000, 10, List.of(lot("fascist", 50)),
                null, DepositTaxMathTest::rate);
        assertTrue(r.totalTax() <= 100.0);
        assertEquals(1000.0, r.net() + r.totalTax(), 0.001);
    }
}
