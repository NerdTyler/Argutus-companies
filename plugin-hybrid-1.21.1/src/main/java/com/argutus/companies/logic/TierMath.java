package com.argutus.companies.logic;

/**
 * Company tiers (SPEC section 12): a progression ladder from claims and
 * treasury milestones. A tier unlocks at EITHER threshold. Pure.
 */
public final class TierMath {

    public record Thresholds(int tier2Claims, double tier2Treasury, int tier2CapBonus, int tier2BonusPoints,
                             int tier3Claims, double tier3Treasury, int tier3CapBonus, int tier3BonusPoints) {

        public static Thresholds defaults() {
            return new Thresholds(10, 5000, 10, 5, 25, 25000, 25, 10);
        }
    }

    private TierMath() {
    }

    public static int tierOf(int claims, double treasury, Thresholds t) {
        if (claims >= t.tier3Claims() || treasury >= t.tier3Treasury()) {
            return 3;
        }
        if (claims >= t.tier2Claims() || treasury >= t.tier2Treasury()) {
            return 2;
        }
        return 1;
    }

    public static int claimCap(int baseCap, int tier, Thresholds t) {
        return switch (tier) {
            case 3 -> baseCap + t.tier3CapBonus();
            case 2 -> baseCap + t.tier2CapBonus();
            default -> baseCap;
        };
    }

    /** Extra XP-bonus percentage points granted by the tier. */
    public static int bonusPoints(int tier, Thresholds t) {
        return switch (tier) {
            case 3 -> t.tier3BonusPoints();
            case 2 -> t.tier2BonusPoints();
            default -> 0;
        };
    }
}
