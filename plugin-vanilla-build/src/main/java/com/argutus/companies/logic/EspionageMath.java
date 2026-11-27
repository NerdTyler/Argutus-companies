package com.argutus.companies.logic;

/**
 * Corporate espionage resolution (SPEC section 10), mirroring the
 * ArgutusFactions SpyMath approach: a base chance adjusted by the
 * governments involved, clamped so nothing is ever certain either way.
 * Government modifiers follow the Factions espionage table (Fascist
 * defence +25, Junta +15, Theocracy +10, Anarchist -25; Oligarchy
 * attackers hire better spies). Pure.
 */
public final class EspionageMath {

    private EspionageMath() {
    }

    public static int defenceOf(String governmentId) {
        if (governmentId == null) {
            return 0;
        }
        return switch (governmentId.toLowerCase()) {
            case "fascist" -> 25;
            case "junta" -> 15;
            case "theocracy" -> 10;
            case "anarchist" -> -25;
            default -> 0;
        };
    }

    public static int attackBonusOf(String governmentId) {
        if (governmentId == null) {
            return 0;
        }
        return "oligarchy".equalsIgnoreCase(governmentId) ? 10 : 0;
    }

    /**
     * Success chance in percent.
     *
     * @param baseChance   config base (espionage.base-chance)
     * @param attackerGov  government of the spying company's HQ territory
     * @param defenderGov  government of the target company's HQ territory
     * @param moleInPlace  an active mole inside the target improves the odds
     */
    public static int successChance(int baseChance, String attackerGov, String defenderGov, boolean moleInPlace) {
        int chance = baseChance + attackBonusOf(attackerGov) - defenceOf(defenderGov) + (moleInPlace ? 15 : 0);
        return Math.max(5, Math.min(95, chance));
    }

    /** Attribution risk: on a failed mission the attacker is exposed with this chance; a success can still leak. */
    public static int attributionChance(boolean success) {
        return success ? 20 : 60;
    }

    /** Amount a successful siphon takes from the target treasury. */
    public static double siphonAmount(double targetTreasury, double percent) {
        if (targetTreasury <= 0 || percent <= 0) {
            return 0;
        }
        return targetTreasury * Math.min(100, percent) / 100.0;
    }
}
