package com.argutus.companies.logic;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * SPEC 26 (route all sinks, Tyler 2026-12-11): pure allocation math so
 * every routed charge conserves exactly - payer debit == sum of
 * recipient credits, to the last fraction. No Bukkit types.
 */
public final class RouteAllSinksMath {

    private RouteAllSinksMath() {
    }

    /**
     * Split {@code total} across {@code owed} pro-rata by amount owed.
     * Deterministic (keys sorted); the last entry absorbs the rounding
     * remainder so the slices sum to {@code total} exactly. Entries
     * owed <= 0 are dropped; a non-positive total or empty ledger
     * allocates nothing.
     */
    public static Map<String, Double> allocateProRata(Map<String, Double> owed, double total) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (owed == null || total <= 0) {
            return out;
        }
        Map<String, Double> clean = new TreeMap<>();
        double sum = 0;
        for (Map.Entry<String, Double> e : owed.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                clean.put(e.getKey(), e.getValue());
                sum += e.getValue();
            }
        }
        if (clean.isEmpty() || sum <= 0) {
            return out;
        }
        double allocated = 0;
        int i = 0;
        for (Map.Entry<String, Double> e : clean.entrySet()) {
            i++;
            double slice = i == clean.size() ? total - allocated : total * e.getValue() / sum;
            allocated += slice;
            if (slice > 0) {
                out.put(e.getKey(), slice);
            }
        }
        return out;
    }

    /** Creditor key for a faction recipient (landlord / HQ jurisdiction). */
    public static String factionKey(java.util.UUID factionId) {
        return "faction:" + factionId;
    }

    /** Creditor key for the wilderness/endowment slice (no jurisdiction). */
    public static final String ENDOWMENT_KEY = "endowment";
}
