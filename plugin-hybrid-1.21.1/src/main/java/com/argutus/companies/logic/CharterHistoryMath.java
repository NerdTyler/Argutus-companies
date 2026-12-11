package com.argutus.companies.logic;

import com.argutus.companies.model.CharterTerms;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SPEC 30 (1.3.28) charter history - pure math. Tyler's order
 * 2026-12-11: charter renewal negotiation and tax farming are
 * things, rent is FOR SURE (mandatory, periodic, to the sovereign
 * faction treasury), and the symbolic token form of rent is an
 * optional config thing, default off.
 *
 * Every number here is a DESIGN DEFAULT, config-overridable under
 * charter-history.* in config.yml; none is Tyler-locked.
 */
public final class CharterHistoryMath {

    private CharterHistoryMath() {
    }

    public static final long DAY_MS = 86_400_000L;
    /** DESIGN DEFAULT rent period: 30 days (charter-history.rent-period-days). */
    public static final int DEFAULT_RENT_PERIOD_DAYS = 30;
    /** DESIGN DEFAULT renewal period: 90 days (charter-history.renewal-period-days). */
    public static final int DEFAULT_RENEWAL_PERIOD_DAYS = 90;
    /** DESIGN DEFAULT tax-farm share: 20% (charter-history.farm.default-share-percent). */
    public static final double DEFAULT_FARM_SHARE_PERCENT = 20.0;
    public static final double FARM_SHARE_MIN_PERCENT = 5.0;
    public static final double FARM_SHARE_MAX_PERCENT = 40.0;

    /**
     * DESIGN DEFAULT periodic charter rent by government
     * (charter-history.rent.&lt;gov&gt; overrides). Warband rent is
     * tribute by another name. Oligarchy carries a rent only for
     * LEGACY charters migrated from before SPEC 30 - no new
     * oligarchy (or anarchist) charter is granted, and neither
     * negotiates a renewal. Anarchist is 0: no state, no charter.
     */
    private static final Map<String, Double> DEFAULT_RENT = Map.ofEntries(
            Map.entry("fascist", 1000.0),
            Map.entry("monarchy", 750.0),
            Map.entry("junta", 500.0),
            Map.entry("theocracy", 500.0),
            Map.entry("feudal", 500.0),
            Map.entry("technocracy", 500.0),
            Map.entry("collective", 500.0),
            Map.entry("republic", 400.0),
            Map.entry("warband", 250.0),
            Map.entry("oligarchy", 100.0),
            Map.entry("anarchist", 0.0));

    public static double defaultRent(String governmentId) {
        if (governmentId == null) {
            return 0;
        }
        return DEFAULT_RENT.getOrDefault(governmentId.toLowerCase(), 0.0);
    }

    public static Map<String, Double> defaultRents() {
        return DEFAULT_RENT;
    }

    /** Governments that grant no (new) charter at all: oligarchy, anarchist. */
    public static boolean charterless(String governmentId) {
        return governmentId != null && (governmentId.equalsIgnoreCase("oligarchy")
                || governmentId.equalsIgnoreCase("anarchist"));
    }

    /**
     * Governments whose renewal is rent-only, with no concession
     * extortion: republic (irrevocable charter), oligarchy and
     * anarchist (no charter to negotiate over).
     */
    public static boolean rentOnlyRenewal(String governmentId) {
        return governmentId != null && (governmentId.equalsIgnoreCase("republic")
                || charterless(governmentId));
    }

    /** A republic charter is irrevocable by the sovereign. */
    public static boolean irrevocable(String governmentId) {
        return governmentId != null && governmentId.equalsIgnoreCase("republic");
    }

    public static double roundCents(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    // ---------- renewal demand ----------

    /** One sovereign renewal demand: new-rent multiplier, one-off fee,
     *  monopoly-scope condition, and the conditions label. */
    public record Demand(double rentMultiplier, double fee, boolean monopolyScope,
                         String conditions) {
    }

    private record DemandRow(double multiplier, double feeFactor, boolean monopoly,
                             String conditions) {
    }

    private static final Map<String, DemandRow> DEMANDS = Map.ofEntries(
            Map.entry("fascist", new DemandRow(1.25, 0.50, true,
                    "state direction: exclusive monopoly scope and loyalty review")),
            Map.entry("monarchy", new DemandRow(1.15, 0.40, true,
                    "royal favour: exclusive monopoly scope under the crown")),
            Map.entry("junta", new DemandRow(1.20, 0.40, false,
                    "the arsenal clause: priority state contracts")),
            Map.entry("theocracy", new DemandRow(1.10, 0.30, false,
                    "the tithe clause: the industry stays blessed and lawful")),
            Map.entry("feudal", new DemandRow(1.10, 0.30, false,
                    "the oath clause: vassal service to the lord")),
            Map.entry("technocracy", new DemandRow(1.05, 0.20, false,
                    "the certification clause: audits stay current")),
            Map.entry("collective", new DemandRow(1.10, 0.30, false,
                    "the commons clause: worker voice in the charter")),
            Map.entry("warband", new DemandRow(1.20, 0.30, false,
                    "the tribute clause: the warband is paid first")),
            Map.entry("republic", new DemandRow(1.00, 0.0, false,
                    "irrevocable charter: rent only, no concessions")),
            Map.entry("oligarchy", new DemandRow(1.00, 0.0, false,
                    "no charter negotiation under an oligarchy")),
            Map.entry("anarchist", new DemandRow(1.00, 0.0, false,
                    "no state, no charter, no renewal")));

    /** Deterministic bounded demand for a government at a current rent. */
    public static Demand demand(String governmentId, double currentRent) {
        DemandRow row = governmentId == null ? null
                : DEMANDS.get(governmentId.toLowerCase());
        if (row == null) {
            row = new DemandRow(1.10, 0.30, false, "standard renewal conditions");
        }
        double multiplier = Math.max(1.0, Math.min(1.5, row.multiplier()));
        double fee = roundCents(Math.max(0, currentRent) * row.feeFactor());
        return new Demand(multiplier, fee, row.monopoly(), row.conditions());
    }

    /** Rent after accepting a demand multiplier, exact to the cent. */
    public static double renewedRent(double currentRent, double multiplier) {
        return roundCents(Math.max(0, currentRent) * Math.max(1.0, multiplier));
    }

    /** A successful counter halves the concession: multiplier toward 1, fee halved, monopoly dropped. */
    public static Demand countered(Demand d) {
        return new Demand(roundCents(1.0 + (d.rentMultiplier() - 1.0) / 2.0),
                roundCents(d.fee() / 2.0), false,
                d.conditions() + " (countered: concessions halved)");
    }

    /** Small fee for tabling a counter, paid whether it lands or not. */
    public static double counterFee(double currentRent) {
        return roundCents(Math.max(10.0, Math.max(0, currentRent) * 0.05));
    }

    /**
     * Company standing 0..100 for negotiation: treasury depth against
     * the rent, crew size, minus violation history. Pure and bounded.
     */
    public static int standing(double treasury, double rent, int members, int violations) {
        double depth = rent <= 0 ? 40 : Math.min(40, Math.max(0, treasury) / rent * 10);
        double crew = Math.min(30, Math.max(0, members) * 3);
        double clean = Math.max(0, 30 - Math.max(0, violations) * 10);
        return (int) Math.round(Math.max(0, Math.min(100, depth + crew + clean)));
    }

    private static final Map<String, Integer> COUNTER_BASE = Map.ofEntries(
            Map.entry("technocracy", 60),
            Map.entry("collective", 50),
            Map.entry("feudal", 45),
            Map.entry("theocracy", 45),
            Map.entry("monarchy", 35),
            Map.entry("junta", 30),
            Map.entry("warband", 25),
            Map.entry("fascist", 20));

    /**
     * Counter success chance in percent, bounded 10..75. Republic /
     * oligarchy / anarchist never reach here (rent-only renewal).
     */
    public static int counterChancePercent(String governmentId, int standing, int violations) {
        int base = governmentId == null ? 40
                : COUNTER_BASE.getOrDefault(governmentId.toLowerCase(), 40);
        int chance = base + Math.max(0, Math.min(100, standing)) / 5
                - Math.max(0, violations) * 5;
        return Math.max(10, Math.min(75, chance));
    }

    /** Deterministic verdict for a 0..99 roll against a chance percent. */
    public static boolean counterSucceeds(int roll0to99, int chancePercent) {
        return roll0to99 >= 0 && roll0to99 < Math.max(0, Math.min(100, chancePercent));
    }

    // ---------- tax farming ----------

    /** Clamp a farm share into the contracted bounds (5..40%). */
    public static double clampFarmShare(double percent) {
        if (Double.isNaN(percent)) {
            return DEFAULT_FARM_SHARE_PERCENT;
        }
        return Math.max(FARM_SHARE_MIN_PERCENT,
                Math.min(FARM_SHARE_MAX_PERCENT, percent));
    }

    public static boolean farmShareInBounds(double percent) {
        return percent >= FARM_SHARE_MIN_PERCENT && percent <= FARM_SHARE_MAX_PERCENT;
    }

    /** One tax split: the farmer's kept share and the sovereign's remit. */
    public record FarmSplit(double kept, double remit) {
    }

    /**
     * Split a collected tax exact to the cent: kept is rounded, remit
     * is the remainder, so kept + remit == amount always. A share
     * above the contracted percent is impossible by construction -
     * the split reads the contracted share and nothing else.
     */
    public static FarmSplit farmSplit(double amount, double sharePercent) {
        double total = roundCents(Math.max(0, amount));
        double kept = roundCents(total * clampFarmShare(sharePercent) / 100.0);
        if (kept > total) {
            kept = total;
        }
        return new FarmSplit(kept, roundCents(total - kept));
    }

    // ---------- symbolic token rent (optional, default OFF) ----------

    /** One token-rent flavour: item material name + count per period. */
    public record Token(String material, int count) {
    }

    private static final Map<String, Token> DEFAULT_TOKENS = Map.ofEntries(
            Map.entry("fascist", new Token("IRON_INGOT", 4)),
            Map.entry("monarchy", new Token("GOLD_INGOT", 2)),
            Map.entry("junta", new Token("IRON_INGOT", 2)),
            Map.entry("theocracy", new Token("WHEAT", 16)),
            Map.entry("feudal", new Token("LEATHER", 2)),
            Map.entry("technocracy", new Token("REDSTONE", 8)),
            Map.entry("collective", new Token("BREAD", 8)),
            Map.entry("republic", new Token("PAPER", 4)),
            Map.entry("warband", new Token("LEATHER", 4)),
            Map.entry("oligarchy", new Token("GOLD_NUGGET", 4)),
            Map.entry("anarchist", new Token("LEATHER", 2)));

    /** DESIGN DEFAULT token flavour by government (elk-skin tribute: LEATHER). */
    public static Token defaultToken(String governmentId) {
        if (governmentId == null) {
            return new Token("LEATHER", 2);
        }
        return DEFAULT_TOKENS.getOrDefault(governmentId.toLowerCase(),
                new Token("LEATHER", 2));
    }

    // ---------- due-date helpers ----------

    public static boolean rentDue(CharterTerms t, long now) {
        return t != null && t.rentAmount() > 0 && t.rentDueAt() > 0 && t.rentDueAt() <= now;
    }

    public static boolean renewalDue(CharterTerms t, long now) {
        return t != null && t.renewalDueAt() > 0 && t.renewalDueAt() <= now;
    }

    /** State after arrears/queue clear: DUE while a demand is open, else ACTIVE. */
    public static CharterTerms.State curedState(CharterTerms t) {
        return t.demandOpen() ? CharterTerms.State.DUE : CharterTerms.State.ACTIVE;
    }

    // ---------- flat persistence (codec + local YAML share one shape) ----------

    private static String enc(String s) {
        return s == null ? "" : Base64.getUrlEncoder().withoutPadding()
                .encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        try {
            return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Encode every charter's terms as one flat string: entries joined
     * by ';', fields by '|'. Labels are Base64url so faction names can
     * never break the shape. Absent/empty on old records = no terms
     * yet (the manager migrates charters one period out).
     */
    public static String encodeTerms(Iterable<CharterTerms> terms) {
        List<CharterTerms> sorted = new ArrayList<>();
        terms.forEach(sorted::add);
        sorted.sort((a, b) -> a.factionId().toString().compareTo(b.factionId().toString()));
        List<String> out = new ArrayList<>();
        for (CharterTerms t : sorted) {
            out.add(String.join("|",
                    t.factionId().toString(),
                    enc(t.governmentId()),
                    Double.toString(t.rentAmount()),
                    Long.toString(t.grantedAt()),
                    Long.toString(t.rentDueAt()),
                    Long.toString(t.renewalDueAt()),
                    t.state().name(),
                    Boolean.toString(t.monopolyScope()),
                    Integer.toString(t.violations()),
                    Double.toString(t.arrears()),
                    Double.toString(t.demandRentMultiplier()),
                    Double.toString(t.demandFee()),
                    Boolean.toString(t.demandMonopolyScope()),
                    enc(t.demandConditions()),
                    Long.toString(t.demandGeneratedAt()),
                    Boolean.toString(t.counterUsed()),
                    Double.toString(t.farmSharePercent()),
                    enc(t.farmTerritory()),
                    Long.toString(t.farmExpiresAt()),
                    Boolean.toString(t.farmSuspended()),
                    Double.toString(t.farmCollected()),
                    Double.toString(t.farmRemitted()),
                    Double.toString(t.farmKept()),
                    Double.toString(t.farmQueuedRemit())));
        }
        return String.join(";", out);
    }

    /** Decode the flat shape; one malformed entry never sinks the record. */
    public static Map<UUID, CharterTerms> decodeTerms(String flat) {
        Map<UUID, CharterTerms> out = new LinkedHashMap<>();
        if (flat == null || flat.isEmpty()) {
            return out;
        }
        for (String entry : flat.split(";")) {
            if (entry.isBlank()) {
                continue;
            }
            try {
                String[] f = entry.split("\\|", -1);
                if (f.length < 24) {
                    continue;
                }
                CharterTerms t = new CharterTerms(UUID.fromString(f[0]), dec(f[1]),
                        Double.parseDouble(f[2]), Long.parseLong(f[3]),
                        Long.parseLong(f[4]), Long.parseLong(f[5]));
                t.setState(CharterTerms.State.valueOf(f[6]));
                t.setMonopolyScope(Boolean.parseBoolean(f[7]));
                t.setViolations(Integer.parseInt(f[8]));
                t.setArrears(Double.parseDouble(f[9]));
                t.setDemandRentMultiplier(Double.parseDouble(f[10]));
                t.setDemandFee(Double.parseDouble(f[11]));
                t.setDemandMonopolyScope(Boolean.parseBoolean(f[12]));
                t.setDemandConditions(dec(f[13]));
                t.setDemandGeneratedAt(Long.parseLong(f[14]));
                t.setCounterUsed(Boolean.parseBoolean(f[15]));
                t.setFarmSharePercent(Double.parseDouble(f[16]));
                t.setFarmTerritory(dec(f[17]));
                t.setFarmExpiresAt(Long.parseLong(f[18]));
                t.setFarmSuspended(Boolean.parseBoolean(f[19]));
                t.setFarmCollected(Double.parseDouble(f[20]));
                t.setFarmRemitted(Double.parseDouble(f[21]));
                t.setFarmKept(Double.parseDouble(f[22]));
                t.setFarmQueuedRemit(Double.parseDouble(f[23]));
                out.put(t.factionId(), t);
            } catch (IllegalArgumentException ignored) {
                // one malformed terms entry never sinks the company record
            }
        }
        return out;
    }
}
