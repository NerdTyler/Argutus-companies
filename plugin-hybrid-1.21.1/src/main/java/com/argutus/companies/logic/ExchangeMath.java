package com.argutus.companies.logic;

/**
 * Company-exchange payout arithmetic (SPEC section 12, audit A-1).
 * Pure.
 *
 * The exchange is a PRICE perk (+rate-percent over the base table),
 * not a second economy: every coin it pays is routed through
 * ArgutusCore's shared Jobs daily counter - the same per-player
 * counter, the same 1,000/day cap, with overflow flipping to banked
 * skill XP on Core's side exactly as Jobs earnings do. This class
 * only splits what the counter actually allowed into the seller's
 * net and the state tax slice: the tax is taken OUT OF the allowed
 * amount, so the tax slice is capped by the same counter instead of
 * being minted beside it. Total credited (net + tax) never exceeds
 * the counter's money, and never exceeds the sale's gross.
 */
public final class ExchangeMath {

    private ExchangeMath() {
    }

    /** What a capped exchange sale pays: seller net + state tax = total credited. */
    public record Split(double playerNet, double stateTax, double totalCredited) {
    }

    /**
     * Split a sale whose gross was routed through the shared counter.
     *
     * @param gross        the sale's full exchange value (base prices x rate)
     * @param taxRate      the tax rate of the government where the seller stands
     * @param counterMoney the money the shared Jobs counter allowed for
     *                     this sale (0..gross; the rest overflowed to
     *                     banked skill XP on Core's side)
     */
    public static Split splitCapped(double gross, double taxRate, double counterMoney) {
        double allowed = Math.max(0, Math.min(Math.max(0, gross), Math.max(0, counterMoney)));
        allowed = Math.round(allowed * 100.0) / 100.0;
        double tax = ContractMath.taxOn(allowed, taxRate);
        tax = Math.round(tax * 100.0) / 100.0;
        double net = Math.round((allowed - tax) * 100.0) / 100.0;
        return new Split(net, tax, Math.round((net + tax) * 100.0) / 100.0);
    }
}
