package com.argutus.companies.logic;

import com.argutus.companies.model.Contract;

/**
 * Contract payout arithmetic (SPEC sections 6, 7). Pure.
 *
 * State contracts carry the poster government's contract-rate:
 * Fascist states pay cheaper (0.8x - the company makes it up in volume,
 * subsidy and safety), a Junta pays premium rates (1.25x, the extra
 * quarter funded from the faction treasury at completion). Tax then
 * follows SPEC section 24: DELIVERY contracts are taxed by deposit
 * jurisdiction (DepositTaxMath), SERVICE contracts at one jurisdiction (company HQ / player poster, SPEC section 29).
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

    /** Tax on a payout at a flat rate (exchange shape; contracts use DepositTaxMath). */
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

    // ---------- cross-server board verdicts (section 22, 1.3.19) ----------

    /** A state the board still trades in: not yet settled. */
    public static boolean isLive(Contract.State state) {
        return state == Contract.State.OPEN || state == Contract.State.ACCEPTED;
    }

    /**
     * The single-winner claim gate (22.3): a transition to
     * {@code target} may be claimed on the shard only while the
     * FRESH record still stands in a state the transition starts
     * from. Two servers racing the same transition read the same
     * fresh state; the revision gate lets exactly one write land,
     * and the loser's gate fails on its retry read because the
     * record has already moved. Pure - the manager's claim path and
     * the store tests run the same verdict.
     */
    public static boolean transitionClaimable(Contract.State fresh, Contract.State target) {
        if (fresh == null || target == null) {
            return false;
        }
        return switch (target) {
            case ACCEPTED -> fresh == Contract.State.OPEN;
            case COMPLETED -> fresh == Contract.State.ACCEPTED;
            case CANCELLED, EXPIRED -> isLive(fresh);
            case OPEN -> false;
        };
    }

    /**
     * The publish gate for map-driven writes (22.5 - the NPCs/Director
     * rail mutates the in-memory record and calls save): the local
     * state may be written over the fresh shard only when it is the
     * same state (a field sync within a live state: delivered
     * counts, the completion flag, the delivery stamp) or a legal
     * claim transition from the fresh state. A terminal fresh record
     * never moves again - peer truth wins and the local copy is
     * refreshed, never the other way round.
     */
    public static boolean publishTransitionLegal(Contract.State fresh, Contract.State local) {
        if (fresh == null || local == null) {
            return false;
        }
        if (fresh == local) {
            return isLive(fresh);
        }
        return transitionClaimable(fresh, local);
    }

    /** Delivered-count merge under a race (22.3): fresh count plus this delivery, capped at the quota. */
    public static int mergedDelivered(int freshDelivered, int give, int amount) {
        return Math.min(amount, Math.max(0, freshDelivered) + Math.max(0, give));
    }
}
