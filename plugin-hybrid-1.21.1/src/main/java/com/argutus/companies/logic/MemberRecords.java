package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Name -&gt; member-record resolution for the member-management
 * text acts (1.3.12, shipped-code audit NEW-1).
 *
 * The 1.3.10 L2 fix gave the GUI record-based member management:
 * fire / board add / board remove / pushout call act on a member's
 * RECORD through CompanyManager's UUID overloads, online or not.
 * The text leg kept resolving its targets through
 * Bukkit.getPlayerExact, so a CEO whose board member was offline
 * could fire or push out only by GUI — the exact leg divergence
 * the parity standard forbids.
 *
 * This seam is the text leg's resolver: given the company's member
 * records as a UUID -&gt; display-name map (built from the records
 * themselves, never from the online-player list), a typed name
 * resolves under the same convention CompanyManager.byName uses
 * for company names — an exact case-insensitive match. Two
 * records carrying the same display name resolve to AMBIGUOUS
 * rather than a silent pick: the act is refused and the GUI,
 * which addresses records by UUID, is named as the way through.
 * Pure; unit-pinned.
 */
public final class MemberRecords {

    public enum Kind { FOUND, NOT_FOUND, AMBIGUOUS }

    /** The outcome of resolving one typed name against the records. */
    public record Resolution(Kind kind, UUID id) {
        public static Resolution found(UUID id) {
            return new Resolution(Kind.FOUND, id);
        }

        public static Resolution notFound() {
            return new Resolution(Kind.NOT_FOUND, null);
        }

        public static Resolution ambiguous() {
            return new Resolution(Kind.AMBIGUOUS, null);
        }
    }

    private MemberRecords() {
    }

    /**
     * Resolve a typed player name against member records
     * (UUID -&gt; display name). Exact case-insensitive match,
     * the byName convention; blank input finds nothing.
     */
    public static Resolution resolve(Map<UUID, String> recordNames, String typed) {
        if (recordNames == null || typed == null || typed.isBlank()) {
            return Resolution.notFound();
        }
        String wanted = typed.trim();
        UUID match = null;
        for (Map.Entry<UUID, String> e : recordNames.entrySet()) {
            if (e.getValue() != null && e.getValue().equalsIgnoreCase(wanted)) {
                if (match != null) {
                    return Resolution.ambiguous();
                }
                match = e.getKey();
            }
        }
        return match == null ? Resolution.notFound() : Resolution.found(match);
    }

    /**
     * The names tab completion offers for a record act: the
     * records' own display names, de-duplicated and sorted —
     * offline members included, which is the point of the fix.
     */
    public static List<String> completionNames(Map<UUID, String> recordNames) {
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (recordNames != null) {
            for (String name : recordNames.values()) {
                if (name != null && !name.isBlank()) {
                    names.add(name);
                }
            }
        }
        return new ArrayList<>(names);
    }
}
