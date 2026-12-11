package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SPEC 32 (1.3.30) market-sim wave B - pure math: short selling +
 * margin, the bond market, and the realm index fund. Tyler's order
 * 2026-12-11 "add it" (wave B of the market-simulation list; wave A
 * was SPEC 31, wave C - options, futures, proxy fights, panics - is
 * NOT built here).
 *
 * Money discipline (SPEC 26, no burned money, no mint, no leverage
 * creation): a short is collateralised cash in an escrow ledger -
 * sale proceeds the treasury really paid out on redemption plus
 * margin the holder really drew - and every fee, tax and P&amp;L leg
 * below splits that escrow exact to the cent. Losses are capped at
 * the escrow: a forced cover never pays the treasury more than the
 * escrow holds and never invents the difference. Bonds are claims
 * on a real issuer treasury; a default sweep distributes only what
 * the sweep actually took, pro-rata exact to the cent. The index
 * fund's unit price is its net asset value over units outstanding -
 * cash reserve plus actual shares bought through the core trade
 * path - never a synthetic number.
 */
public final class MarketWaveBMath {

    private MarketWaveBMath() {
    }

    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    public static double floor2(double v) {
        return Math.floor(v * 100.0) / 100.0;
    }

    private static double clean(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? 0 : v;
    }

    // ---------- short selling + margin ----------

    /** Initial margin the holder must post, as cash, on a short of this value. */
    public static double initialMargin(double positionValue, double initialMarginPercent) {
        return round2(Math.max(0, clean(positionValue))
                * Math.max(0, clean(initialMarginPercent)) / 100.0);
    }

    /** Maintenance requirement: equity must stay at or above this. */
    public static double maintenanceRequirement(double positionValue, double maintenancePercent) {
        return round2(Math.max(0, clean(positionValue))
                * Math.max(0, clean(maintenancePercent)) / 100.0);
    }

    /** Position equity: escrow (proceeds + collateral) minus the cost to cover at price. */
    public static double shortEquity(double escrow, int shares, double price) {
        return round2(clean(escrow) - Math.max(0, shares) * Math.max(0, clean(price)));
    }

    /** True when equity has fallen below maintenance: forced liquidation at the close. */
    public static boolean belowMaintenance(double escrow, int shares, double price,
                                           double maintenancePercent) {
        if (shares <= 0) {
            return false;
        }
        return shortEquity(escrow, shares, price)
                < maintenanceRequirement(shares * Math.max(0, clean(price)), maintenancePercent) - 1e-9;
    }

    /** True when equity is under the initial requirement but above maintenance: margin call. */
    public static boolean marginCall(double escrow, int shares, double price,
                                     double initialMarginPercent, double maintenancePercent) {
        if (shares <= 0 || belowMaintenance(escrow, shares, price, maintenancePercent)) {
            return false;
        }
        double value = shares * Math.max(0, clean(price));
        return shortEquity(escrow, shares, price)
                < maintenanceRequirement(value, initialMarginPercent) - 1e-9;
    }

    /** One close of borrow fee on the position's current value, floored to the cent. */
    public static double borrowFee(int shares, double price, double feePercentPerDay) {
        return floor2(Math.max(0, shares) * Math.max(0, clean(price))
                * Math.max(0, clean(feePercentPerDay)) / 100.0);
    }

    /**
     * Short-interest cap in shares: a percent of outstanding. The
     * total lent across all holders may not cross it, and one
     * holder's own short may not cross the per-holder percent.
     */
    public static int shortCapShares(int outstanding, double capPercent) {
        if (outstanding <= 0) {
            return 0;
        }
        return Math.max(0, (int) Math.floor(outstanding * Math.max(0, clean(capPercent)) / 100.0));
    }

    /**
     * One cover settlement exact to the cent. The escrow released
     * for the covered shares (proceeds + collateral, pro-rata) pays
     * the cover cost (value + spread); the realised gain - released
     * proceeds minus cover value minus pro-rata borrow fees already
     * paid - is withheld at the uniform HQ climate rate when
     * positive; the rest lands on the holder.
     * payout + coverCost + tax == releasedEscrow, always. When the
     * escrow cannot fund the cover (forced liquidation underwater)
     * the payout and tax are 0 and the cover cost is capped at the
     * escrow - the loss stops at the collateral, nothing is minted
     * to make the treasury whole.
     */
    public record CoverSettlement(double releasedProceeds, double releasedCollateral,
                                  double coverValue, double coverSpread, double coverCost,
                                  double realisedGain, double tax, double payout,
                                  boolean cappedAtEscrow) {
    }

    public static CoverSettlement coverSettlement(double proceeds, double collateral,
                                                  double feesPaid, int positionShares,
                                                  int coverShares, double price,
                                                  double spreadPercent, double taxRate) {
        int pos = Math.max(0, positionShares);
        int cover = Math.max(0, Math.min(coverShares, pos));
        double frac = pos == 0 ? 0 : (double) cover / pos;
        boolean whole = cover == pos && pos > 0;
        double relProceeds = whole ? round2(clean(proceeds)) : round2(clean(proceeds) * frac);
        double relCollateral = whole ? round2(clean(collateral)) : round2(clean(collateral) * frac);
        double released = round2(relProceeds + relCollateral);
        double value = round2(cover * Math.max(0, clean(price)));
        double spread = round2(value * Math.max(0, clean(spreadPercent)) / 100.0);
        double cost = round2(value + spread);
        double gain = round2(relProceeds - value - round2(clean(feesPaid) * frac));
        if (cost > released + 1e-9) {
            // Underwater forced cover: the escrow is the whole loss.
            // Spread is taken first (it routes like every spread),
            // the remainder is the treasury's cover value.
            double cappedSpread = Math.min(spread, released);
            return new CoverSettlement(relProceeds, relCollateral,
                    round2(released - cappedSpread), round2(cappedSpread), released,
                    gain, 0, 0, true);
        }
        double rate = Math.max(0, Math.min(1, clean(taxRate)));
        double tax = gain > 0 ? floor2(gain * rate) : 0;
        double payout = round2(released - cost - tax);
        return new CoverSettlement(relProceeds, relCollateral, value, spread, cost,
                gain, tax, Math.max(0, payout), false);
    }

    // ---------- bonds ----------

    /** Issuance cap: total committed face may not cross this percent of issuer net worth. */
    public static double bondCapFace(double netWorth, double capPercentOfNetWorth) {
        return floor2(Math.max(0, clean(netWorth))
                * Math.max(0, clean(capPercentOfNetWorth)) / 100.0);
    }

    /**
     * The coupon an auto-issued bond carries: the base coupon plus a
     * credit spread that widens with leverage (committed face over
     * net worth), clamped to the configured band. Weaker credit
     * pays more - that is the whole pricing signal NPC policy reads.
     */
    public static double autoCouponPercent(double basePercent, double committedFace,
                                           double netWorth, double spreadFactorPercent,
                                           double minPercent, double maxPercent) {
        double leverage = netWorth > 0 ? Math.max(0, clean(committedFace)) / netWorth : 1;
        double coupon = clean(basePercent) + leverage * Math.max(0, clean(spreadFactorPercent));
        double lo = Math.max(0, clean(minPercent));
        double hi = Math.max(lo, clean(maxPercent));
        return round2(Math.max(lo, Math.min(hi, coupon)));
    }

    /**
     * Price per unit of face: par adjusted by the coupon's edge over
     * the base coupon across the periods remaining, less a missed-
     * coupon penalty; defaulted/redeemed paper prices at 0 (no one
     * buys a corpse). Bounded so a quote is always sane.
     */
    public static double bondPricePerFace(double couponPercent, double baseCouponPercent,
                                          int periodsRemaining, boolean missed,
                                          boolean defaultedOrRedeemed) {
        if (defaultedOrRedeemed) {
            return 0;
        }
        double edge = (clean(couponPercent) - clean(baseCouponPercent)) / 100.0
                * Math.max(0, periodsRemaining);
        double price = 1.0 + edge - (missed ? 0.25 : 0);
        return round2(Math.max(0.10, Math.min(1.50, price)));
    }

    /** Coupon due on a face amount for one coupon period, floored to the cent. */
    public static double couponDue(double face, double couponPercentPerPeriod) {
        return floor2(Math.max(0, clean(face)) * Math.max(0, clean(couponPercentPerPeriod)) / 100.0);
    }

    /**
     * Split a real sum pro-rata by claim, exact to the cent
     * (largest-remainder): the parts sum to {@code total} exactly -
     * a default sweep distributes what it took, no more, no less.
     */
    public static Map<String, Double> proRataExact(double total, Map<String, Double> claims) {
        Map<String, Double> out = new LinkedHashMap<>();
        double sum = 0;
        for (double v : claims.values()) {
            sum += Math.max(0, clean(v));
        }
        double t = round2(Math.max(0, clean(total)));
        if (t <= 0 || sum <= 0) {
            for (String k : claims.keySet()) {
                out.put(k, 0.0);
            }
            return out;
        }
        List<Map.Entry<String, Double>> rows = new ArrayList<>();
        double allocated = 0;
        for (Map.Entry<String, Double> e : claims.entrySet()) {
            double exact = t * Math.max(0, clean(e.getValue())) / sum;
            double floored = floor2(exact);
            rows.add(Map.entry(e.getKey(), exact - floored));
            out.put(e.getKey(), floored);
            allocated += floored;
        }
        long centsLeft = Math.round((t - allocated) * 100.0);
        rows.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        for (int i = 0; i < rows.size() && centsLeft > 0; i++, centsLeft--) {
            out.merge(rows.get(i).getKey(), 0.01, (a, b) -> round2(a + b));
        }
        return out;
    }

    // ---------- index fund ----------

    /**
     * Cap weights over constituents: reference value times shares
     * outstanding (the settled-book capitalisation), normalised to
     * sum to 1. A constituent with no reference value weighs 0.
     */
    public static Map<java.util.UUID, Double> indexWeights(Map<java.util.UUID, Double> capByCompany) {
        Map<java.util.UUID, Double> out = new LinkedHashMap<>();
        double sum = 0;
        for (double v : capByCompany.values()) {
            sum += Math.max(0, clean(v));
        }
        for (Map.Entry<java.util.UUID, Double> e : capByCompany.entrySet()) {
            out.put(e.getKey(), sum <= 0 ? 0 : Math.max(0, clean(e.getValue())) / sum);
        }
        return out;
    }

    /** Unit price = NAV / units; an empty fund quotes its initial unit price. */
    public static double unitPrice(double nav, double unitsOutstanding, double initialUnitPrice) {
        if (unitsOutstanding <= 0) {
            return Math.max(0.01, clean(initialUnitPrice));
        }
        return Math.max(0.01, round2(Math.max(0, clean(nav)) / unitsOutstanding));
    }

    /** Management fee on a buy/redeem amount, floored to the cent. */
    public static double managementFee(double amount, double feePercent) {
        return floor2(Math.max(0, clean(amount)) * Math.max(0, clean(feePercent)) / 100.0);
    }

    // ---------- readout lines ----------

    public static String waveBLine(double indexUnitPrice, int constituents, int totalShortShares,
                                   double bondsOutstandingFace, int bondsDefaulted) {
        return "Market wave B: index unit " + money(indexUnitPrice) + " over " + constituents
                + " listed compan" + (constituents == 1 ? "y" : "ies")
                + ", short interest " + totalShortShares + " shares, bonds outstanding "
                + money(bondsOutstandingFace) + " face (" + bondsDefaulted + " defaulted).";
    }

    public static String bondLine(String issuer, double faceOutstanding, double couponPercent,
                                  int daysToMaturity, double pricePerFace, String status) {
        return "Bond: " + issuer + " - " + money(faceOutstanding) + " face outstanding, coupon "
                + String.format(Locale.ROOT, "%.2f%%", couponPercent) + " per period, matures in "
                + Math.max(0, daysToMaturity) + " close(s), price "
                + String.format(Locale.ROOT, "%.2f", pricePerFace) + " per face, " + status + ".";
    }

    public static String money(double v) {
        return String.format(Locale.ROOT, "$%,.2f", v);
    }
}
