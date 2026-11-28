package com.argutus.companies.logic;

import java.util.List;

/**
 * Company-exchange payout arithmetic (SPEC section 12, audit A-1 as
 * REDIRECTED by Tyler's realism directive, 2026-11-27 23:37 EST:
 * "fix the bugs, keep it as realistic as possible"). Pure.
 *
 * The exchange is a real purchase: the COMPANY buys the seller's
 * industry goods with its OWN treasury money at the listed prices
 * (base table x rate, blessed premium included by the caller in the
 * unit prices). No money is created anywhere in the sale: the
 * seller's gain is the company's expense, and the state tax slice
 * is taken OUT OF the funded gross (seller gets gross - tax, the
 * faction treasury gets the tax) - transfers only, so the total
 * across seller + faction + company treasury is conserved to the
 * cent.
 *
 * When the treasury cannot cover the full sale the fill is
 * PARTIAL: only as many items (in inventory order) as the treasury
 * covers are bought. When the treasury covers nothing, nothing is
 * bought. The caller reports the fill explicitly - a partial fill
 * is never silent (house pattern).
 */
public final class ExchangeMath {

    private ExchangeMath() {
    }

    /**
     * A treasury-funded fill: how many items were bought, the gross
     * the treasury paid for them, and how that gross splits.
     * Invariant: playerNet + stateTax == treasurySpent == grossFunded.
     */
    public record FundedFill(int itemsFilled, double grossFunded, double playerNet,
                             double stateTax, double treasurySpent) {
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /**
     * Compute the treasury-funded fill for a sale. The funded gross
     * is min(the sale's gross, the treasury) - the treasury is
     * spent in full on a partial fill, so the payout total (seller
     * net + state tax) equals the treasury's spend exactly and the
     * treasury ends at zero. The items consumed are the whole items
     * that funded gross covers at list price, in order; the
     * sub-item remainder (always less than one item's price) settles
     * as lot rounding in the seller's favour - goods taken never
     * exceed the value paid. A treasury that cannot cover even one
     * item buys nothing at all.
     *
     * @param unitPrices per-item prices (base price x rate, in the
     *                   order the items will be consumed)
     * @param treasury   the buying company's treasury balance
     * @param taxRate    the tax rate of the government where the seller stands
     */
    public static FundedFill fundedFill(List<Double> unitPrices, double treasury, double taxRate) {
        double funds = Math.max(0, treasury);
        double totalGross = 0;
        int filled = 0;
        if (unitPrices != null) {
            double cumulative = 0;
            for (double unit : unitPrices) {
                totalGross += Math.max(0, unit);
                double next = cumulative + Math.max(0, unit);
                if (round2(next) <= funds + 1e-9) {
                    cumulative = next;
                    filled++;
                }
            }
        }
        if (filled <= 0) {
            return new FundedFill(0, 0, 0, 0, 0);
        }
        double gross = round2(Math.min(totalGross, funds));
        double tax = round2(ContractMath.taxOn(gross, taxRate));
        double net = round2(gross - tax);
        return new FundedFill(filled, gross, net, tax, gross);
    }
}
