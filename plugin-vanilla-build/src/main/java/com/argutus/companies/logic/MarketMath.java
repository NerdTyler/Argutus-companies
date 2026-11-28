package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Stock market arithmetic (SPEC section 19). Pure - no Bukkit, no
 * Vault. Every number comes from config via {@link Config}; the
 * defaults here are the section 19.13 DESIGN DEFAULTS verbatim.
 *
 * Invariants (section 19.1/19.6): the market creates nothing. Buys
 * issue shares against cash that enters the treasury; sells redeem
 * against cash that leaves it; the spread is DESTROYED on both
 * sides. The price is a formula over measured fundamentals,
 * recomputed only at the daily close - no function here can move
 * a price intraday, which is what makes wash trading a guaranteed
 * loss (section 19.11) rather than a strategy.
 */
public final class MarketMath {

    /** All section 19.13 tuning values. */
    public record Config(int sharesAuthorized, int founderShares, double spreadPercent,
                         int earningsWindowDays, double earningsMultiple, double minPrice,
                         double claimBookHq, double claimBookOps, double tierStandingPerTier,
                         double defaultPayoutRatio, double dividendReserve, double redemptionFloor,
                         double maxTradePercentPerDay, double boardSeatPercent, double controlPercent,
                         int controlHoldingDays, boolean npcEnabled, double npcCycleBudgetPercent,
                         double npcMaxStakePercent, double directorCycleBudgetPercent,
                         double directorMaxStakePercent) {

        public static Config defaults() {
            return new Config(10000, 1000, 5, 7, 30, 0.01, 250, 100, 100,
                    0.5, 1000, 500, 10, 20, 50, 1, true, 5, 25, 2, 25);
        }
    }

    /** Who can hold shares (section 19.2). Escrow is NOT a holder type:
     *  pledged shares leave the holder ledger entirely (19.8). CITIZEN
     *  keys an ArgutusNPCs citizen by record id (19.15, Rulings Pass 2). */
    public enum HolderType { PLAYER, COMPANY, FACTION, CITIZEN }

    /** A registry holder: a money-rail identity in this plugin. */
    public record Holder(HolderType type, UUID id) {
        public String key() {
            return type.name() + ":" + id;
        }

        public static Holder parse(String key) {
            int cut = key == null ? -1 : key.indexOf(':');
            if (cut < 0) {
                return null;
            }
            try {
                return new Holder(HolderType.valueOf(key.substring(0, cut)),
                        UUID.fromString(key.substring(cut + 1)));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private MarketMath() {
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double floor2(double v) {
        return Math.floor(v * 100.0) / 100.0;
    }

    // ---------- averages over the earnings window (19.4, 19.5) ----------

    /** Mean of a window (oldest to newest). Empty window = 0. */
    public static double average(List<Double> window) {
        if (window == null || window.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (double v : window) {
            sum += v;
        }
        return sum / window.size();
    }

    /**
     * Settled average (19.9): the window EXCLUDING the most recent
     * day. Machines price on this, so a pump that has not survived
     * a full close in the average is invisible to machine buyers.
     * Fewer than two samples settle to 0 (no history, no machine trade).
     */
    public static double settledAverage(List<Double> window) {
        if (window == null || window.size() < 2) {
            return 0;
        }
        return average(window.subList(0, window.size() - 1));
    }

    // ---------- the price (19.4) ----------

    /**
     * Market capitalisation: section 17.4's book lines (treasury at
     * window-averaged closes, claims, tier standing) plus the
     * capitalised earnings term, minus face-value debt (18.14 read).
     */
    public static double marketCap(double avgTreasury, boolean hasHq, int totalClaims, int tier,
                                   double avgDailyEarnings, double outstandingDebt, Config cfg) {
        int opsClaims = Math.max(0, totalClaims - (hasHq ? 1 : 0));
        double book = avgTreasury
                + (hasHq ? cfg.claimBookHq() : 0)
                + opsClaims * cfg.claimBookOps()
                + Math.max(0, tier) * cfg.tierStandingPerTier();
        double earningsValue = Math.max(0, avgDailyEarnings) * cfg.earningsMultiple();
        return round2(Math.max(0, book + earningsValue - Math.max(0, outstandingDebt)));
    }

    /** Published price per share, floored at the config minimum. */
    public static double price(double marketCap, int sharesOutstanding, Config cfg) {
        if (sharesOutstanding <= 0) {
            return cfg.minPrice();
        }
        return Math.max(cfg.minPrice(), round2(marketCap / sharesOutstanding));
    }

    /** The machine-step valuation (19.9): same formula, settled inputs only. */
    public static double settledPrice(List<Double> treasuryCloses, List<Double> earnings,
                                      boolean hasHq, int totalClaims, int tier,
                                      double outstandingDebt, int sharesOutstanding, Config cfg) {
        if (treasuryCloses == null || treasuryCloses.size() < 2) {
            return 0; // no settled history: machines do not trade this listing
        }
        double cap = marketCap(settledAverage(treasuryCloses), hasHq, totalClaims, tier,
                settledAverage(earnings), outstandingDebt, cfg);
        return price(cap, sharesOutstanding, cfg);
    }

    // ---------- earnings (19.5) ----------

    /**
     * One day's operating result: the treasury's movement, minus the
     * capital flows that are not earnings (member deposits and
     * withdrawals, loan principal in/out, issuance/redemption/
     * dividend flows), minus related-party inflows (a commonly-
     * controlled poster's contract money never counts as earnings).
     */
    public static double operatingResult(double treasuryClose, double treasuryAtLastClose,
                                         double netCapitalIn, double relatedPartyIn) {
        return round2((treasuryClose - treasuryAtLastClose) - netCapitalIn - Math.max(0, relatedPartyIn));
    }

    // ---------- trades (19.6) ----------

    /** Buy quote: buyer pays value + spread; value enters the treasury, spread is destroyed. */
    public record BuyQuote(int shares, double value, double spreadBurned, double totalCost) {
    }

    public static BuyQuote buyQuote(double price, int shares, Config cfg) {
        int n = Math.max(0, shares);
        double value = round2(price * n);
        double burn = round2(value * Math.max(0, cfg.spreadPercent()) / 100.0);
        return new BuyQuote(n, value, burn, round2(value + burn));
    }

    /** Sell quote: treasury pays out the full value; seller receives value - spread, spread destroyed. */
    public record SellQuote(int shares, double value, double spreadBurned, double sellerReceives) {
    }

    public static SellQuote sellQuote(double price, int shares, Config cfg) {
        int n = Math.max(0, shares);
        double value = round2(price * n);
        double burn = round2(value * Math.max(0, cfg.spreadPercent()) / 100.0);
        return new SellQuote(n, value, burn, round2(value - burn));
    }

    /**
     * Redemption liquidity (19.6): whole shares the treasury can pay
     * for while keeping the redemption floor. The sell side of the
     * pool is backed by real cash or it does not happen.
     */
    public static int redemptionFill(double price, int requested, double treasury, Config cfg) {
        if (requested <= 0 || price <= 0) {
            return 0;
        }
        double spendable = Math.max(0, treasury - cfg.redemptionFloor());
        int affordable = (int) Math.floor(spendable / price + 1e-9);
        return Math.min(requested, Math.max(0, affordable));
    }

    /** Shares a machine buyer may add without crossing its stake cap (19.9). */
    public static int stakeRoom(int outstanding, int held, double maxStakePercent) {
        if (outstanding <= 0) {
            return 0;
        }
        int capShares = (int) Math.floor(outstanding * Math.max(0, maxStakePercent) / 100.0);
        return Math.max(0, capShares - Math.max(0, held));
    }

    /** Circuit breaker (19.6): per holder per company per day, buys + sells together. */
    public static int dailyTradeCapShares(int outstanding, Config cfg) {
        if (outstanding <= 0) {
            return 0;
        }
        return Math.max(1, (int) Math.floor(outstanding * Math.max(0, cfg.maxTradePercentPerDay()) / 100.0));
    }

    // ---------- dividends (19.7) ----------

    /**
     * The dividend pool: the payout ratio of measured average daily
     * profit, clamped so the treasury keeps the dividend reserve.
     * A day of losses never makes a negative pool (no clawbacks).
     */
    public static double dividendPool(double payoutRatio, double avgDailyEarnings,
                                      double treasury, Config cfg) {
        double wanted = Math.max(0, Math.min(1, payoutRatio)) * Math.max(0, avgDailyEarnings);
        double spendable = Math.max(0, treasury - cfg.dividendReserve());
        return floor2(Math.min(wanted, spendable));
    }

    /**
     * Pro-rata split of the pool over free holdings. Each holder is
     * floored to the cent, so the sum paid NEVER exceeds the pool -
     * the rounding dust stays in the treasury (19.7 conservation).
     * Escrowed shares are not in the holdings map; the manager
     * routes their share to the pledgor separately.
     */
    public static Map<String, Double> dividendSplit(double pool, Map<String, Integer> holdings,
                                                    int sharesOutstanding) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (pool <= 0 || sharesOutstanding <= 0 || holdings == null) {
            return out;
        }
        for (Map.Entry<String, Integer> e : holdings.entrySet()) {
            int shares = Math.max(0, e.getValue());
            if (shares == 0) {
                continue;
            }
            double amt = floor2(pool * shares / sharesOutstanding);
            if (amt > 0) {
                out.put(e.getKey(), amt);
            }
        }
        return out;
    }

    // ---------- control (19.8) ----------

    /** Board-seat threshold: AT the percent (default 20). */
    public static boolean isBoardSeat(int shares, int outstanding, Config cfg) {
        return outstanding > 0 && shares > 0
                && shares * 100.0 >= cfg.boardSeatPercent() * outstanding - 1e-9;
    }

    /** Control threshold: STRICTLY ABOVE the percent (default 50). Counted on free holdings only. */
    public static boolean isControl(int shares, int outstanding, Config cfg) {
        return outstanding > 0 && shares > 0
                && shares * 100.0 > cfg.controlPercent() * outstanding + 1e-9;
    }

    // ---------- pledge escrow draw (19.8, F2: pro-rata across ALL holders) ----------

    /**
     * The pro-rata escrow draw: {@code wanted} shares taken from the
     * free holdings in exact proportion to what each holder holds.
     * Exact integer arithmetic - every holder contributes
     * floor(take x held / total), the leftover units go one each to
     * the largest remainders (ties: larger holding, then key, so the
     * draw is deterministic). Guarantees: the draw sums to exactly
     * min(wanted, total free), no holder is drawn past their balance,
     * and a pledge larger than the float takes the whole float
     * proportionally (the section 18 percent record backstops the
     * shortfall). Holders with zero free shares contribute nothing.
     */
    public static Map<String, Integer> proRataDraw(Map<String, Integer> holdings, int wanted) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (holdings == null || wanted <= 0) {
            return out;
        }
        long total = 0;
        for (int v : holdings.values()) {
            total += Math.max(0, v);
        }
        if (total <= 0) {
            return out;
        }
        long take = Math.min((long) wanted, total);
        record Part(String key, int held, long rem) {
        }
        List<Part> parts = new ArrayList<>();
        Map<String, Long> draw = new LinkedHashMap<>();
        long floored = 0;
        for (Map.Entry<String, Integer> e : holdings.entrySet()) {
            int held = Math.max(0, e.getValue());
            if (held == 0) {
                continue;
            }
            long num = take * held;
            draw.put(e.getKey(), num / total);
            floored += num / total;
            parts.add(new Part(e.getKey(), held, num % total));
        }
        long leftover = take - floored;
        parts.sort(Comparator.comparingLong(Part::rem).reversed()
                .thenComparing(Comparator.comparingInt(Part::held).reversed())
                .thenComparing(Part::key));
        for (Part p : parts) {
            if (leftover <= 0) {
                break;
            }
            if (draw.get(p.key()) < p.held()) {
                draw.merge(p.key(), 1L, Long::sum);
                leftover--;
            }
        }
        for (Map.Entry<String, Long> e : draw.entrySet()) {
            if (e.getValue() > 0) {
                out.put(e.getKey(), e.getValue().intValue());
            }
        }
        return out;
    }

    // ---------- squeeze-out delisting (19.3, F1) ----------

    /**
     * A squeeze-out quote: every free share NOT held by the CEO is
     * force-bought at the close price, in full - no spread, because
     * a squeezed holder did not choose to trade. Escrowed shares are
     * not in the holdings map and are never quoted. The total cost
     * is the exact sum of the per-holder payouts (each rounded to
     * the cent), so the CEO's funding check and the payouts can
     * never disagree by rounding.
     */
    public record SqueezeQuote(double price, int minorityShares, int holderCount,
                               Map<String, Double> payouts, double totalCost) {
    }

    public static SqueezeQuote squeezeQuote(Map<String, Integer> holdings, String ceoKey, double price) {
        Map<String, Double> payouts = new LinkedHashMap<>();
        int shares = 0;
        double total = 0;
        if (holdings != null) {
            for (Map.Entry<String, Integer> e : holdings.entrySet()) {
                int n = Math.max(0, e.getValue());
                if (n == 0 || e.getKey().equals(ceoKey)) {
                    continue;
                }
                double pay = round2(Math.max(0, price) * n);
                payouts.put(e.getKey(), pay);
                shares += n;
                total += pay;
            }
        }
        return new SqueezeQuote(price, shares, payouts.size(), payouts, round2(total));
    }

    /** Largest free holder's key, or null when the registry is empty. */
    public static String majorityHolder(Map<String, Integer> holdings) {
        String best = null;
        int bestShares = 0;
        int total = 0;
        for (Map.Entry<String, Integer> e : holdings.entrySet()) {
            total += Math.max(0, e.getValue());
            if (e.getValue() > bestShares) {
                bestShares = e.getValue();
                best = e.getKey();
            }
        }
        if (best == null || total <= 0 || bestShares * 2 <= total) {
            return null; // no strict majority
        }
        return best;
    }
}
