package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 19: the price formula, the spread sink, and the three
 * attacks the section 19.11 brief names - wash trading between
 * cooperating accounts, related-party earnings pumping, and dividend
 * minting. The attacks are tested as simulations over the pure math,
 * the same ledger rules MarketManager applies.
 */
class MarketMathTest {

    private final MarketMath.Config cfg = MarketMath.Config.defaults();

    @Test
    void defaultsMatchSection1913() {
        assertEquals(10000, cfg.sharesAuthorized());
        assertEquals(1000, cfg.founderShares());
        assertEquals(5, cfg.spreadPercent());
        assertEquals(7, cfg.earningsWindowDays());
        assertEquals(30, cfg.earningsMultiple());
        assertEquals(0.01, cfg.minPrice());
        assertEquals(250, cfg.claimBookHq());
        assertEquals(100, cfg.claimBookOps());
        assertEquals(100, cfg.tierStandingPerTier());
        assertEquals(0.5, cfg.defaultPayoutRatio());
        assertEquals(1000, cfg.dividendReserve());
        assertEquals(500, cfg.redemptionFloor());
        assertEquals(10, cfg.maxTradePercentPerDay());
        assertEquals(20, cfg.boardSeatPercent());
        assertEquals(50, cfg.controlPercent());
        assertEquals(1, cfg.controlHoldingDays());
        assertEquals(5, cfg.npcCycleBudgetPercent());
        assertEquals(25, cfg.npcMaxStakePercent());
        assertEquals(2, cfg.directorCycleBudgetPercent());
        assertEquals(25, cfg.directorMaxStakePercent());
    }

    // ---------- the price (19.4) ----------

    @Test
    void priceIsCapOverOutstandingWithFloor() {
        double cap = MarketMath.marketCap(5000, true, 3, 2, 0, 0, cfg);
        // 5000 treasury + 250 HQ + 2 ops claims x 100 + tier 2 x 100 = 5650
        assertEquals(5650, cap, 0.001);
        assertEquals(5.65, MarketMath.price(cap, 1000, cfg), 0.001);
        assertEquals(cfg.minPrice(), MarketMath.price(0, 1000, cfg), 0.001);
        assertEquals(cfg.minPrice(), MarketMath.price(500, 0, cfg), 0.001);
    }

    @Test
    void earningsTermUsesOnlyPositiveAverageAndDebtSubtracts() {
        double withEarnings = MarketMath.marketCap(1000, false, 0, 0, 100, 0, cfg);
        assertEquals(1000 + 100 * 30, withEarnings, 0.001);
        double losses = MarketMath.marketCap(1000, false, 0, 0, -50, 0, cfg);
        assertEquals(1000, losses, 0.001); // losses never subtract through the earnings term
        double inDebt = MarketMath.marketCap(1000, false, 0, 0, 0, 400, cfg);
        assertEquals(600, inDebt, 0.001);
        double drowned = MarketMath.marketCap(100, false, 0, 0, 0, 5000, cfg);
        assertEquals(0, drowned, 0.001); // cap never goes negative
    }

    @Test
    void liveTreasurySpikeCannotMoveThePrice() {
        // The price reads window AVERAGES of closes, never the live balance:
        // a single day's close enters the 7-day mean at 1/7 weight.
        List<Double> closes = List.of(1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0);
        double calm = MarketMath.marketCap(MarketMath.average(closes), false, 0, 0, 0, 0, cfg);
        List<Double> spiked = List.of(1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 1000.0, 8000.0);
        double after = MarketMath.marketCap(MarketMath.average(spiked), false, 0, 0, 0, 0, cfg);
        assertEquals(1000, calm, 0.001);
        assertEquals(2000, after, 0.001); // +7000 for one day = +1000 of cap, not +7000
    }

    @Test
    void settledAverageIgnoresTheLatestDay() {
        assertEquals(0, MarketMath.settledAverage(List.of(500.0)), 0.001);
        assertEquals(100, MarketMath.settledAverage(List.of(100.0, 900.0)), 0.001);
        assertEquals(200, MarketMath.settledAverage(List.of(100.0, 300.0, 9999.0)), 0.001);
        // Machines refuse listings with no settled history at all.
        assertEquals(0, MarketMath.settledPrice(List.of(1000.0), List.of(50.0),
                false, 0, 0, 0, 1000, cfg), 0.001);
    }

    // ---------- ATTACK 1: wash trading (19.11) ----------

    /**
     * Two cooperating accounts pass shares back and forth through the
     * pool at the (fixed, intraday) close price. Every leg pays the
     * spread to nobody. The pair's combined wealth - cash plus shares
     * marked at the same price - must strictly fall, every round trip,
     * by exactly two spreads. There is no price both can trade at
     * intraday that changes this: the price only moves at the close,
     * from fundamentals neither leg touches (issuance and redemption
     * are capital flows, excluded from earnings by 19.5).
     */
    @Test
    void washTradingBetweenCooperatingAccountsAlwaysLoses() {
        double price = 10.0;
        int shares = 100;
        double cashA = 100_000, cashB = 100_000;
        int heldA = 0, heldB = shares;
        double treasury = 50_000;
        double startWealth = cashA + cashB + heldB * price;

        for (int trip = 0; trip < 5; trip++) {
            // B sells to the pool, A buys from the pool (the only "wash" the pool model allows).
            MarketMath.SellQuote sell = MarketMath.sellQuote(price, shares, cfg);
            treasury -= sell.value();
            cashB += sell.sellerReceives();
            heldB -= shares;
            MarketMath.BuyQuote buy = MarketMath.buyQuote(price, shares, cfg);
            cashA -= buy.totalCost();
            treasury += buy.value();
            heldA += shares;
            // And straight back again.
            MarketMath.SellQuote sell2 = MarketMath.sellQuote(price, shares, cfg);
            treasury -= sell2.value();
            cashA += sell2.sellerReceives();
            heldA -= shares;
            MarketMath.BuyQuote buy2 = MarketMath.buyQuote(price, shares, cfg);
            cashB -= buy2.totalCost();
            treasury += buy2.value();
            heldB += shares;

            double wealth = cashA + cashB + heldB * price;
            double burned = startWealth - wealth;
            assertEquals(4 * price * shares * cfg.spreadPercent() / 100.0 * (trip + 1), burned, 0.011,
                    "round trip " + trip + " must burn exactly four spreads (two round trips of two legs)");
            assertTrue(wealth < startWealth, "wash trading can never net positive");
            assertEquals(50_000, treasury, 0.011, "the pool round trip returns the treasury whole");
        }
    }

    @Test
    void aSingleRoundTripLosesTheSpreadTwice() {
        MarketMath.BuyQuote buy = MarketMath.buyQuote(4.0, 250, cfg);
        MarketMath.SellQuote sell = MarketMath.sellQuote(4.0, 250, cfg);
        assertEquals(1000, buy.value(), 0.001);
        assertEquals(50, buy.spreadBurned(), 0.001);
        assertEquals(1050, buy.totalCost(), 0.001);
        assertEquals(950, sell.sellerReceives(), 0.001);
        assertEquals(100, buy.totalCost() - sell.sellerReceives(), 0.001); // in at 1050, out at 950
    }

    // ---------- ATTACK 2: related-party earnings pumping (19.11) ----------

    @Test
    void relatedPartyInflowNeverCountsAsEarnings() {
        // A commonly-controlled poster pays the company 900 through a contract.
        // The treasury really rose 900 - and the measured operating result is 0,
        // because related-party inflow is subtracted whole (19.5).
        double result = MarketMath.operatingResult(1900, 1000, 0, 900);
        assertEquals(0, result, 0.001);
        // The same inflow from an UNRELATED poster is genuine earnings.
        assertEquals(900, MarketMath.operatingResult(1900, 1000, 0, 0), 0.001);
    }

    @Test
    void capitalRoundTripsNeverCountAsEarnings() {
        // Owner deposits 5000 (capital in), withdraws it tomorrow (capital out):
        // neither day shows earnings, so neither day can lift the price or a dividend.
        assertEquals(0, MarketMath.operatingResult(6000, 1000, 5000, 0), 0.001);
        assertEquals(0, MarketMath.operatingResult(1000, 6000, -5000, 0), 0.001);
        // Loan principal in is capital too; interest paid out is a real cost.
        assertEquals(0, MarketMath.operatingResult(3000, 1000, 2000, 0), 0.001);
        assertEquals(-120, MarketMath.operatingResult(880, 1000, 0, 0), 0.001);
    }

    @Test
    void evenAGenuineOneDaySpikeBarelyMovesThePriceAndDecays() {
        // Worst honest case: a REAL 7000 profit lands in one day. It enters the
        // earnings average at 1/7 weight, so the cap term moves 7000/7*30 = 30000
        // for exactly one window pass, then rolls off. A pumper must re-earn it
        // daily to hold the price - at which point it is not a pump, it is profit.
        List<Double> earnings = List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 7000.0);
        double avg = MarketMath.average(earnings);
        assertEquals(1000, avg, 0.001);
        double cap = MarketMath.marketCap(0, false, 0, 0, avg, 0, cfg);
        assertEquals(30_000, cap, 0.001);
        List<Double> rolledOff = List.of(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
        assertEquals(0, MarketMath.average(rolledOff), 0.001);
    }

    // ---------- ATTACK 3: dividend minting (19.7) ----------

    @Test
    void dividendPoolComesOnlyFromMeasuredProfitAndKeepsTheReserve() {
        // No profit, no pool - dividends are never minted.
        assertEquals(0, MarketMath.dividendPool(0.5, 0, 100_000, cfg), 0.001);
        assertEquals(0, MarketMath.dividendPool(0.5, -200, 100_000, cfg), 0.001);
        // Ratio of average daily profit.
        assertEquals(100, MarketMath.dividendPool(0.5, 200, 100_000, cfg), 0.001);
        // Reserve clamp: treasury 1050 with a 1000 reserve pays at most 50.
        assertEquals(50, MarketMath.dividendPool(0.5, 200, 1050, cfg), 0.001);
        assertEquals(0, MarketMath.dividendPool(0.5, 200, 900, cfg), 0.001);
        // Ratio is clamped to [0,1] whatever a config or CEO prompt says.
        assertEquals(200, MarketMath.dividendPool(7.5, 200, 100_000, cfg), 0.001);
    }

    @Test
    void dividendSplitConservesThePoolToTheCent() {
        Map<String, Integer> holdings = new LinkedHashMap<>();
        holdings.put(new MarketMath.Holder(MarketMath.HolderType.PLAYER, UUID.randomUUID()).key(), 333);
        holdings.put(new MarketMath.Holder(MarketMath.HolderType.COMPANY, UUID.randomUUID()).key(), 333);
        holdings.put(new MarketMath.Holder(MarketMath.HolderType.FACTION, UUID.randomUUID()).key(), 334);
        double pool = 100.0;
        Map<String, Double> split = MarketMath.dividendSplit(pool, holdings, 1000);
        double paid = split.values().stream().mapToDouble(Double::doubleValue).sum();
        assertTrue(paid <= pool, "the split can never pay out more than the pool");
        assertTrue(paid > pool - 0.03, "only cent-rounding dust stays behind");
        // Pro-rata within a cent.
        for (Map.Entry<String, Integer> e : holdings.entrySet()) {
            double expect = pool * e.getValue() / 1000.0;
            assertEquals(expect, split.getOrDefault(e.getKey(), 0.0), 0.011);
        }
        // The company's own self-holding is a holder like any other in the split;
        // the manager excludes it before calling (its share would pay itself).
        assertTrue(MarketMath.dividendSplit(0, holdings, 1000).isEmpty());
        assertTrue(MarketMath.dividendSplit(100, holdings, 0).isEmpty());
    }

    // ---------- redemption, caps, control (19.6, 19.8, 19.9) ----------

    @Test
    void redemptionNeverBreachesTheFloor() {
        assertEquals(10, MarketMath.redemptionFill(10, 100, 600, cfg)); // 100 spendable over the 500 floor
        assertEquals(0, MarketMath.redemptionFill(10, 100, 500, cfg));
        assertEquals(3, MarketMath.redemptionFill(10, 3, 100_000, cfg));
        assertEquals(0, MarketMath.redemptionFill(0, 3, 100_000, cfg));
    }

    @Test
    void dailyCapAndStakeRoomBoundEveryTrader() {
        assertEquals(100, MarketMath.dailyTradeCapShares(1000, cfg)); // 10% of outstanding
        assertEquals(1, MarketMath.dailyTradeCapShares(5, cfg));      // never zero while shares exist
        assertEquals(0, MarketMath.dailyTradeCapShares(0, cfg));
        assertEquals(250, MarketMath.stakeRoom(1000, 0, 25));
        assertEquals(50, MarketMath.stakeRoom(1000, 200, 25));
        assertEquals(0, MarketMath.stakeRoom(1000, 300, 25));
    }

    @Test
    void controlIsStrictlyAboveHalfAndSeatIsAtTheLine() {
        assertFalse(MarketMath.isControl(500, 1000, cfg));  // exactly 50% is NOT control
        assertTrue(MarketMath.isControl(501, 1000, cfg));
        assertTrue(MarketMath.isBoardSeat(200, 1000, cfg)); // exactly 20% IS a seat
        assertFalse(MarketMath.isBoardSeat(199, 1000, cfg));
        assertFalse(MarketMath.isControl(0, 0, cfg));
    }

    @Test
    void majorityHolderNeedsAStrictMajorityOfFreeShares() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        String ka = new MarketMath.Holder(MarketMath.HolderType.PLAYER, a).key();
        String kb = new MarketMath.Holder(MarketMath.HolderType.PLAYER, b).key();
        assertEquals(ka, MarketMath.majorityHolder(Map.of(ka, 600, kb, 400)));
        assertNull(MarketMath.majorityHolder(Map.of(ka, 500, kb, 500)));
        assertNull(MarketMath.majorityHolder(Map.of()));
        // Holder keys round-trip (the registry's persistence format).
        MarketMath.Holder parsed = MarketMath.Holder.parse(ka);
        assertEquals(MarketMath.HolderType.PLAYER, parsed.type());
        assertEquals(a, parsed.id());
        assertNull(MarketMath.Holder.parse("not-a-key"));
    }
}
