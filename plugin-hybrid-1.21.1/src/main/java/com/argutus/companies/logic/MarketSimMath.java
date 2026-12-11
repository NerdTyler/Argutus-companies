package com.argutus.companies.logic;

import java.util.Locale;

/**
 * SPEC 31 (1.3.29) market-simulation wave A - pure math: the
 * reserve-backed market maker, bounded news sentiment, dividend
 * withholding and the earnings-report line. Tyler's orders
 * 2026-12-11: NPCs participate in the stock market; market makers /
 * liquidity, earnings reports and news/sentiment now (waves B/C -
 * shorts, bonds, options, futures, panics - are NOT built here).
 *
 * Money discipline (SPEC 26, no burned money, no mint): the maker
 * reserve is seeded ONLY from a routed share of the trade spread;
 * a maker fill pays out of that reserve and never below zero, and
 * the bid margin stays in the reserve as the maker's profit.
 * Sentiment moves no money at all - it nudges the published price
 * inside a hard cap while fundamentals (and the machines' settled
 * book value, 19.9/19.11) still anchor every real decision.
 */
public final class MarketSimMath {

    private MarketSimMath() {
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static double floor2(double v) {
        return Math.floor(v * 100.0) / 100.0;
    }

    // ---------- sentiment (bounded, decaying, headline-carrying) ----------

    /** Hard clamp: sentiment never leaves [-cap, +cap]; NaN reads as 0. */
    public static double clampSentiment(double v, double cap) {
        double c = Math.max(0, Math.min(1, cap));
        if (Double.isNaN(v) || Double.isInfinite(v)) {
            return 0;
        }
        return Math.max(-c, Math.min(c, v));
    }

    /** Apply a news delta to current sentiment, clamped to the cap. */
    public static double applySentiment(double current, double delta, double cap) {
        double d = Double.isNaN(delta) || Double.isInfinite(delta) ? 0 : delta;
        return clampSentiment(clampSentiment(current, cap) + d, cap);
    }

    /** One close of decay: sentiment shrinks toward 0 by decayPercent. */
    public static double decaySentiment(double current, double decayPercent, double cap) {
        double keep = 1.0 - Math.max(0, Math.min(100, decayPercent)) / 100.0;
        return clampSentiment(current * keep, cap);
    }

    /**
     * The sentiment-nudged price: formula price scaled by
     * (1 + sentiment), sentiment hard-capped. The caller still runs
     * the result through the redemption sanity cap (audit C-7), so
     * sentiment can never lift a price past that bound either.
     */
    public static double sentimentPrice(double formulaPrice, double sentiment, double cap) {
        if (formulaPrice <= 0) {
            return Math.max(0, formulaPrice);
        }
        return round2(formulaPrice * (1.0 + clampSentiment(sentiment, cap)));
    }

    // ---------- market maker quotes (reserve-backed, honest refusal) ----------

    /**
     * Reserve coverage in [0,1]: how much of a full inventory cap
     * the reserve could buy at the close price. An empty reserve
     * covers nothing; a reserve that could fill the whole cap is 1.
     */
    public static double reserveCoverage(double reserve, double price, int inventoryCapShares) {
        if (reserve <= 0 || price <= 0 || inventoryCapShares <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(1, reserve / (price * inventoryCapShares)));
    }

    /**
     * Effective half-spread fraction: the base half-spread when the
     * reserve is full, widening toward double as the reserve thins.
     * Quotes widen honestly instead of promising liquidity the
     * reserve cannot fund.
     */
    public static double makerHalfSpread(double baseHalfSpreadPercent, double coverage) {
        double base = Math.max(0, baseHalfSpreadPercent) / 100.0;
        double cov = Math.max(0, Math.min(1, coverage));
        return Math.min(0.95, base * (2.0 - cov));
    }

    /**
     * Maker bid per share, or 0 when the maker cannot honestly bid:
     * no price, empty reserve, or inventory already at its cap.
     */
    public static double makerBid(double price, double baseHalfSpreadPercent, double reserve,
                                  int inventory, int inventoryCapShares) {
        if (price <= 0 || reserve <= 0 || inventoryCapShares <= 0
                || inventory >= inventoryCapShares) {
            return 0;
        }
        double half = makerHalfSpread(baseHalfSpreadPercent,
                reserveCoverage(reserve, price, inventoryCapShares));
        return floor2(price * (1.0 - half));
    }

    /**
     * Maker ask per share, or 0 when the maker holds no inventory
     * to sell (buys then issue from the pool as always).
     */
    public static double makerAsk(double price, double baseHalfSpreadPercent, double reserve,
                                  int inventory, int inventoryCapShares) {
        if (price <= 0 || inventory <= 0) {
            return 0;
        }
        double half = makerHalfSpread(baseHalfSpreadPercent,
                reserveCoverage(reserve, price, inventoryCapShares));
        return round2(price * (1.0 + half));
    }

    /** Inventory cap in shares: a percent of outstanding, at least 0. */
    public static int inventoryCapShares(int outstanding, double capPercent) {
        if (outstanding <= 0) {
            return 0;
        }
        return Math.max(0, (int) Math.floor(outstanding * Math.max(0, capPercent) / 100.0));
    }

    /**
     * Whole shares the maker can buy in a sell backstop: bounded by
     * the request, the inventory room under the cap, and what the
     * reserve can pay at the bid. Never negative, never unfunded.
     */
    public static int makerSellFill(int requested, int inventory, int inventoryCapShares,
                                    double reserve, double bid) {
        if (requested <= 0 || bid <= 0 || reserve <= 0) {
            return 0;
        }
        int room = Math.max(0, inventoryCapShares - Math.max(0, inventory));
        int affordable = (int) Math.floor(reserve / bid + 1e-9);
        return Math.min(requested, Math.min(room, Math.max(0, affordable)));
    }

    /**
     * Split a trade spread exact to the cent: the maker's reserve
     * share (floored) and the remainder routed to the HQ
     * jurisdiction / endowment exactly as SPEC 26 always routed it.
     * reserveShare + routed == spread, always.
     */
    public record SpreadSplit(double toReserve, double routed) {
    }

    public static SpreadSplit spreadSplit(double spread, double reserveSharePercent) {
        double s = Math.max(0, spread);
        double pct = Math.max(0, Math.min(100, reserveSharePercent));
        double toReserve = floor2(s * pct / 100.0);
        return new SpreadSplit(toReserve, round2(s - toReserve));
    }

    // ---------- dividend withholding (uniform climate rate) ----------

    /**
     * One holder's dividend split exact to the cent: withholding at
     * the uniform rate (floored), the net to the holder.
     * net + withheld == gross, always - nothing is created or lost
     * in the split; the withheld leg routes to the HQ treasury /
     * endowment, the net leg lands (and is garnished, 18.6, after
     * withholding - the court's share reads what actually landed).
     */
    public record DividendTax(double gross, double withheld, double net) {
    }

    public static DividendTax dividendTax(double gross, double taxRate) {
        double g = Math.max(0, gross);
        double rate = Math.max(0, Math.min(1, taxRate));
        double withheld = floor2(g * rate);
        return new DividendTax(g, withheld, round2(g - withheld));
    }

    // ---------- earnings report line ----------

    /**
     * The one-line earnings report (SPEC 31): revenue proxy (avg
     * daily operating result over the ring), treasury, dividend
     * policy, price and sentiment with its headline. Pure
     * formatting - the manager supplies measured values only.
     */
    public static String earningsLine(String company, double avgDailyEarnings, int closes,
                                      double treasury, double payoutRatio, double price,
                                      double sentiment, String headline) {
        StringBuilder sb = new StringBuilder("Earnings report: ").append(company)
                .append(" - avg daily earnings ").append(money(avgDailyEarnings))
                .append(" over ").append(closes).append(" close(s), treasury ")
                .append(money(treasury)).append(", dividend payout ratio ")
                .append(String.format(Locale.ROOT, "%.2f", payoutRatio))
                .append(", price ").append(money(price)).append("/share, sentiment ")
                .append(String.format(Locale.ROOT, "%+.1f%%", sentiment * 100.0));
        if (headline != null && !headline.isBlank()) {
            sb.append(" (\"").append(headline.trim()).append("\")");
        }
        return sb.append(".").toString();
    }

    /** The one-line market-maker readout; quotes read 0 = no honest quote. */
    public static String makerLine(String company, double bid, double ask, double reserve,
                                   int inventory, int inventoryCapShares) {
        return "Market maker (" + company + "): bid "
                + (bid > 0 ? money(bid) : "none (reserve/inventory cannot fund one)")
                + " / ask " + (ask > 0 ? money(ask) : "none (no inventory)")
                + ", reserve " + money(reserve) + ", inventory " + inventory
                + "/" + inventoryCapShares + " shares.";
    }

    private static String money(double v) {
        return String.format(Locale.ROOT, "$%,.2f", v);
    }
}
