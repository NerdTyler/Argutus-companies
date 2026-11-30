package com.argutus.companies.logic;

/**
 * Pure rules for the §71 company-donations seams Companies owns
 * (design brief: argutus-npcs/COMPANY-DONATIONS-DESIGN.md §71.6).
 * NPCs owns the donation policy table, the assessment math and the
 * donor ledger; this class pins ONLY the Companies-side gates:
 * what a write-off is worth, when a contract gift-flag may be
 * declared, and which governments the state-levy seam will honour.
 * No Bukkit, no state — every rule is unit-pinned.
 */
public final class DonationMath {

    /** Marker printed for a gift-declared contract on BOTH legs (§71.6 note item 2). */
    public static final String GIFT_DECLARED_MARKER = "GIFT-DECLARED";

    /** Gift form strings booked through the NPCs record seam. */
    public static final String FORM_WRITE_OFF = "WRITE_OFF";
    public static final String FORM_WAIVER = "WAIVER";
    public static final String FORM_COIN = "COIN";

    private DonationMath() {
    }

    /**
     * §71.2 form 2: a loan write-off's gift value is the outstanding
     * balance at the moment of forgiveness, read off the loan record
     * to the cent — totalOwedLocked − paidTotal, never negative.
     */
    public static double writeOffValue(double totalOwedLocked, double paidTotal) {
        return Math.max(0, totalOwedLocked - paidTotal);
    }

    /**
     * The loan-detail surface's render gate for the Forgive action,
     * mirroring the manager's own refusal set: the loan must still
     * be open, the borrower a FACTION and the creditor a COMPANY.
     */
    public static boolean writeOffSurface(String borrowerType, String creditorType, boolean open) {
        return open && "FACTION".equals(borrowerType) && "COMPANY".equals(creditorType);
    }

    /**
     * §71.2 form 3: a contract-payout waiver may be declared ONLY at
     * acceptance, ONLY on a faction-posted contract, ONLY by the
     * performing company's CEO (a board accept is an ordinary
     * accept; an individual has no company treasury to give from).
     */
    public static boolean giftDeclarationAllowed(String posterType, boolean companyAcceptor, boolean actorIsCeo) {
        return "FACTION".equals(posterType) && companyAcceptor && actorIsCeo;
    }

    /**
     * §71.6 state-levy gate: the seam honours ONLY the two §71 rows
     * where the state moves money itself — the Collective surplus
     * sweep and the Technocracy auto-debit assessment. Fascist and
     * Junta assessments are ISSUED by NPCs, never taken; every
     * other government id (and null) is refused, so the seam can
     * never become a general debit-anyone backdoor. Companies does
     * not decide governments: NPCs passes the policy row as the
     * warrant, this gate only checks the row is a §71 levy row.
     */
    public static boolean levyGovernmentAllowed(String governmentId) {
        return "collective".equalsIgnoreCase(governmentId)
                || "technocracy".equalsIgnoreCase(governmentId);
    }

    /**
     * Audit-fix SMALL-3 (1.3.14): the generic delivery tail line
     * "Delivery complete - contract paid out." is true only when a
     * payout actually happened. A gift-declared completion pays
     * nothing (the waiver announce from the completion path is the
     * whole story), so the paid-out line is suppressed for it.
     */
    public static boolean deliveryPaidOutApplies(boolean giftDeclared) {
        return !giftDeclared;
    }

    /** A levy moves real money only: positive, and no more than the treasury holds. */
    public static boolean levyAllowed(String governmentId, double treasury, double amount) {
        return levyGovernmentAllowed(governmentId) && amount > 0 && amount <= treasury;
    }
}
