package com.argutus.companies.logic;

import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 31 (1.3.29) market-sim wave A pure math: sentiment clamp /
 * decay, reserve-backed maker quotes and fills, spread and dividend
 * -tax splits exact to the cent, earnings/maker lines, and the
 * listing codec round-trip for the new fields (malformed-safe).
 */
class MarketSimMathTest {

    private static final double EPS = 1e-9;

    // ---------- sentiment ----------

    @Test
    void sentimentClampsToCapBothWays() {
        assertEquals(0.25, MarketSimMath.applySentiment(0.20, 0.50, 0.25), EPS);
        assertEquals(-0.25, MarketSimMath.applySentiment(-0.20, -0.50, 0.25), EPS);
        assertEquals(0.10, MarketSimMath.applySentiment(0.05, 0.05, 0.25), EPS);
        assertEquals(0, MarketSimMath.applySentiment(0, Double.NaN, 0.25), EPS);
        assertEquals(0.25, MarketSimMath.clampSentiment(99, 0.25), EPS);
    }

    @Test
    void sentimentDecaysTowardZeroAtClose() {
        assertEquals(0.125, MarketSimMath.decaySentiment(0.25, 50, 0.25), EPS);
        assertEquals(-0.0625, MarketSimMath.decaySentiment(-0.125, 50, 0.25), EPS);
        assertEquals(0, MarketSimMath.decaySentiment(0.25, 100, 0.25), EPS);
        double v = 0.25;
        for (int i = 0; i < 10; i++) {
            v = MarketSimMath.decaySentiment(v, 50, 0.25);
        }
        assertTrue(Math.abs(v) < 0.001, "news is a nudge, never a new anchor");
    }

    @Test
    void sentimentPriceIsBoundedByCap() {
        assertEquals(12.50, MarketSimMath.sentimentPrice(10, 0.25, 0.25), EPS);
        assertEquals(7.50, MarketSimMath.sentimentPrice(10, -0.25, 0.25), EPS);
        // Even a stored sentiment past the cap cannot move price past it.
        assertEquals(12.50, MarketSimMath.sentimentPrice(10, 5.0, 0.25), EPS);
        assertEquals(10.0, MarketSimMath.sentimentPrice(10, 0, 0.25), EPS);
    }

    // ---------- market maker ----------

    @Test
    void makerBidRefusesHonestlyWhenUnfundedOrFull() {
        assertEquals(0, MarketSimMath.makerBid(10, 5, 0, 0, 100), EPS);      // empty reserve
        assertEquals(0, MarketSimMath.makerBid(10, 5, 1000, 100, 100), EPS); // inventory cap
        assertEquals(0, MarketSimMath.makerBid(0, 5, 1000, 0, 100), EPS);    // no price
        assertEquals(0, MarketSimMath.makerAsk(10, 5, 1000, 0, 100), EPS);   // no inventory
    }

    @Test
    void makerQuotesWidenAsReserveThins() {
        double fullBid = MarketSimMath.makerBid(10, 5, 100_000, 0, 100);
        double thinBid = MarketSimMath.makerBid(10, 5, 10, 0, 100);
        assertEquals(9.50, fullBid, EPS);            // base 5% half-spread, reserve full
        assertTrue(thinBid < fullBid && thinBid > 0, "thin reserve widens the bid");
        double ask = MarketSimMath.makerAsk(10, 5, 100_000, 50, 100);
        assertEquals(10.50, ask, EPS);
        assertTrue(fullBid < 10 && 10 < ask, "bid < close < ask");
    }

    @Test
    void makerSellFillBoundedByRequestRoomAndReserve() {
        // Reserve binds: 95 / 9.50 = 10 shares.
        assertEquals(10, MarketSimMath.makerSellFill(50, 0, 100, 95, 9.50));
        // Inventory room binds.
        assertEquals(5, MarketSimMath.makerSellFill(50, 95, 100, 100_000, 9.50));
        // Request binds.
        assertEquals(3, MarketSimMath.makerSellFill(3, 0, 100, 100_000, 9.50));
        // Nothing unfunded ever fills.
        assertEquals(0, MarketSimMath.makerSellFill(50, 0, 100, 0, 9.50));
        assertEquals(0, MarketSimMath.makerSellFill(50, 0, 100, 1000, 0));
        // Payout never exceeds the reserve that funded it.
        int fill = MarketSimMath.makerSellFill(1000, 0, 1000, 123.45, 9.50);
        assertTrue(fill * 9.50 <= 123.45 + EPS);
    }

    @Test
    void inventoryCapIsPercentOfOutstanding() {
        assertEquals(100, MarketSimMath.inventoryCapShares(1000, 10));
        assertEquals(0, MarketSimMath.inventoryCapShares(0, 10));
        assertEquals(0, MarketSimMath.inventoryCapShares(1000, 0));
    }

    @Test
    void spreadSplitConservesExactToTheCent() {
        for (double spread : new double[]{0, 0.01, 1.23, 50.00, 999.99}) {
            for (double pct : new double[]{0, 50, 100}) {
                MarketSimMath.SpreadSplit s = MarketSimMath.spreadSplit(spread, pct);
                assertEquals(spread, s.toReserve() + s.routed(), 0.005,
                        "reserve + routed == spread, nothing burned");
                assertTrue(s.toReserve() >= 0 && s.routed() >= 0);
            }
        }
        assertEquals(25.00, MarketSimMath.spreadSplit(50, 50).toReserve(), EPS);
        assertEquals(0, MarketSimMath.spreadSplit(50, 0).toReserve(), EPS);
    }

    // ---------- dividend withholding ----------

    @Test
    void dividendTaxConservesAtEveryClimateRate() {
        // fascist .10, most .05, oligarchy .01, anarchist/warband/wilderness 0
        for (double rate : new double[]{0.10, 0.05, 0.01, 0}) {
            for (double gross : new double[]{0.01, 3.33, 100.00, 1234.56}) {
                MarketSimMath.DividendTax t = MarketSimMath.dividendTax(gross, rate);
                assertEquals(gross, t.net() + t.withheld(), 0.005,
                        "net + withheld == gross at rate " + rate);
                assertTrue(t.withheld() >= 0 && t.net() > 0);
                assertTrue(t.withheld() <= gross * rate + EPS);
            }
        }
        assertEquals(10.00, MarketSimMath.dividendTax(100, 0.10).withheld(), EPS);
        assertEquals(90.00, MarketSimMath.dividendTax(100, 0.10).net(), EPS);
        assertEquals(0, MarketSimMath.dividendTax(100, 0).withheld(), EPS);
        assertEquals(100.00, MarketSimMath.dividendTax(100, 0).net(), EPS);
    }

    // ---------- lines ----------

    @Test
    void earningsAndMakerLinesNameTheFacts() {
        String line = MarketSimMath.earningsLine("Acme", 120.5, 7, 5000, 0.5, 2.35, 0.1,
                "Acme strikes ore");
        assertTrue(line.contains("Earnings report: Acme"));
        assertTrue(line.contains("avg daily earnings"));
        assertTrue(line.contains("7 close(s)"));
        assertTrue(line.contains("sentiment +10.0%"));
        assertTrue(line.contains("Acme strikes ore"));
        String maker = MarketSimMath.makerLine("Acme", 0, 0, 0, 0, 100);
        assertTrue(maker.contains("bid none"));
        assertTrue(maker.contains("ask none"));
        assertTrue(maker.contains("inventory 0/100"));
    }

    // ---------- listing codec ----------

    @Test
    void listingCodecRoundTripsSimFieldsAndDegradesMalformed() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setListed(true);
        l.setRevision(1);
        l.setWriter("vanilla");
        l.setMakerReserve(321.45);
        l.setMakerShares(17);
        l.setSentiment(-0.12);
        l.setSentimentHeadline("Bad harvest; prices \"up\"");
        l.setClosesSinceReport(3);
        Map<String, String> encoded = RecordCodec.encodeListing(l);
        MarketListing back = RecordCodec.decodeListing(encoded);
        assertEquals(321.45, back.makerReserve(), EPS);
        assertEquals(17, back.makerShares());
        assertEquals(-0.12, back.sentiment(), EPS);
        assertEquals("Bad harvest; prices \"up\"", back.sentimentHeadline());
        assertEquals(3, back.closesSinceReport());
        assertEquals(encoded, RecordCodec.encodeListing(back));

        // Pre-1.3.29 record: fields absent -> defaults, record still loads.
        Map<String, String> old = new java.util.TreeMap<>(encoded);
        old.keySet().removeAll(java.util.List.of("maker-reserve", "maker-shares",
                "sentiment", "sentiment-headline", "closes-since-report"));
        MarketListing legacy = RecordCodec.decodeListing(old);
        assertEquals(0, legacy.makerReserve(), EPS);
        assertEquals(0, legacy.makerShares());
        assertEquals("", legacy.sentimentHeadline());

        // Malformed sim fields degrade to defaults, never sink the record.
        Map<String, String> bad = new java.util.TreeMap<>(encoded);
        bad.put("maker-reserve", "not-a-number");
        bad.put("sentiment", "NaN-ish");
        bad.put("maker-shares", "x");
        bad.put("sentiment-headline", "!!!not-base64!!!");
        MarketListing degraded = RecordCodec.decodeListing(bad);
        assertEquals(0, degraded.makerReserve(), EPS);
        assertEquals(0, degraded.sentiment(), EPS);
        assertEquals(0, degraded.makerShares());
        assertEquals("", degraded.sentimentHeadline());
    }

    @Test
    void makerInventoryCountsInOutstandingButHoldsNoLedgerSeat() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        l.setAuthorized(1000);
        l.addShares("PLAYER:" + UUID.randomUUID(), 100);
        l.setMakerShares(25);
        assertEquals(125, l.outstanding());
        assertEquals(875, l.poolShares());
    }
}
