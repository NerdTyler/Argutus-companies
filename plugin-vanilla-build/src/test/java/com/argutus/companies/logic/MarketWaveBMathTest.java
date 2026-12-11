package com.argutus.companies.logic;

import com.argutus.companies.MarketManager;
import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 32 (1.3.30) market-sim wave B: short/margin settlement
 * exact to the cent with losses capped at the escrow, bond pricing
 * /caps/pro-rata default splits, index weights/NAV, the listing
 * codec round-trip for wave B books (malformed-safe, old records
 * degrade), and the exact public API signatures NPCs codes against.
 */
class MarketWaveBMathTest {

    private static final double EPS = 1e-9;

    // ---------- shorts + margin ----------

    @Test
    void marginAndMaintenanceMath() {
        assertEquals(500, MarketWaveBMath.initialMargin(1000, 50), EPS);
        assertEquals(250, MarketWaveBMath.maintenanceRequirement(1000, 25), EPS);
        // Escrow 1425 (950 proceeds + 475 margin on 100 @ 10, 5% spread),
        // price rises to 13: equity 125 < maintenance 325 -> liquidate.
        assertTrue(MarketWaveBMath.belowMaintenance(1425, 100, 13, 25));
        assertFalse(MarketWaveBMath.belowMaintenance(1425, 100, 10, 25));
        // Price 11.50: equity 275, above maintenance 287.50? No: 275 < 287.50.
        assertTrue(MarketWaveBMath.belowMaintenance(1425, 100, 11.50, 25));
        // Price 11: equity 325 >= maintenance 275, below initial 550 -> margin call.
        assertTrue(MarketWaveBMath.marginCall(1425, 100, 11, 50, 25));
        assertFalse(MarketWaveBMath.marginCall(1425, 100, 10, 50, 25)
                && MarketWaveBMath.belowMaintenance(1425, 100, 10, 25));
    }

    @Test
    void borrowFeeAndCaps() {
        assertEquals(1.00, MarketWaveBMath.borrowFee(100, 10, 0.10), EPS);
        assertEquals(0, MarketWaveBMath.borrowFee(0, 10, 0.10), EPS);
        assertEquals(200, MarketWaveBMath.shortCapShares(1000, 20), EPS);
        assertEquals(100, MarketWaveBMath.shortCapShares(1000, 10), EPS);
        assertEquals(0, MarketWaveBMath.shortCapShares(0, 20), EPS);
    }

    @Test
    void coverSettlementExactWithGainTax() {
        // Short 100 @ 10: proceeds 950 (5% spread), collateral 500,
        // fees paid 10. Cover all @ 8: value 800, spread 40, cost 840.
        // Gain = 950 - 800 - 10 = 140; tax 5% = 7; payout = 1450-840-7.
        var s = MarketWaveBMath.coverSettlement(950, 500, 10, 100, 100, 8, 5, 0.05);
        assertEquals(800, s.coverValue(), EPS);
        assertEquals(40, s.coverSpread(), EPS);
        assertEquals(140, s.realisedGain(), EPS);
        assertEquals(7, s.tax(), EPS);
        assertEquals(603, s.payout(), EPS);
        assertEquals(1450, s.payout() + s.coverCost() + s.tax(), EPS);
        assertFalse(s.cappedAtEscrow());
    }

    @Test
    void coverSettlementPartialProRata() {
        var s = MarketWaveBMath.coverSettlement(950, 500, 10, 100, 50, 8, 5, 0.05);
        assertEquals(475, s.releasedProceeds(), EPS);
        assertEquals(250, s.releasedCollateral(), EPS);
        assertEquals(70, s.realisedGain(), EPS);
        assertEquals(725, s.payout() + s.coverCost() + s.tax(), EPS);
    }

    @Test
    void coverSettlementLossCappedAtEscrow() {
        // Price doubles: cover cost 2100 > escrow 1450. Payout 0,
        // tax 0, cover cost capped at the escrow - no mint.
        var s = MarketWaveBMath.coverSettlement(950, 500, 10, 100, 100, 20, 5, 0.05);
        assertTrue(s.cappedAtEscrow());
        assertEquals(1450, s.coverCost(), EPS);
        assertEquals(0, s.payout(), EPS);
        assertEquals(0, s.tax(), EPS);
        assertEquals(1450, s.coverValue() + s.coverSpread(), EPS);
    }

    @Test
    void coverSettlementLossNoTax() {
        var s = MarketWaveBMath.coverSettlement(950, 500, 0, 100, 100, 11, 5, 0.10);
        assertEquals(-150, s.realisedGain(), EPS);
        assertEquals(0, s.tax(), EPS);
        assertEquals(1450, s.payout() + s.coverCost(), EPS);
    }

    // ---------- bonds ----------

    @Test
    void bondCapAndAutoCoupon() {
        assertEquals(5000, MarketWaveBMath.bondCapFace(10000, 50), EPS);
        assertEquals(0, MarketWaveBMath.bondCapFace(-5, 50), EPS);
        // No leverage: base coupon. Half-levered: base + 0.5*4.
        assertEquals(2, MarketWaveBMath.autoCouponPercent(2, 0, 10000, 4, 0.5, 10), EPS);
        assertEquals(4, MarketWaveBMath.autoCouponPercent(2, 5000, 10000, 4, 0.5, 10), EPS);
        // Clamped to the band.
        assertEquals(10, MarketWaveBMath.autoCouponPercent(2, 999999, 10000, 4, 0.5, 10), EPS);
    }

    @Test
    void bondPriceSignalsCredit() {
        // Coupon at base, periods left: par.
        assertEquals(1.0, MarketWaveBMath.bondPricePerFace(2, 2, 4, false, false), EPS);
        // Rich coupon: premium. Missed: penalty. Defaulted: zero.
        assertTrue(MarketWaveBMath.bondPricePerFace(6, 2, 4, false, false) > 1.0);
        assertEquals(0.75, MarketWaveBMath.bondPricePerFace(2, 2, 4, true, false), EPS);
        assertEquals(0, MarketWaveBMath.bondPricePerFace(6, 2, 4, false, true), EPS);
        assertEquals(20, MarketWaveBMath.couponDue(1000, 2), EPS);
    }

    @Test
    void proRataExactSumsToTotal() {
        Map<String, Double> claims = Map.of("a", 100.0, "b", 100.0, "c", 100.0);
        Map<String, Double> split = MarketWaveBMath.proRataExact(100, claims);
        double sum = split.values().stream().mapToDouble(Double::doubleValue).sum();
        assertEquals(100, Math.round(sum * 100) / 100.0, EPS);
        Map<String, Double> uneven = MarketWaveBMath.proRataExact(37.53,
                Map.of("x", 1000.0, "y", 1.0, "z", 333.33));
        assertEquals(37.53, Math.round(uneven.values().stream()
                .mapToDouble(Double::doubleValue).sum() * 100) / 100.0, EPS);
        assertEquals(0, MarketWaveBMath.proRataExact(0, claims).get("a"), EPS);
    }

    // ---------- index fund ----------

    @Test
    void indexWeightsAndUnitPrice() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<UUID, Double> w = MarketWaveBMath.indexWeights(Map.of(a, 300.0, b, 100.0));
        assertEquals(0.75, w.get(a), EPS);
        assertEquals(0.25, w.get(b), EPS);
        assertEquals(100, MarketWaveBMath.unitPrice(0, 0, 100), EPS);
        assertEquals(110, MarketWaveBMath.unitPrice(1100, 10, 100), EPS);
        assertEquals(5, MarketWaveBMath.managementFee(1000, 0.5), EPS);
    }

    @Test
    void readoutLinesNameTheFacts() {
        String line = MarketWaveBMath.waveBLine(112.5, 3, 40, 5000, 1);
        assertTrue(line.contains("112.50") && line.contains("40 shares")
                && line.contains("1 defaulted"));
        String bond = MarketWaveBMath.bondLine("Acme", 1000, 2, 21, 1.0, "active");
        assertTrue(bond.contains("Acme") && bond.contains("21 close"));
    }

    // ---------- model accounting ----------

    @Test
    void lentSharesCountInOutstanding() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setAuthorized(10000);
        l.addShares("PLAYER:" + UUID.randomUUID(), 1000);
        l.setMakerShares(50);
        assertEquals(1050, l.outstanding());
        MarketListing.ShortPosition pos = new MarketListing.ShortPosition();
        pos.setShares(50);
        pos.setLentFromMaker(50);
        // Borrow from maker: maker -> lent, outstanding unchanged.
        l.setMakerShares(0);
        l.shorts().put("CITIZEN:" + UUID.randomUUID(), pos);
        assertEquals(1050, l.outstanding());
        assertEquals(50, l.lentShares());
        // Borrow from pool: outstanding rises until cover.
        MarketListing.ShortPosition pool = new MarketListing.ShortPosition();
        pool.setShares(100);
        l.shorts().put("COMPANY:" + UUID.randomUUID(), pool);
        assertEquals(1150, l.outstanding());
        assertEquals(8850, l.poolShares());
    }

    @Test
    void fundHolderIsNeverAController() {
        String fund = "FUND:" + MarketManager.INDEX_FUND_ID;
        Map<String, Integer> holdings = Map.of(fund, 900, "PLAYER:" + UUID.randomUUID(), 100);
        assertEquals(fund, MarketMath.majorityHolder(holdings));
        String ceo = "PLAYER:" + UUID.randomUUID();
        assertFalse(MarketMath.controllerKeys(holdings, ceo).contains(fund));
        assertTrue(MarketMath.isFundKey(fund));
    }

    // ---------- codec ----------

    @Test
    void waveBCodecRoundTrip() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setListed(true);
        l.setAuthorized(10000);
        String citizen = "CITIZEN:" + UUID.randomUUID();
        MarketListing.ShortPosition pos = new MarketListing.ShortPosition();
        pos.setShares(40);
        pos.setLentFromMaker(15);
        pos.setProceeds(380.50);
        pos.setCollateral(200);
        pos.setFeesPaid(3.25);
        pos.setOpenedAt(123456L);
        l.shorts().put(citizen, pos);
        MarketListing.BondIssue issue = new MarketListing.BondIssue();
        issue.setFaceOutstanding(1000);
        issue.setInventoryFace(250);
        issue.setCouponPercent(3.5);
        issue.setTermDays(30);
        issue.setIssuedAt(999L);
        issue.setClosesElapsed(7);
        issue.setStatus(MarketListing.BondIssue.MISSED);
        issue.setMissedCloses(1);
        issue.setArrearsCoupon(35);
        l.bondIssues().add(issue);
        l.addBondFace(issue.id(), citizen, 400);
        MarketListing.BondOffer offer = new MarketListing.BondOffer();
        offer.setIssueId(issue.id());
        offer.setSellerKey(citizen);
        offer.setFace(100);
        offer.setPricePerFace(0.95);
        l.bondOffers().add(offer);
        l.setFundCash(1234.56);
        l.fundUnits().put(citizen, 12.5);
        l.setRevision(3);
        l.setWriter("test");

        MarketListing back = RecordCodec.decodeListing(RecordCodec.encodeListing(l));
        MarketListing.ShortPosition bp = back.shorts().get(citizen);
        assertNotNull(bp);
        assertEquals(40, bp.shares());
        assertEquals(15, bp.lentFromMaker());
        assertEquals(380.50, bp.proceeds(), EPS);
        assertEquals(200, bp.collateral(), EPS);
        assertEquals(3.25, bp.feesPaid(), EPS);
        assertEquals(1, back.bondIssues().size());
        MarketListing.BondIssue bi = back.bondIssues().get(0);
        assertEquals(issue.id(), bi.id());
        assertEquals(1000, bi.faceOutstanding(), EPS);
        assertEquals(250, bi.inventoryFace(), EPS);
        assertEquals(MarketListing.BondIssue.MISSED, bi.status());
        assertEquals(35, bi.arrearsCoupon(), EPS);
        assertEquals(400, back.bondFaceOf(issue.id(), citizen), EPS);
        assertEquals(1, back.bondOffers().size());
        assertEquals(0.95, back.bondOffers().get(0).pricePerFace(), EPS);
        assertEquals(1234.56, back.fundCash(), EPS);
        assertEquals(12.5, back.fundUnitsOf(citizen), EPS);
    }

    @Test
    void waveBOldAndMalformedRecordsDegrade() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setRevision(1);
        l.setWriter("test");
        Map<String, String> fields = new HashMap<>(RecordCodec.encodeListing(l));
        // Pre-1.3.30 record: wave B fields absent entirely.
        fields.keySet().removeIf(k -> k.startsWith("shorts") || k.startsWith("bond")
                || k.startsWith("fund"));
        MarketListing old = RecordCodec.decodeListing(fields);
        assertTrue(old.shorts().isEmpty() && old.bondIssues().isEmpty()
                && old.fundUnits().isEmpty() && old.fundCash() == 0);
        // Malformed wave B entries are skipped, never sink the record.
        fields.put("shorts", "garbage;also=bad:entries");
        fields.put("bond-issues", "not-a-uuid=1:2:3");
        fields.put("bond-holdings", "junk");
        fields.put("bond-offers", "junk");
        fields.put("fund-cash", "NaN-ish");
        fields.put("fund-units", "junk=abc");
        MarketListing degraded = RecordCodec.decodeListing(fields);
        assertTrue(degraded.shorts().isEmpty());
        assertTrue(degraded.bondIssues().isEmpty());
        assertEquals(0, degraded.fundCash(), EPS);
    }

    @Test
    void absorbFromCopiesWaveBBooks() {
        MarketListing src = new MarketListing(UUID.randomUUID());
        MarketListing.ShortPosition pos = new MarketListing.ShortPosition();
        pos.setShares(10);
        src.shorts().put("PLAYER:" + UUID.randomUUID(), pos);
        src.setFundCash(50);
        MarketListing dst = new MarketListing(src.companyId());
        dst.absorbFrom(src);
        assertEquals(10, dst.lentShares());
        assertEquals(50, dst.fundCash(), EPS);
        // Deep copy: mutating the source does not leak.
        pos.setShares(99);
        assertEquals(10, dst.lentShares());
    }

    // ---------- public API signatures (exact, NPCs reflective-optional) ----------

    @Test
    void publicApiSignaturesExact() throws Exception {
        assertEquals(String.class, MarketManager.class
                .getMethod("citizenShort", UUID.class, UUID.class, int.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("citizenCover", UUID.class, UUID.class, int.class).getReturnType());
        assertEquals(int.class, MarketManager.class
                .getMethod("citizenShortShares", UUID.class, UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("companyShort", UUID.class, UUID.class, int.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("companyCover", UUID.class, UUID.class, int.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("bondLine", UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("citizenBuyBond", UUID.class, UUID.class, double.class).getReturnType());
        assertEquals(double.class, MarketManager.class
                .getMethod("citizenBondValue", UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("companyBuyBond", UUID.class, UUID.class, double.class).getReturnType());
        assertEquals(double.class, MarketManager.class
                .getMethod("indexUnitPrice").getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("citizenBuyIndex", UUID.class, double.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("citizenSellIndex", UUID.class, double.class).getReturnType());
        assertEquals(double.class, MarketManager.class
                .getMethod("citizenIndexValue", UUID.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("companyBuyIndex", UUID.class, double.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("companySellIndex", UUID.class, double.class).getReturnType());
        assertEquals(String.class, MarketManager.class
                .getMethod("marketWaveBLine").getReturnType());
    }
}
