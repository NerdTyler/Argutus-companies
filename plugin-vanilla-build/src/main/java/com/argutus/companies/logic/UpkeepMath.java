package com.argutus.companies.logic;

/**
 * Daily upkeep arithmetic (SPEC sections 2, 7, 8). Pure.
 *
 * A company's upkeep is per-chunk. Each claim sits either in the
 * wilderness or under a landlord government; the landlord's climate may
 * forgive a fraction (upkeep subsidy, e.g. Fascist 50%) and a Warband
 * landlord charges flat tribute per claim instead of relying on tax.
 */
public final class UpkeepMath {

    private UpkeepMath() {
    }

    /** Upkeep owed for one claim given its landlord's subsidy. */
    public static double claimUpkeep(double perChunk, double subsidy) {
        double s = Math.max(0, Math.min(1, subsidy));
        return perChunk * (1.0 - s);
    }

    /** Flat tribute owed for claims under a tribute-charging landlord. */
    public static double tribute(int claimsUnderLandlord, double tributePerClaim) {
        return Math.max(0, claimsUnderLandlord) * Math.max(0, tributePerClaim);
    }

    /** Total due: sum of per-claim upkeep (already subsidy-adjusted) + tribute. */
    public static double totalDue(double upkeepSum, double tributeSum) {
        return Math.max(0, upkeepSum) + Math.max(0, tributeSum);
    }
}
