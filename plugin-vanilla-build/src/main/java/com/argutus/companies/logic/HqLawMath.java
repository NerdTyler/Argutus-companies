package com.argutus.companies.logic;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Corporate HQ placement law (SPEC section 21): whether a company may
 * designate an HQ in a faction's territory, judged on the territory
 * government's row x the company's relation to that faction.
 *
 * The matrix is the placement layer ON TOP of section 3 tenancy (the
 * claim itself) and section 7's charter climates: a requirement here
 * names the instrument the HQ DESIGNATION needs from the territory
 * faction - NONE (free), TENANCY (its tenancy grant), or CHARTER (its
 * charter). The charter rows are exactly section 7's granted-status
 * rows (Fascist / Monarchy - required to HQ there); the relation axis
 * is section 21's addition: a STATE company (the faction's own) is
 * never asked for an instrument by its own state, a MEMBER company
 * (its CEO belongs to the faction) is domestic, and a FOREIGN company
 * is the outsider every permission regime exists for.
 *
 * Pure logic: government ids and relation names in, verdicts out.
 * The config-backed table lives in HqLawTable (the ClimateTable
 * pattern); this class holds the SPEC defaults and the verdict math.
 */
public final class HqLawMath {
    private HqLawMath() {}

    /** The company's relation to the faction owning the HQ's territory. */
    public enum Relation { STATE, MEMBER, FOREIGN }

    /** The instrument an HQ designation needs from the territory faction. */
    public enum Requirement { NONE, TENANCY, CHARTER }

    /** One judged designation: lawful as-is, or naming the missing instrument. */
    public record Verdict(Relation relation, Requirement requirement,
                          boolean hasCharter, boolean hasTenancy) {
        public boolean lawful() {
            return switch (requirement) {
                case NONE -> true;
                case TENANCY -> hasTenancy;
                case CHARTER -> hasCharter;
            };
        }

        /** "charter" / "tenancy" when unlawful, null when lawful. */
        public String missing() {
            if (lawful()) return null;
            return requirement == Requirement.CHARTER ? "charter" : "tenancy";
        }
    }

    /** The SPEC section 21 default matrix: government id -> relation -> requirement. */
    public static Map<String, Map<Relation, Requirement>> defaultMatrix() {
        Map<String, Map<Relation, Requirement>> m = new LinkedHashMap<>();
        // Control governments: the charter is the incorporation instrument,
        // for domestic and foreign companies alike (section 7 corporatism /
        // royal charter). The state's own company needs nothing.
        row(m, "fascist", Requirement.NONE, Requirement.CHARTER, Requirement.CHARTER);
        row(m, "monarchy", Requirement.NONE, Requirement.CHARTER, Requirement.CHARTER);
        // Licence-by-grant governments: no charter instrument exists; the
        // leadership's tenancy grant IS the licence (theocracy's clerical
        // licensing, feudal fealty, the junta's revocable favour).
        row(m, "theocracy", Requirement.NONE, Requirement.TENANCY, Requirement.TENANCY);
        row(m, "feudal", Requirement.NONE, Requirement.TENANCY, Requirement.TENANCY);
        row(m, "junta", Requirement.NONE, Requirement.TENANCY, Requirement.TENANCY);
        // Open governments: a member's company is domestic and free; the
        // foreigner still needs the section 3 grant to anchor an HQ.
        row(m, "technocracy", Requirement.NONE, Requirement.NONE, Requirement.TENANCY);
        row(m, "republic", Requirement.NONE, Requirement.NONE, Requirement.TENANCY);
        row(m, "collective", Requirement.NONE, Requirement.NONE, Requirement.TENANCY);
        row(m, "oligarchy", Requirement.NONE, Requirement.NONE, Requirement.TENANCY);
        row(m, "warband", Requirement.NONE, Requirement.NONE, Requirement.TENANCY);
        // No state, no permission regime (section 7): tenancy does not apply.
        row(m, "anarchist", Requirement.NONE, Requirement.NONE, Requirement.NONE);
        return m;
    }

    private static void row(Map<String, Map<Relation, Requirement>> m, String gov,
                            Requirement state, Requirement member, Requirement foreign) {
        Map<Relation, Requirement> r = new LinkedHashMap<>();
        r.put(Relation.STATE, state);
        r.put(Relation.MEMBER, member);
        r.put(Relation.FOREIGN, foreign);
        m.put(gov, r);
    }

    /** The requirement one matrix cell names; NONE for wilderness / unknown governments. */
    public static Requirement requirement(Map<String, Map<Relation, Requirement>> matrix,
                                          String governmentId, Relation relation) {
        if (matrix == null || governmentId == null || relation == null) return Requirement.NONE;
        Map<Relation, Requirement> r = matrix.get(governmentId.toLowerCase(Locale.ROOT));
        if (r == null) return Requirement.NONE;
        Requirement req = r.get(relation);
        return req == null ? Requirement.NONE : req;
    }

    /** Judge one designation against a matrix. */
    public static Verdict verdict(Map<String, Map<Relation, Requirement>> matrix,
                                  String governmentId, Relation relation,
                                  boolean hasCharter, boolean hasTenancy) {
        return new Verdict(relation, requirement(matrix, governmentId, relation), hasCharter, hasTenancy);
    }

    /** Parse a config cell ("NONE" / "TENANCY" / "CHARTER"); null when unreadable. */
    public static Requirement parse(String raw) {
        if (raw == null) return null;
        try {
            return Requirement.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
