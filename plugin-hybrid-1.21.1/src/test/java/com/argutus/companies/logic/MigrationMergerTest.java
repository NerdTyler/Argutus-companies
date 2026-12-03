package com.argutus.companies.logic;

import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.13 pins 13 + 14: the offline union merge -
 * fixture-driven conversion with exact totals, physical slices in
 * the right local files, name collisions tagged not renamed (J4),
 * seniority drops reported (J8), and CEO / UUID / citizen
 * collisions HALTING with nothing installed.
 */
class MigrationMergerTest {

    private Company company(String name, UUID ceo, double treasury, long createdAt) {
        Company co = new Company(UUID.randomUUID(), name, ceo, createdAt);
        co.setTreasury(treasury);
        return co;
    }

    // pin 13: union conversion, totals exact, slices + index right
    @Test
    void unionMergeZeroLoss() {
        UUID ceoH = UUID.randomUUID(), ceoV = UUID.randomUUID();
        Company hybridCo = company("Argutus Steel", ceoH, 5000, 1000);
        hybridCo.claims().add("world:0:0");
        hybridCo.claims().add("world:0:1");
        hybridCo.setHqKey("world:0:0");
        Company mecCorp = company("MecCorp", ceoV, 2500, 2000);
        mecCorp.claims().add("world:5:5");
        MarketListing listing = new MarketListing(hybridCo.id());
        listing.setListed(true);
        listing.setAuthorized(10_000);
        String ceoKey = "PLAYER:" + ceoH;
        listing.holdings().put(ceoKey, 1000);
        UUID loan = UUID.randomUUID();
        listing.escrows().put(loan, 100);
        listing.escrowSources().put(loan, Map.of(ceoKey, 100));

        var r = MigrationMerger.merge(List.of(hybridCo), List.of(mecCorp),
                Map.of(hybridCo.id(), listing), Map.of(), Map.of());
        assertFalse(r.halted, r.haltReason);
        assertEquals(2, r.companies.size());
        assertEquals(7500.0, r.totalsAfter.treasurySum(), 0.000001);
        assertEquals(r.totalsBefore.treasurySum(), r.totalsAfter.treasurySum(), 0.000001);
        assertEquals(1100, r.totalsAfter.outstandingShares());
        assertEquals(100, r.totalsAfter.escrowedShares());
        assertTrue(r.report().contains("zero-loss verification: PASS"));
        // Stamps: founding + owner = origin server; revision starts at 1.
        assertEquals("vanilla", mecCorp.foundingServer());
        assertEquals("vanilla", mecCorp.ownerServer());
        assertEquals(1, mecCorp.revision());
        // Holdings index built from the physical slices.
        assertEquals(2, hybridCo.holdingsIndex().get("hybrid").claims());
        assertTrue(hybridCo.holdingsIndex().get("hybrid").hq());
        assertEquals(1, mecCorp.holdingsIndex().get("vanilla").claims());
        // Physical slices land in the right servers' local files.
        assertEquals(1, r.localByServer.get("hybrid").size());
        assertEquals(1, r.localByServer.get("vanilla").size());
        assertTrue(r.localByServer.get("vanilla").get(0).get("claims") != null);
    }

    // pin 14 / J4: name collision - both keep the name, tags reported
    @Test
    void nameCollisionTagsBothRenamesNeither() {
        Company a = company("MecCorp", UUID.randomUUID(), 100, 1000);
        Company b = company("MecCorp", UUID.randomUUID(), 200, 2000);
        var r = MigrationMerger.merge(List.of(a), List.of(b), Map.of(), Map.of(), Map.of());
        assertFalse(r.halted, r.haltReason);
        assertEquals("MecCorp", a.name());
        assertEquals("MecCorp", b.name());
        assertTrue(r.report().contains("MecCorp [Hybrid]"));
        assertTrue(r.report().contains("MecCorp [Vanilla]"));
        assertTrue(r.report().contains("zero-loss verification: PASS"));
    }

    // pin 14 / J8: a board/employee seniority collision drops the later seat
    @Test
    void seniorityCollisionDropsLaterMembership() {
        UUID sharedPlayer = UUID.randomUUID();
        Company older = company("Older Co", UUID.randomUUID(), 100, 1000);
        older.employees().put(sharedPlayer, 500L); // joined earlier
        Company newer = company("Newer Co", UUID.randomUUID(), 100, 2000);
        newer.employees().put(sharedPlayer, 900L);
        var r = MigrationMerger.merge(List.of(older), List.of(newer), Map.of(), Map.of(), Map.of());
        assertFalse(r.halted, r.haltReason);
        assertEquals(1, r.memberDrops);
        assertTrue(older.isMember(sharedPlayer));
        assertFalse(newer.isMember(sharedPlayer));
        assertTrue(r.report().contains("membership drop"));
        assertTrue(r.report().contains("zero-loss verification: PASS"));
    }

    // pin 14 / J8: a CEO collision HALTS - nothing is produced for install
    @Test
    void ceoCollisionHalts() {
        UUID ceo = UUID.randomUUID();
        Company a = company("A Co", ceo, 100, 1000);
        Company b = company("B Co", ceo, 100, 2000);
        var r = MigrationMerger.merge(List.of(a), List.of(b), Map.of(), Map.of(), Map.of());
        assertTrue(r.halted);
        assertTrue(r.haltReason.contains("CEO collision"));
        assertTrue(r.companies.isEmpty());
    }

    // pin 14: a company UUID on both servers HALTS
    @Test
    void companyUuidCollisionHalts() {
        UUID id = UUID.randomUUID();
        Company a = new Company(id, "A Co", UUID.randomUUID(), 1000);
        Company b = new Company(id, "A Co Clone", UUID.randomUUID(), 2000);
        var r = MigrationMerger.merge(List.of(a), List.of(b), Map.of(), Map.of(), Map.of());
        assertTrue(r.halted);
        assertTrue(r.haltReason.contains("UUID collision"));
    }

    // pin 14 / 20.8.4: the same citizen id in both servers' books HALTS
    @Test
    void citizenCollisionHalts() {
        UUID citizen = UUID.randomUUID();
        Company a = company("A Co", UUID.randomUUID(), 100, 1000);
        Company b = company("B Co", UUID.randomUUID(), 100, 2000);
        MarketListing la = new MarketListing(a.id());
        la.holdings().put("CITIZEN:" + citizen, 10);
        MarketListing lb = new MarketListing(b.id());
        lb.holdings().put("CITIZEN:" + citizen, 5);
        var r = MigrationMerger.merge(List.of(a), List.of(b),
                Map.of(a.id(), la), Map.of(b.id(), lb), Map.of());
        assertTrue(r.halted);
        assertTrue(r.haltReason.contains("citizen"));
    }
}
