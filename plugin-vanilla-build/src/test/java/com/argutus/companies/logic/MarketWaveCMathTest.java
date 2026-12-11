package com.argutus.companies.logic;

import com.argutus.companies.MarketManager;
import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 33 (1.3.31) market-sim wave C: option premium/escrow/
 * settlement exact to the cent with writer loss capped at escrow,
 * commodity spot movement + zero-sum futures pool settlement,
 * proxy threshold/tally, bank confidence/panic/collapse splits,
 * the listing codec round-trip for wave C books (malformed-safe,
 * old records degrade), and the exact public API signatures NPCs
 * codes against.
 */
class MarketWaveCMathTest {

    private static final double EPS = 1e-9;

    // ---------- options ----------

    @Test
    void volatilityFromPriceHistory() {
        // Flat history: floor. Empty/short: floor. Wild: above floor, capped.
        assertEquals(0.02, MarketWaveCMath.volatility(List.of(10.0, 10.0, 10.0, 10.0), 0.02, 0.5), EPS);
        assertEquals(0.02, MarketWaveCMath.volatility(List.of(), 0.02, 0.5), EPS);
        assertEquals(0.02, MarketWaveCMath.volatility(null, 0.02, 0.5), EPS);
        double wild = MarketWaveCMath.volatility(List.of(10.0, 20.0, 5.0, 20.0, 5.0), 0.02, 0.5);
        assertEquals(0.5, wild, EPS);
        double mild = MarketWaveCMath.volatility(List.of(10.0, 10.5, 10.2, 10.8, 10.4), 0.02, 0.5);
        assertTrue(mild > 0.02 && mild < 0.5);
    }

    @Test
    void premiumScalesWithVolatilitySentimentAndTerm() {
        double calm = MarketWaveCMath.optionPremium(10, 10, 1, 0.02, 0, 14, 2, 40, 4);
        double wild = MarketWaveCMath.optionPremium(10, 10, 1, 0.30, 0, 14, 2, 40, 4);
        double newsy = MarketWaveCMath.optionPremium(10, 10, 1, 0.02, 0.25, 14, 2, 40, 4);
        double longer = MarketWaveCMath.optionPremium(10, 10, 1, 0.02, 0, 60, 2, 40, 4);
        assertTrue(wild > calm);
        assertTrue(newsy > calm);
        assertTrue(longer > calm);
        // Deterministic: same inputs, same cents. Scales by contracts.
        assertEquals(calm, MarketWaveCMath.optionPremium(10, 10, 1, 0.02, 0, 14, 2, 40, 4), EPS);
        assertEquals(MarketWaveCMath.round2(calm * 3),
                MarketWaveCMath.optionPremium(10, 10, 3, 0.02, 0, 14, 2, 40, 4), 0.02);
        // Never free, never negative.
        assertTrue(MarketWaveCMath.optionPremium(0.01, 1, 1, 0, 0, 1, 0, 0, 0) >= 0.01);
        assertEquals(0, MarketWaveCMath.optionPremium(0, 10, 1, 0.1, 0, 14, 2, 40, 4), EPS);
    }

    @Test
    void escrowIntrinsicAndSettlementExact() {
        assertEquals(500, MarketWaveCMath.optionEscrow(10, 10, 10, 50), EPS);
        // Call strike 10, close 13, 10 shares x 2 contracts: intrinsic 60.
        assertEquals(60, MarketWaveCMath.intrinsic(true, 10, 13, 10, 2), EPS);
        assertEquals(0, MarketWaveCMath.intrinsic(true, 10, 8, 10, 2), EPS);
        // Put strike 10, close 7: intrinsic 60.
        assertEquals(60, MarketWaveCMath.intrinsic(false, 10, 7, 10, 2), EPS);
        assertEquals(0, MarketWaveCMath.intrinsic(false, 10, 12, 10, 2), EPS);
        var s = MarketWaveCMath.optionSettlement(100, 60);
        assertEquals(60, s.payout(), EPS);
        assertEquals(40, s.remainder(), EPS);
        assertFalse(s.cappedAtEscrow());
        // Loss capped at escrow: intrinsic 250 against escrow 100.
        var capped = MarketWaveCMath.optionSettlement(100, 250);
        assertEquals(100, capped.payout(), EPS);
        assertEquals(0, capped.remainder(), EPS);
        assertTrue(capped.cappedAtEscrow());
        assertEquals(100, capped.payout() + capped.remainder(), EPS);
    }

    @Test
    void premiumSplitUniformTaxExact() {
        var split = MarketWaveCMath.premiumSplit(100, 0.05);
        assertEquals(5, split.tax(), EPS);
        assertEquals(95, split.writerNet(), EPS);
        var zero = MarketWaveCMath.premiumSplit(33.33, 0);
        assertEquals(0, zero.tax(), EPS);
        assertEquals(33.33, zero.writerNet(), EPS);
        var odd = MarketWaveCMath.premiumSplit(10.01, 0.10);
        assertEquals(10.01, odd.tax() + odd.writerNet(), EPS);
    }

    @Test
    void optionValueCapsAtEscrow() {
        // Intrinsic 60 + half the 20 premium as time value = 70.
        assertEquals(70, MarketWaveCMath.optionValue(100, 60, 20, 7, 14), EPS);
        // Capped at the escrow that backs it.
        assertEquals(100, MarketWaveCMath.optionValue(100, 500, 20, 7, 14), EPS);
        // At expiry only intrinsic remains.
        assertEquals(60, MarketWaveCMath.optionValue(100, 60, 20, 0, 14), EPS);
    }

    // ---------- futures ----------

    @Test
    void commodityNames() {
        assertEquals("wheat", MarketWaveCMath.commodity(" Wheat "));
        assertEquals("iron", MarketWaveCMath.commodity("IRON"));
        assertEquals("gold", MarketWaveCMath.commodity("gold"));
        assertNull(MarketWaveCMath.commodity("diamond"));
        assertNull(MarketWaveCMath.commodity(null));
    }

    @Test
    void spotMovesDeterministicBounded() {
        // War pressure lifts iron; harvest cycle moves wheat; clamp binds.
        double calm = MarketWaveCMath.spotNext("iron", 50, 50, 0, 0, 1, 28, 8);
        double war = MarketWaveCMath.spotNext("iron", 50, 50, 0, 1, 1, 28, 8);
        assertTrue(war > calm);
        double wheatA = MarketWaveCMath.spotNext("wheat", 10, 10, 0, 0, 7, 28, 8);
        double wheatB = MarketWaveCMath.spotNext("wheat", 10, 10, 0, 0, 21, 28, 8);
        assertTrue(wheatA != wheatB);
        // Mean reversion: far above base drifts down, far below drifts up.
        assertTrue(MarketWaveCMath.spotNext("gold", 400, 200, 0, 0, 1, 28, 8) < 400);
        assertTrue(MarketWaveCMath.spotNext("gold", 100, 200, 0, 0, 1, 28, 8) > 100);
        // Per-close move clamp + floor at a tenth of base.
        double jumped = MarketWaveCMath.spotNext("iron", 50, 50, 1, 1, 1, 28, 8);
        assertTrue(jumped <= 54.0 + EPS);
        assertTrue(MarketWaveCMath.spotNext("iron", 1, 50, -1, 0, 1, 28, 8) >= 5.0 - EPS);
        // Deterministic.
        assertEquals(war, MarketWaveCMath.spotNext("iron", 50, 50, 0, 1, 1, 28, 8), EPS);
    }

    @Test
    void futureMarginAndPnl() {
        assertEquals(125, MarketWaveCMath.futureMargin(50, 10, 1, 25), EPS);
        assertEquals(100, MarketWaveCMath.futurePnl(true, 50, 60, 10, 1), EPS);
        assertEquals(-100, MarketWaveCMath.futurePnl(false, 50, 60, 10, 1), EPS);
        assertEquals(100, MarketWaveCMath.futurePnl(false, 50, 40, 10, 1), EPS);
        assertEquals(225, MarketWaveCMath.futureValue(125, 100), EPS);
        assertEquals(0, MarketWaveCMath.futureValue(125, -500), EPS);
    }

    @Test
    void futureSettlementZeroSumExact() {
        // Long margin 125 gains 100; short margin 125 loses 100; tax 5% on gain.
        Map<String, Double> margins = Map.of("a", 125.0, "b", 125.0);
        Map<String, Double> pnls = Map.of("a", 100.0, "b", -100.0);
        var legs = MarketWaveCMath.futureSettlement(margins, pnls, 0.05);
        assertEquals(220, legs.get("a").payout(), EPS); // 125 + 100 - 5 tax
        assertEquals(5, legs.get("a").tax(), EPS);
        assertEquals(25, legs.get("b").payout(), EPS);  // 125 - 100 forfeit
        double total = legs.values().stream().mapToDouble(l -> l.payout() + l.tax()).sum();
        assertEquals(250, total, EPS);
    }

    @Test
    void futureSettlementPoolShortCapsProRata() {
        // One-sided winner: no counterparty posted, gain pays 0, margin returns.
        var solo = MarketWaveCMath.futureSettlement(Map.of("a", 125.0), Map.of("a", 100.0), 0.05);
        assertEquals(125, solo.get("a").payout(), EPS);
        assertEquals(0, solo.get("a").gain(), EPS);
        // Two winners claim 100 each, one loser forfeits 100: half each, exact pool.
        Map<String, Double> margins = new HashMap<>(Map.of("a", 125.0, "b", 125.0, "c", 125.0));
        Map<String, Double> pnls = Map.of("a", 100.0, "b", 100.0, "c", -100.0);
        var legs = MarketWaveCMath.futureSettlement(margins, pnls, 0);
        assertEquals(50, legs.get("a").gain(), EPS);
        assertEquals(50, legs.get("b").gain(), EPS);
        double total = legs.values().stream().mapToDouble(l -> l.payout() + l.tax()).sum();
        assertEquals(375, total, EPS);
        // Loser loss capped at margin.
        var capped = MarketWaveCMath.futureSettlement(
                Map.of("a", 50.0, "b", 50.0), Map.of("a", 500.0, "b", -500.0), 0);
        assertEquals(0, capped.get("b").payout(), EPS);
        assertEquals(100, capped.get("a").payout(), EPS);
    }

    // ---------- proxy fights ----------

    @Test
    void proxyThresholdAndTally() {
        assertTrue(MarketWaveCMath.proxyThresholdMet(150, 1000, 15));
        assertFalse(MarketWaveCMath.proxyThresholdMet(149, 1000, 15));
        assertFalse(MarketWaveCMath.proxyThresholdMet(0, 1000, 15));
        Map<String, Integer> holdings = Map.of("a", 300, "b", 200, "c", 100);
        var pass = MarketWaveCMath.proxyTally(
                Map.of("a", true, "b", false), holdings, 1000, 25);
        assertEquals(300, pass.supportShares());
        assertEquals(200, pass.opposeShares());
        assertTrue(pass.passed());
        // Support beats opposition but misses quorum: fails.
        var thin = MarketWaveCMath.proxyTally(Map.of("c", true), holdings, 1000, 25);
        assertFalse(thin.passed());
        // Quorum met but opposition heavier: fails.
        var beaten = MarketWaveCMath.proxyTally(
                Map.of("a", false, "b", true, "c", true), holdings, 1000, 25);
        assertFalse(beaten.passed());
        // Votes from non-holders weigh nothing.
        var ghost = MarketWaveCMath.proxyTally(Map.of("zz", true), holdings, 1000, 25);
        assertEquals(0, ghost.supportShares());
        assertFalse(ghost.passed());
    }

    // ---------- bank runs ----------

    @Test
    void confidenceTargetAndSteps() {
        double sound = MarketWaveCMath.confidenceTarget(10000, 5000, 0.1, false, false, 0);
        double shaky = MarketWaveCMath.confidenceTarget(1000, 5000, -0.2, true, true, 2);
        assertTrue(sound > 0.8);
        assertTrue(shaky < 0.35);
        // No deposits: nothing to run on.
        assertTrue(MarketWaveCMath.confidenceTarget(0, 0, 0, false, false, 0) > 0.8);
        // Falls fast, rises slow, bounded.
        assertEquals(0.55, MarketWaveCMath.confidenceNext(0.8, 0.2, 0.25, 0.05), EPS);
        assertEquals(0.45, MarketWaveCMath.confidenceNext(0.4, 0.9, 0.25, 0.05), EPS);
        assertEquals(0.2, MarketWaveCMath.confidenceNext(0.3, 0.2, 0.25, 0.05), EPS);
        // Bad news hits immediately.
        assertTrue(MarketWaveCMath.confidenceAfterNews(0.8, -0.1) < 0.8);
        assertEquals(0.8, MarketWaveCMath.confidenceAfterNews(0.8, 0), EPS);
        assertTrue(MarketWaveCMath.panic(0.3, 0.35));
        assertFalse(MarketWaveCMath.panic(0.35, 0.35));
    }

    @Test
    void bailoutNeedAndCollapseExact() {
        assertEquals(4000, MarketWaveCMath.bailoutNeed(1000, 5000), EPS);
        assertEquals(0, MarketWaveCMath.bailoutNeed(6000, 5000), EPS);
        Map<String, Double> claims = Map.of("a", 3000.0, "b", 1000.0, "c", 1000.0);
        var payouts = MarketWaveCMath.collapsePayouts(2500, claims);
        assertEquals(1500, payouts.get("a"), EPS);
        assertEquals(500, payouts.get("b"), EPS);
        assertEquals(500, payouts.get("c"), EPS);
        assertEquals(2500, payouts.values().stream().mapToDouble(Double::doubleValue).sum(), EPS);
        // Odd cents still sum exact.
        var odd = MarketWaveCMath.collapsePayouts(100.01, Map.of("a", 1.0, "b", 1.0, "c", 1.0));
        assertEquals(100.01, odd.values().stream().mapToDouble(Double::doubleValue).sum(), EPS);
        // No assets: everyone gets zero, nothing minted.
        var empty = MarketWaveCMath.collapsePayouts(0, claims);
        assertTrue(empty.values().stream().allMatch(v -> v == 0));
    }

    // ---------- codec round-trip ----------

    @Test
    void listingCodecRoundTripsWaveC() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setListed(true);
        l.setRevision(3);
        l.setWriter("test");
        MarketListing.OptionContract o = new MarketListing.OptionContract();
        o.setWriterKey("COMPANY:" + UUID.randomUUID());
        o.setBuyerKey("CITIZEN:" + UUID.randomUUID());
        o.setCall(false);
        o.setContracts(3);
        o.setStrike(12.5);
        o.setPremium(44.25);
        o.setEscrow(187.5);
        o.setTermDays(14);
        o.setClosesElapsed(2);
        o.setStatus(MarketListing.OptionContract.OPEN);
        l.options().add(o);
        MarketListing.FutureContract f = new MarketListing.FutureContract();
        f.setHolderKey("PLAYER:" + UUID.randomUUID());
        f.setCommodity("iron");
        f.setLongSide(false);
        f.setContracts(2);
        f.setEntrySpot(51.25);
        f.setMargin(256.25);
        f.setTermDays(14);
        f.setClosesElapsed(1);
        l.futures().add(f);
        l.spotPrices().put("iron", 52.0);
        l.spotPrices().put("wheat", 10.5);
        l.setFuturesCloses(9);
        MarketListing.ProxyFight fight = new MarketListing.ProxyFight();
        fight.setRaiderKey("COMPANY:" + UUID.randomUUID());
        fight.setAppointee(UUID.randomUUID());
        fight.setClosesLeft(4);
        fight.setWhiteKnightKey("FACTION:" + UUID.randomUUID());
        fight.setStartedAt(123456789L);
        fight.votes().put("PLAYER:" + UUID.randomUUID(), true);
        fight.votes().put("CITIZEN:" + UUID.randomUUID(), false);
        l.setProxyFight(fight);
        l.setProxyCooldownCloses(3);
        l.setBankConfidence(0.42);
        l.setCrisisCloses(1);
        l.setBankCollapsed(false);

        Map<String, String> fields = RecordCodec.encodeListing(l);
        MarketListing back = RecordCodec.decodeListing(fields);
        assertEquals(1, back.options().size());
        var bo = back.options().get(0);
        assertEquals(o.id(), bo.id());
        assertEquals(o.writerKey(), bo.writerKey());
        assertEquals(o.buyerKey(), bo.buyerKey());
        assertFalse(bo.call());
        assertEquals(3, bo.contracts());
        assertEquals(12.5, bo.strike(), EPS);
        assertEquals(187.5, bo.escrow(), EPS);
        assertEquals(MarketListing.OptionContract.OPEN, bo.status());
        assertEquals(1, back.futures().size());
        var bf = back.futures().get(0);
        assertEquals("iron", bf.commodity());
        assertFalse(bf.longSide());
        assertEquals(51.25, bf.entrySpot(), EPS);
        assertEquals(256.25, bf.margin(), EPS);
        assertEquals(52.0, back.spotPrices().get("iron"), EPS);
        assertEquals(9, back.futuresCloses());
        assertNotNull(back.proxyFight());
        assertEquals(fight.raiderKey(), back.proxyFight().raiderKey());
        assertEquals(fight.appointee(), back.proxyFight().appointee());
        assertEquals(4, back.proxyFight().closesLeft());
        assertEquals(fight.whiteKnightKey(), back.proxyFight().whiteKnightKey());
        assertEquals(2, back.proxyFight().votes().size());
        assertEquals(3, back.proxyCooldownCloses());
        assertEquals(0.42, back.bankConfidence(), EPS);
        assertEquals(1, back.crisisCloses());
        assertFalse(back.bankCollapsed());
    }

    @Test
    void oldRecordWithoutWaveCFieldsDegrades() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setRevision(1);
        l.setWriter("test");
        Map<String, String> fields = RecordCodec.encodeListing(l);
        fields.remove("options");
        fields.remove("futures");
        fields.remove("spot-prices");
        fields.remove("futures-closes");
        fields.remove("proxy-fight");
        fields.remove("proxy-cooldown-closes");
        fields.remove("bank-confidence");
        fields.remove("crisis-closes");
        fields.remove("bank-collapsed");
        MarketListing back = RecordCodec.decodeListing(fields);
        assertTrue(back.options().isEmpty());
        assertTrue(back.futures().isEmpty());
        assertTrue(back.spotPrices().isEmpty());
        assertNull(back.proxyFight());
        assertEquals(-1, back.bankConfidence(), EPS);
        assertFalse(back.bankCollapsed());
    }

    @Test
    void malformedWaveCEntriesSkipped() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setRevision(1);
        l.setWriter("test");
        Map<String, String> fields = RecordCodec.encodeListing(l);
        fields.put("options", "garbage;also=bad:entries");
        fields.put("futures", "nonsense");
        fields.put("spot-prices", "iron=notanumber");
        fields.put("proxy-fight", "broken");
        MarketListing back = RecordCodec.decodeListing(fields);
        assertTrue(back.options().isEmpty());
        assertTrue(back.futures().isEmpty());
        assertTrue(back.spotPrices().isEmpty());
        assertNull(back.proxyFight());
    }

    // ---------- public API ----------

    @Test
    void publicApiSignaturesExact() throws Exception {
        assertEquals(String.class, MarketManager.class.getMethod("citizenBuyOption",
                UUID.class, UUID.class, boolean.class, int.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("companyBuyOption",
                UUID.class, UUID.class, boolean.class, int.class).getReturnType());
        assertEquals(double.class, MarketManager.class.getMethod("citizenOptionValue",
                UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("citizenOpenFuture",
                UUID.class, String.class, boolean.class, int.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("companyOpenFuture",
                UUID.class, String.class, boolean.class, int.class).getReturnType());
        assertEquals(double.class, MarketManager.class.getMethod("citizenFutureValue",
                UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("proxyLine",
                UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("citizenProxyVote",
                UUID.class, UUID.class, boolean.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("bankRunLine",
                UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("citizenPanicWithdraw",
                UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class.getMethod("marketWaveCLine",
                UUID.class).getReturnType());
    }
}
