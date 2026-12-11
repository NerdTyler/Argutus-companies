package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SPEC 27 (Companies 1.3.25): company towns — the pure half of the
 * Companies/NPCs interface contract. The town itself (host-faction
 * Town record, company ownership overlay, citizens, policy) lives in
 * ArgutusNPCs; Companies owns the company facts NPCs judges founding
 * and administration by, the dissolution notice, and the
 * /company town forwarding surface. Everything here is Bukkit-free
 * so the contract shape is unit-pinned.
 */
public final class CompanyTownMath {

    private CompanyTownMath() {
    }

    /** Subcommands of /company town, implemented NPCs-side (SPEC 27). */
    public static final List<String> SUBCOMMANDS = List.of(
            "found", "list", "info", "policy", "treasury", "rename", "transfer", "dissolve");

    /** Printed when ArgutusNPCs (or its company-town surface) is absent. */
    public static final String ABSENT_REFUSAL =
            "Company towns need ArgutusNPCs - it is not running (or predates company towns) on this server.";

    /** Printed when the company-towns.enabled toggle is off. */
    public static final String DISABLED_REFUSAL =
            "Company towns are disabled on this server (company-towns.enabled).";

    public static String usage() {
        return "Usage: /company town " + String.join("|", SUBCOMMANDS) + " ...";
    }

    /**
     * Is this company's CEO an NPC/state director rather than a
     * player? Heuristic over the signals Companies actually carries
     * (there is no explicit npcCeo flag on the record):
     *   - npcBank: the company is flagged an NPC-director bank
     *     (SPEC 18.11) — its CEO seat is the Director's, not a
     *     player's;
     *   - the CEO uuid is a known NPC citizen (NPCs' citizenName
     *     resolves it) — NPC-founded companies seat a citizen;
     *   - the CEO uuid has never played on this server
     *     (OfflinePlayer.hasPlayedBefore() == false) — the same
     *     signal relationOf's STATE reading uses for state-chartered
     *     companies (SPEC 21).
     * ownerFaction alone is NOT a signal: a faction-owned company
     * can seat a player CEO as its appointee, and that CEO is a
     * player. Any one positive signal marks the company NPC-led;
     * a player CEO who has played before and is no citizen is never
     * marked, whatever flags the company carries short of npcBank.
     */
    public static boolean npcCeo(boolean npcBank, boolean ceoHasPlayedBefore, boolean ceoIsCitizen) {
        return npcBank || ceoIsCitizen || !ceoHasPlayedBefore;
    }

    /**
     * The companyTownFacts contract map (SPEC 27): exactly these
     * keys, lists sorted for determinism, hqFactionId "" when the
     * company has no jurisdiction. Callers gather the inputs fresh;
     * this only shapes them.
     */
    public static Map<String, Object> facts(String name, UUID ceo, double treasury,
                                            String hqFactionId,
                                            Collection<UUID> tenancyGrants,
                                            Collection<UUID> charters,
                                            Collection<String> claims,
                                            boolean npcCeo) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name == null ? "" : name);
        out.put("ceo", ceo == null ? "" : ceo.toString());
        out.put("treasury", treasury);
        out.put("hqFactionId", hqFactionId == null ? "" : hqFactionId);
        out.put("tenancyGrants", sortedIds(tenancyGrants));
        out.put("charters", sortedIds(charters));
        List<String> claimKeys = claims == null ? new ArrayList<>() : new ArrayList<>(claims);
        claimKeys.removeIf(k -> k == null || k.isEmpty());
        claimKeys.sort(String::compareTo);
        out.put("claims", claimKeys);
        out.put("npcCeo", npcCeo);
        return out;
    }

    private static List<String> sortedIds(Collection<UUID> ids) {
        List<String> out = new ArrayList<>();
        if (ids != null) {
            for (UUID id : ids) {
                if (id != null) {
                    out.add(id.toString());
                }
            }
        }
        out.sort(String::compareTo);
        return out;
    }
}
