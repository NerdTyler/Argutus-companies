package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SPEC 28 (Companies 1.3.26): company-founded sovereign factions —
 * the pure half of the Companies surface. A mature company town
 * (SPEC 27) may be chartered into a sovereign faction; the core
 * engine (faction founding, capital conversion, secession carve,
 * purse routing) lives in ArgutusNPCs behind the reflective
 * {@code charterTownFaction} seam. Companies owns the CEO gate, the
 * company-friendly government list, the two-step confirm, and the
 * dissolve-into-faction marking. Everything here is Bukkit-free so
 * the grammar, the government list, the confirm text and the
 * success reading are unit-pinned.
 */
public final class CompanyCharterMath {

    private CompanyCharterMath() {
    }

    /**
     * Charter endowment (DESIGN DEFAULT): 25,000 moves from the
     * company treasury into the new faction's treasury — endowing
     * it, never burned (SPEC 25/26 doctrine). The amount is charged
     * NPCs-side; this constant is what the confirm surfaces quote,
     * so the two must be kept in step if NPCs retunes it.
     */
    public static final double CHARTER_COST = 25_000.0;

    /**
     * Company-friendly governments (Tyler's ruling, SPEC 28): a
     * company may only found a faction whose climate (SPEC 7) a
     * company can live under. Judged from ClimateTable:
     *   oligarchy   — 1% tax, the lightest hand on the books;
     *   technocracy — the council is the board, rule by the
     *                 company's own experts (certification regime);
     *   republic    — seizures barred and the corporate-policy
     *                 ballot lets the company shape its own law;
     *   junta       — 1.25x contract premium, the company as the
     *                 state's arsenal and quartermaster.
     * The rest are refused: fascist/monarchy/theocracy demand a
     * charter or a faith, feudal/warband bind by tribute and oath,
     * collective collectivizes, anarchist is no state at all.
     * Config {@code company-charter.governments} overrides this list.
     */
    public static final List<String> DEFAULT_GOVERNMENTS =
            List.of("oligarchy", "technocracy", "republic", "junta");

    /** Why each default government is company-friendly (SPEC 28). */
    public static final Map<String, String> GOVERNMENT_REASONS = Map.of(
            "oligarchy", "1% tax - the lightest hand on the books",
            "technocracy", "the council is the board - rule by the company's experts",
            "republic", "no seizures, and corporate policy by ballot",
            "junta", "1.25x contract premium - the company as state arsenal");

    /** Printed when ArgutusNPCs (or its charter surface) is absent/old. */
    public static final String ABSENT_REFUSAL =
            "Chartering a sovereign faction needs ArgutusNPCs - it is not running"
                    + " (or predates company charters) on this server.";

    /** Printed when the company-charter.enabled toggle is off. */
    public static final String DISABLED_REFUSAL =
            "Company charters are disabled on this server (company-charter.enabled).";

    public static String usage() {
        return "Usage: /company charter <town> <government> [secede] [dissolve]"
                + " - governments: " + String.join(", ", DEFAULT_GOVERNMENTS)
                + " (CEO only; run it once to see the quote, again to confirm)";
    }

    /**
     * Normalize a config government list: lowercased, trimmed,
     * blanks and duplicates dropped, order kept. A null/empty
     * config list falls back to the defaults — an empty override
     * never silently bans every charter (disable via
     * company-charter.enabled instead).
     */
    public static List<String> normalizeGovernments(List<String> configured) {
        List<String> out = new ArrayList<>();
        if (configured != null) {
            for (String g : configured) {
                if (g == null) {
                    continue;
                }
                String id = g.trim().toLowerCase(Locale.ROOT);
                if (!id.isEmpty() && !out.contains(id)) {
                    out.add(id);
                }
            }
        }
        return out.isEmpty() ? DEFAULT_GOVERNMENTS : List.copyOf(out);
    }

    /**
     * The governments a charter may actually pick: the local
     * company-friendly list, narrowed to what NPCs says it can
     * charter ({@code charterableGovernments("company")}) when NPCs
     * answers with a non-empty list. Local order wins; a government
     * NPCs offers but the local list refuses (a theocracy, say)
     * never leaks in, and one the config allows but NPCs cannot
     * charter is dropped rather than refused late. A null/empty
     * NPCs answer (absent/old) leaves the local list standing for
     * display — execution still refuses honestly in that state.
     */
    public static List<String> effectiveGovernments(List<String> local, List<String> npcs) {
        List<String> base = normalizeGovernments(local);
        if (npcs == null || npcs.isEmpty()) {
            return base;
        }
        List<String> offered = normalizeGovernments(npcs);
        List<String> out = new ArrayList<>();
        for (String g : base) {
            if (offered.contains(g)) {
                out.add(g);
            }
        }
        return List.copyOf(out);
    }

    /** One parsed charter request. Town keeps its typed case/spaces. */
    public record Parse(String town, String government, boolean secede,
                        boolean dissolve, boolean confirm) {

        /** RepeatConfirm key: same town/government/flags, case-folded. */
        public String key() {
            return town.toLowerCase(Locale.ROOT) + "|" + government
                    + "|" + secede + "|" + dissolve;
        }

        /** The command that repeats this request (confirm instruction). */
        public String command() {
            return "/company charter " + town + " " + government
                    + (secede ? " secede" : "") + (dissolve ? " dissolve" : "");
        }
    }

    /**
     * Parse the tokens after {@code charter}: {@code <town...>
     * <government> [secede] [dissolve] [confirm]}. Flags ride after
     * the government in any order ({@code --secede}/{@code --dissolve}/
     * {@code --confirm} are accepted anywhere, for town names that
     * would otherwise eat a trailing flag word). The government is
     * the last non-flag token; everything before it is the town.
     * Returns null when the shape is wrong (fewer than a town and a
     * government) — the caller prints usage. Whether the government
     * is company-friendly is judged against the effective list by
     * the caller, not here.
     */
    public static Parse parse(String[] args) {
        if (args == null) {
            return null;
        }
        List<String> tokens = new ArrayList<>();
        boolean secede = false;
        boolean dissolve = false;
        boolean confirm = false;
        for (String a : args) {
            if (a == null || a.isBlank()) {
                continue;
            }
            switch (a.toLowerCase(Locale.ROOT)) {
                case "--secede" -> secede = true;
                case "--dissolve" -> dissolve = true;
                case "--confirm" -> confirm = true;
                default -> tokens.add(a);
            }
        }
        // Trailing bare flags, any order, duplicates tolerated.
        while (!tokens.isEmpty()) {
            String last = tokens.get(tokens.size() - 1).toLowerCase(Locale.ROOT);
            if (last.equals("secede")) {
                secede = true;
            } else if (last.equals("dissolve")) {
                dissolve = true;
            } else if (last.equals("confirm")) {
                confirm = true;
            } else {
                break;
            }
            tokens.remove(tokens.size() - 1);
        }
        if (tokens.size() < 2) {
            return null;
        }
        String government = tokens.remove(tokens.size() - 1).toLowerCase(Locale.ROOT);
        String town = String.join(" ", tokens).trim();
        if (town.isEmpty() || government.isEmpty()) {
            return null;
        }
        return new Parse(town, government, secede, dissolve, confirm);
    }

    /**
     * The two-step confirm quote (command and GUI print the same
     * lines): the endowment cost, the secession cost note, and the
     * state-linked vs dissolve choice spelled out — the CEO picks
     * with eyes open, and the default (neither flag) is the
     * conservative one on both axes.
     */
    public static List<String> confirmLines(String companyName, Parse p, double treasury) {
        List<String> lines = new ArrayList<>();
        lines.add("Charter " + p.town() + " as a sovereign " + p.government()
                + " faction, founded by " + companyName + "?");
        String reason = GOVERNMENT_REASONS.get(p.government());
        if (reason != null) {
            lines.add("Government: " + p.government() + " - " + reason + ".");
        }
        lines.add("Cost: " + money(CHARTER_COST) + " from the company treasury endows"
                + " the new faction's treasury (never burned). Treasury now: "
                + money(treasury) + ".");
        lines.add(p.secede()
                ? "Secede: the town's land is carved out of its host faction -"
                        + " a secession cost is charged on top, routed to the host"
                        + " (the exact sum is judged by ArgutusNPCs)."
                : "No secession: the charter proceeds only with the host faction's"
                        + " consent / on land the company may lawfully take sovereign"
                        + " (judged by ArgutusNPCs); add 'secede' to carve the land"
                        + " out at a secession cost instead.");
        lines.add(p.dissolve()
                ? "Dissolve: on success the company dissolves INTO the faction -"
                        + " its purse routes to the faction, the record is marked"
                        + " dissolved-into-faction and removed. If the charter fails,"
                        + " the company is untouched."
                : "State-linked: the company survives as the faction's chartered"
                        + " company (add 'dissolve' to dissolve it into the faction"
                        + " instead).");
        lines.add("You, the CEO, become the founding leader; the town becomes the capital.");
        return lines;
    }

    private static String money(double amount) {
        return String.format(Locale.ROOT, "%,.0f", amount);
    }

    /**
     * Did NPCs' charter answer report success? The seam returns a
     * human message, not a boolean, so the reading is defensive by
     * design (SPEC 28): success requires a positive founding marker
     * AND no refusal marker. Anything ambiguous reads as NOT
     * success — the only thing riding on this verdict is the
     * dissolve-into-faction marking, and a failure must never
     * dissolve the company. A false negative leaves the company
     * standing state-linked beside its faction, which the CEO can
     * still disband by hand; a false positive would destroy it.
     */
    public static boolean succeeded(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        String m = message.replaceAll("[§&][0-9a-fk-orA-FK-OR]", "")
                .toLowerCase(Locale.ROOT);
        for (String refusal : REFUSAL_MARKERS) {
            if (m.contains(refusal)) {
                return false;
            }
        }
        for (String marker : SUCCESS_MARKERS) {
            if (m.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private static final List<String> SUCCESS_MARKERS = List.of(
            "chartered", "founded", "sovereign", "proclaimed",
            "new faction", "now stands", "established");

    private static final List<String> REFUSAL_MARKERS = List.of(
            "cannot", "can't", "can not", "refus", "fail", "denied",
            "insufficient", "not enough", "unknown", "invalid",
            "already", "only the", "must", "need", "no such",
            "not a ", "not your", "blocked", "unavailable", "error",
            "does not", "doesn't", "isn't", "aren't", "won't",
            "no company", "no town", "not found", "too poor");
}
