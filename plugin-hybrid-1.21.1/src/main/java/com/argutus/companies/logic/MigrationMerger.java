package com.argutus.companies.logic;

import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * SPEC section 20.8: the one-time offline merge, as pure logic.
 * The merge is a UNION - a company exists on exactly one server, so
 * no treasury, membership or share ledger needs arithmetic to
 * merge. What collides is enumerated and reported BEFORE anything
 * installs (this class installs nothing; store/MigrationTool is
 * the offline driver that prints the report and, only on an
 * explicit --install with a clean report, writes the shared
 * records):
 *
 * - company UUID collision across the two sets: HALT.
 * - citizen-holder UUID collision across two listings: HALT.
 * - CEO membership collision (one player CEO of two companies):
 *   HALT for a manual call (J8) - the merger never auto-deposes.
 * - board/employee collisions: seniority - the earlier joined-at
 *   survives, the later membership is dropped and reported (J8).
 *   (Board seats carry no joined-at in the model; a board seat's
 *   seniority is its company's founding stamp - judgment call
 *   recorded in SPEC 20.)
 * - display-name collisions: BOTH companies keep their names (J4);
 *   the report lists the [Hybrid]/[Vanilla] tags unified surfaces
 *   will show.
 *
 * Zero-loss (20.8.4): treasury sum, outstanding shares and escrow
 * totals must match the sources EXACTLY after conversion; member
 * counts must match after the reported seniority drops.
 */
public final class MigrationMerger {

    private MigrationMerger() {
    }

    /** One player's membership claim on one company, pre-merge. */
    private record Membership(UUID player, UUID company, String role, long joinedAt, String server) {
    }

    public static final class Result {
        public boolean halted;
        public String haltReason;
        public final List<Company> companies = new ArrayList<>();
        public final Map<UUID, MarketListing> listings = new LinkedHashMap<>();
        /** server-id -> that server's per-company local slices (RecordCodec maps). */
        public final Map<String, List<Map<String, String>>> localByServer = new TreeMap<>();
        public final List<String> reportLines = new ArrayList<>();
        public CrossServerMath.Totals totalsBefore;
        public CrossServerMath.Totals totalsAfter;
        public int memberDrops;

        public String report() {
            return String.join("\n", reportLines);
        }
    }

    public static Result merge(List<Company> hybridCompanies, List<Company> vanillaCompanies,
                               Map<UUID, MarketListing> hybridListings,
                               Map<UUID, MarketListing> vanillaListings,
                               Map<UUID, UUID> homeFactionByCompany) {
        Result r = new Result();
        List<Company> all = new ArrayList<>();
        Map<UUID, String> origin = new HashMap<>();
        for (Company co : hybridCompanies) {
            all.add(co);
            origin.put(co.id(), "hybrid");
        }
        for (Company co : vanillaCompanies) {
            if (origin.containsKey(co.id())) {
                r.halted = true;
                r.haltReason = "company UUID collision: " + co.id()
                        + " exists on BOTH servers - two copies of one company is a different problem; merge HALTED.";
                r.reportLines.add(r.haltReason);
                return r;
            }
            all.add(co);
            origin.put(co.id(), "vanilla");
        }
        Map<UUID, MarketListing> listings = new LinkedHashMap<>();
        listings.putAll(hybridListings);
        for (Map.Entry<UUID, MarketListing> e : vanillaListings.entrySet()) {
            if (listings.containsKey(e.getKey()) && !origin.get(e.getKey()).equals("vanilla")) {
                r.halted = true;
                r.haltReason = "listing collision for company " + e.getKey() + "; merge HALTED.";
                r.reportLines.add(r.haltReason);
                return r;
            }
            listings.put(e.getKey(), e.getValue());
        }
        // Citizen-holder collision across servers halts (20.8.4): citizen
        // UUIDs are per-server NPC record ids and must not collide. A
        // citizen holding shares in two companies on the SAME server is
        // normal; appearing in BOTH servers' books is the collision.
        Set<UUID> hybridCitizens = citizensOf(hybridListings);
        Set<UUID> vanillaCitizens = citizensOf(vanillaListings);
        Set<UUID> citizenCollision = new HashSet<>(hybridCitizens);
        citizenCollision.retainAll(vanillaCitizens);
        if (!citizenCollision.isEmpty()) {
            r.halted = true;
            r.haltReason = "citizen UUID collision across servers: " + citizenCollision
                    + " - per-server NPC ids must not collide; merge HALTED.";
            r.reportLines.add(r.haltReason);
            return r;
        }

        r.totalsBefore = totals(all, listings);

        // ---- membership collisions (J8) ----
        Map<UUID, List<Membership>> byPlayer = new HashMap<>();
        for (Company co : all) {
            String server = origin.get(co.id());
            byPlayer.computeIfAbsent(co.ceo(), k -> new ArrayList<>())
                    .add(new Membership(co.ceo(), co.id(), "CEO", co.createdAt(), server));
            for (UUID b : co.board()) {
                byPlayer.computeIfAbsent(b, k -> new ArrayList<>())
                        .add(new Membership(b, co.id(), "BOARD", co.createdAt(), server));
            }
            co.employees().forEach((id, joined) -> byPlayer.computeIfAbsent(id, k -> new ArrayList<>())
                    .add(new Membership(id, co.id(), "EMPLOYEE", joined, server)));
        }
        List<String> drops = new ArrayList<>();
        for (Map.Entry<UUID, List<Membership>> e : byPlayer.entrySet()) {
            List<Membership> ms = e.getValue();
            Set<UUID> companiesOf = new HashSet<>();
            ms.forEach(m -> companiesOf.add(m.company()));
            if (companiesOf.size() < 2) {
                continue;
            }
            boolean anyCeo = ms.stream().anyMatch(m -> m.role().equals("CEO"));
            if (anyCeo) {
                r.halted = true;
                r.haltReason = "CEO collision: player " + e.getKey()
                        + " holds a CEO seat in more than one company across the two servers ("
                        + ms + ") - auto-deposing a CEO is the one merge act taken only by a manual call; merge HALTED.";
                r.reportLines.add(r.haltReason);
                return r;
            }
            Membership survivor = ms.get(0);
            for (Membership m : ms) {
                if (CrossServerMath.firstMembershipSurvives(m.joinedAt(), survivor.joinedAt())
                        && m != survivor) {
                    survivor = m;
                }
            }
            for (Membership m : ms) {
                if (m == survivor) {
                    continue;
                }
                Company loser = find(all, m.company());
                if (loser != null) {
                    loser.board().remove(e.getKey());
                    loser.employees().remove(e.getKey());
                }
                drops.add("membership drop: player " + e.getKey() + " loses " + m.role()
                        + " in " + (loser == null ? m.company() : loser.name()) + " [" + m.server()
                        + "] (joined " + m.joinedAt() + ") - seniority keeps "
                        + survivor.role() + " in company " + survivor.company()
                        + " [" + survivor.server() + "] (joined " + survivor.joinedAt() + ")");
                r.memberDrops++;
            }
        }

        // ---- stamp spine fields + build local slices + holdings index ----
        for (Company co : all) {
            String server = origin.get(co.id());
            co.setFoundingServer(server);
            co.setOwnerServer(server); // pre-merge every HQ sits on its origin server (20.4)
            co.setHomeFaction(homeFactionByCompany.get(co.id()));
            co.setRevision(1);
            co.setWriter(server);
            Map<String, String> slice = RecordCodec.encodeLocalSlice(co);
            r.localByServer.computeIfAbsent(server, k -> new ArrayList<>()).add(slice);
            if (!co.claims().isEmpty() || co.hqKey() != null) {
                co.holdingsIndex().put(server,
                        new Company.HoldingsSummary(co.claims().size(), co.hqKey() != null));
            }
            r.companies.add(co);
        }
        for (MarketListing l : listings.values()) {
            l.setRevision(1);
            l.setWriter(origin.get(l.companyId()));
            r.listings.put(l.companyId(), l);
        }

        // ---- name collisions (J4) ----
        List<String> names = new ArrayList<>();
        all.forEach(co -> names.add(co.name()));
        List<String> collisionLines = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Company co : all) {
            if (CrossServerMath.nameCollides(co.name(), names) && seen.add(co.name().toLowerCase())) {
                List<String> tagged = new ArrayList<>();
                for (Company other : all) {
                    if (other.name().equalsIgnoreCase(co.name())) {
                        tagged.add(CrossServerMath.displayName(other.name(), other.foundingServer(), true, true)
                                + " (" + other.id().toString().substring(0, 8) + ")");
                    }
                }
                collisionLines.add("name collision: " + String.join(" vs ", tagged)
                        + " - both keep the name; the tag shows on unified surfaces only (J4)");
            }
        }

        r.totalsAfter = totals(r.companies, r.listings);
        boolean zeroLoss = CrossServerMath.zeroLoss(r.totalsBefore, r.totalsAfter, r.memberDrops);

        r.reportLines.add("=== ArgutusCompanies cross-server merge report (section 20.8) ===");
        r.reportLines.add("companies: " + hybridCompanies.size() + " hybrid + "
                + vanillaCompanies.size() + " vanilla = " + r.companies.size() + " shared records");
        r.reportLines.add("listings: " + r.listings.size() + " shared records");
        r.reportLines.addAll(collisionLines);
        if (collisionLines.isEmpty()) {
            r.reportLines.add("name collisions: none");
        }
        r.reportLines.addAll(drops);
        if (drops.isEmpty()) {
            r.reportLines.add("membership drops: none");
        }
        r.reportLines.add("totals BEFORE: treasury " + r.totalsBefore.treasurySum()
                + ", members " + r.totalsBefore.members()
                + ", outstanding shares " + r.totalsBefore.outstandingShares()
                + ", escrowed shares " + r.totalsBefore.escrowedShares());
        r.reportLines.add("totals AFTER:  treasury " + r.totalsAfter.treasurySum()
                + ", members " + r.totalsAfter.members()
                + ", outstanding shares " + r.totalsAfter.outstandingShares()
                + ", escrowed shares " + r.totalsAfter.escrowedShares());
        r.reportLines.add("zero-loss verification: " + (zeroLoss ? "PASS" : "FAIL")
                + " (members after = before - " + r.memberDrops + " reported seniority drops)");
        if (!zeroLoss) {
            r.halted = true;
            r.haltReason = "zero-loss verification FAILED - nothing installs.";
            r.reportLines.add(r.haltReason);
        }
        return r;
    }

    private static Set<UUID> citizensOf(Map<UUID, MarketListing> listings) {
        Set<UUID> out = new HashSet<>();
        for (MarketListing l : listings.values()) {
            for (String key : l.holdings().keySet()) {
                if (key.startsWith("CITIZEN:")) {
                    out.add(UUID.fromString(key.substring("CITIZEN:".length())));
                }
            }
        }
        return out;
    }

    private static Company find(List<Company> all, UUID id) {
        for (Company co : all) {
            if (co.id().equals(id)) {
                return co;
            }
        }
        return null;
    }

    private static CrossServerMath.Totals totals(List<Company> companies, Map<UUID, MarketListing> listings) {
        double treasury = 0;
        int members = 0;
        for (Company co : companies) {
            treasury += co.treasury();
            members += co.memberCount();
        }
        int outstanding = 0, escrowed = 0;
        for (MarketListing l : listings.values()) {
            outstanding += l.outstanding();
            escrowed += l.escrowedShares();
        }
        return new CrossServerMath.Totals(treasury, members, outstanding, escrowed);
    }
}
