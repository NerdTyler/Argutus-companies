package com.argutus.companies.logic;

/**
 * Contract payout arithmetic (SPEC sections 6, 7). Pure.
 *
 * State contracts carry the poster government's contract-rate:
 * Fascist states pay cheaper (0.8x - the company makes it up in volume,
 * subsidy and safety), a Junta pays premium rates (1.25x, the extra
 * quarter funded from the faction treasury at completion). A state tax
 * is then taken by the government of the territory where the performing
 * company is HQ'd, and paid into that faction's treasury.
 */
public final class ContractMath {

    private ContractMath() {
    }

    /** Gross payout before tax: reward adjusted by the poster government's rate. */
    public static double grossPayout(double reward, boolean stateContract, double contractRate) {
        if (!stateContract) {
            return reward;
        }
        return reward * Math.max(0, contractRate);
    }

    /** The premium a Junta poster owes above the escrowed reward (funded from its treasury). */
    public static double premiumOwed(double reward, boolean stateContract, double contractRate) {
        if (!stateContract || contractRate <= 1.0) {
            return 0;
        }
        return reward * (contractRate - 1.0);
    }

    /** The discount a cheap-rate state keeps back from the escrow (refunded to the poster). */
    public static double discountKept(double reward, boolean stateContract, double contractRate) {
        if (!stateContract || contractRate >= 1.0) {
            return 0;
        }
        return reward * (1.0 - contractRate);
    }

    /** Tax taken from a payout by the performing company's HQ government. */
    public static double taxOn(double gross, double taxRate) {
        return gross * Math.max(0, Math.min(1, taxRate));
    }

    /** Escrow taken at post time (fee is kept by the house; default 0 per SPEC). */
    public static double escrowFee(double reward, double feePercent) {
        return reward * Math.max(0, feePercent) / 100.0;
    }
}
