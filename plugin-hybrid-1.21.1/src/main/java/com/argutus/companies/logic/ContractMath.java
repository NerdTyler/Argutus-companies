package com.argutus.companies.logic;

import com.argutus.companies.model.Contract;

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

    /**
     * The one contract-description limit (SPEC 6 parity): the GUI wizard
     * used to truncate at 48 chars while the text post took the whole
     * line. The limit now lives here and is enforced once, inside
     * CompanyManager.postContract, so every surface stores the same
     * description for the same input.
     */
    public static final int MAX_DESCRIPTION_LENGTH = 48;

    public static String normalizeDescription(String description) {
        if (description == null) {
            return "";
        }
        return description.length() > MAX_DESCRIPTION_LENGTH
                ? description.substring(0, MAX_DESCRIPTION_LENGTH) : description;
    }

    /**
     * The Mmo module's reserved quest prefix (Mmo SPEC section M6):
     * contracts the module posts carry it in the description. The
     * prefix survives the 48-char normalization because it leads.
     */
    public static final String MODULE_QUEST_PREFIX = "Quest: ";

    /**
     * M6 hardening: a SERVICE contract carrying the module's quest
     * prefix settles ONLY on the module's own verdict (the module
     * sets the state COMPLETED itself when its objective is met).
     * The poster's confirmation path must refuse such contracts
     * while they are merely ACCEPTED with completion requested -
     * otherwise a poster can push an unmet quest objective through
     * confirmation and pay the escrow out without the module ever
     * ruling. Ordinary player-posted SERVICE contracts (no prefix)
     * keep the poster-confirm path exactly as before.
     */
    public static boolean moduleVerdictRequired(Contract.Kind kind, String description) {
        return kind == Contract.Kind.SERVICE
                && description != null
                && description.startsWith(MODULE_QUEST_PREFIX);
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

    /**
     * The total a completion may actually PAY (audit A-2): exactly
     * what funds it. A premium-rate state contract pays its GROSS
     * (escrow R + the premium slice) ONLY when the premium slice was
     * really withdrawn from the poster treasury - the withdraw funds
     * the above-escrow part of the gross, it is not paid on top of
     * it. When the premium cannot be funded, the funded total is the
     * escrowed base reward R exactly ("base pay stands"). Discount
     * states are untouched: gross is the discounted payout and the
     * kept-back share refunds from the same escrow.
     */
    public static double fundedTotal(double reward, boolean stateContract, double contractRate,
                                     boolean premiumFunded) {
        double gross = grossPayout(reward, stateContract, contractRate);
        if (premiumOwed(reward, stateContract, contractRate) <= 0) {
            return gross;
        }
        return premiumFunded ? gross : Math.max(0, reward);
    }

    /** Escrow taken at post time (fee is kept by the house; default 0 per SPEC). */
    public static double escrowFee(double reward, double feePercent) {
        return reward * Math.max(0, feePercent) / 100.0;
    }
}
