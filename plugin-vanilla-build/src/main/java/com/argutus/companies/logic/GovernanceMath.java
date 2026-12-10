package com.argutus.companies.logic;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Shareholder governance guards (SPEC section 23, Companies 1.3.21 —
 * NPCs institutions wave 3, design section 19). Pure math: the
 * Collective private-stake cap, the Fascist golden share, and the
 * poison-pill dilution split. The registry rules live in
 * MarketManager; vote arithmetic lives in ArgutusNPCs.
 */
public final class GovernanceMath {
    private GovernanceMath() {}

    private static String g(String gov) { return gov == null ? "" : gov.toLowerCase(); }

    /** Private holders are everyone except the state (FACTION) itself. */
    public static boolean isPrivateHolder(String holderKey) {
        return holderKey != null && !holderKey.startsWith("FACTION:");
    }

    /**
     * Collective private-stake cap: under a Collective home government
     * no private holder may cross capPercent of outstanding. Judged on
     * the stake AFTER the buy (the buy itself issues from the pool, so
     * outstanding grows by the shares bought). A holder already over
     * the cap (government changed under them) may not add.
     */
    public static boolean collectiveCapRefuses(String homeGov, String holderKey,
                                               int heldBefore, int buying, int outstandingBefore,
                                               double capPercent) {
        if (!g(homeGov).equals("collective") || !isPrivateHolder(holderKey)) return false;
        if (capPercent <= 0 || capPercent >= 100) return false;
        int outstandingAfter = Math.max(1, outstandingBefore + Math.max(0, buying));
        double stakeAfter = 100.0 * (Math.max(0, heldBefore) + Math.max(0, buying)) / outstandingAfter;
        return stakeAfter > capPercent + 1e-9;
    }

    /** Strategic industries carry the Fascist state's golden share. */
    public static boolean isStrategic(String industry, Set<String> strategicIndustries) {
        return industry != null && strategicIndustries != null
                && strategicIndustries.contains(industry.toLowerCase());
    }

    /**
     * Golden-share veto: a Fascist home government holding any FACTION
     * shares in a strategic firm may veto a control exercise / CEO
     * installation by a private holder. The state exercising its own
     * control, or a state-approved installation, is never vetoed.
     */
    public static boolean goldenShareVetoes(String homeGov, String industry,
                                            Set<String> strategicIndustries,
                                            int stateShares, String holderKey,
                                            boolean stateApproved) {
        if (stateApproved || !isPrivateHolder(holderKey)) return false;
        return g(homeGov).equals("fascist") && isStrategic(industry, strategicIndustries)
                && stateShares > 0;
    }

    /**
     * Poison-pill dilution: issue up to dilutionFraction of outstanding
     * new shares from the authorized pool, pro-rata to every holder
     * except the raider (and except the company's self-holding, which
     * votes for no one). Returns holder key -> shares issued; the
     * total never exceeds the pool or the dilution cap. Rounding
     * leftovers go to the largest eligible holder so the pill is whole.
     */
    public static Map<String, Integer> poisonPillSplit(Map<String, Integer> holdings,
                                                       String raiderKey, String selfKey,
                                                       int poolShares, double dilutionFraction,
                                                       double maxDilutionPercent) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (holdings == null || poolShares <= 0) return out;
        int outstanding = 0;
        int eligible = 0;
        for (var e : holdings.entrySet()) {
            int n = Math.max(0, e.getValue());
            outstanding += n;
            if (n > 0 && !e.getKey().equals(raiderKey) && !e.getKey().equals(selfKey)) eligible += n;
        }
        if (outstanding <= 0 || eligible <= 0) return out;
        double frac = Math.max(0, Math.min(dilutionFraction,
                Math.max(0, maxDilutionPercent) / 100.0));
        int issue = Math.min(poolShares, (int) Math.floor(outstanding * frac));
        if (issue <= 0) return out;
        int issued = 0;
        String largestKey = null;
        int largest = -1;
        for (var e : holdings.entrySet()) {
            int n = Math.max(0, e.getValue());
            if (n <= 0 || e.getKey().equals(raiderKey) || e.getKey().equals(selfKey)) continue;
            int share = (int) Math.floor((double) issue * n / eligible);
            if (share > 0) { out.put(e.getKey(), share); issued += share; }
            if (n > largest) { largest = n; largestKey = e.getKey(); }
        }
        if (issued < issue && largestKey != null)
            out.merge(largestKey, issue - issued, Integer::sum);
        return out;
    }
}
