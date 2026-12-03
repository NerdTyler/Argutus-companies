package com.argutus.companies.store;

import com.argutus.companies.logic.RecordCodec;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;
import com.argutus.companies.store.SharedRecordStore.Kind;
import com.argutus.companies.store.SharedRecordStore.MutateResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.13 pins for the 1.3.16 FIX WAVE, exercised through
 * the production write-through path itself: two SharedRecordStore +
 * SharedBookSync pairs on one temp directory ARE the two servers'
 * managers (CompanyManager.save / syncSharedCompany and
 * MarketManager.save / syncSharedListing delegate to exactly these
 * calls). The held build pinned the spine at store level only; the
 * audit's seven LARGE findings all lived in the manager wiring
 * these pins now cover.
 */
class SharedBookSyncTest {

    private static final Logger LOG = Logger.getLogger("test");

    private SharedRecordStore hybrid(Path dir) {
        return new SharedRecordStore(dir, "hybrid", 30, LOG);
    }

    private SharedRecordStore vanilla(Path dir) {
        return new SharedRecordStore(dir, "vanilla", 30, LOG);
    }

    /** Founding, exactly as CompanyManager.registerSharedFounding does it. */
    private Company foundOn(SharedRecordStore store, SharedBookSync sync, String name, UUID ceo) {
        Company co = new Company(UUID.randomUUID(), name, ceo, 1L);
        co.setFoundingServer(store.serverId());
        co.setOwnerServer(store.serverId());
        co.setRevision(1);
        co.setWriter(store.serverId());
        assertTrue(store.create(Kind.COMPANY, co.id(), RecordCodec.encodeCompany(co)));
        var snap = store.readFresh(Kind.COMPANY, co.id());
        assertNotNull(snap);
        sync.primeCompany(co.id(), snap.fields());
        return co;
    }

    // L1 / pin 11: a hire written through on one server is visible in
    // the other server's fresh read - membership is a book fact, not
    // a boot-time cache.
    @Test
    void hireWritesThroughAndPeerSeesTheMember(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        SharedBookSync vSync = new SharedBookSync(vStore, LOG);
        UUID ceo = UUID.randomUUID();
        UUID hire = UUID.randomUUID();
        Company co = foundOn(hStore, hSync, "MecCorp", ceo);

        // The hire act, through the save() write-through shape.
        co.employees().put(hire, 42L);
        assertTrue(hSync.syncCompany(co.id(), RecordCodec.encodeCompany(co), false));

        // The peer's fresh read carries the member.
        var snap = vStore.readFresh(Kind.COMPANY, co.id());
        assertNotNull(snap);
        Company peerView = RecordCodec.decodeCompany(snap.fields());
        assertTrue(peerView.isMember(hire));
        assertEquals(42L, peerView.employees().get(hire));

        // And the one-company rule scan (sharedCompanyOf's shape)
        // over the peer's view finds the membership.
        boolean found = false;
        for (UUID id : vSync.sharedCompanyIds()) {
            var s = vStore.readFresh(Kind.COMPANY, id);
            if (s != null && RecordCodec.decodeCompany(s.fields()).isMember(hire)) {
                found = true;
            }
        }
        assertTrue(found);
    }

    // L1: disjoint concurrent writes from the two servers MERGE -
    // neither server's whole-record copy overwrites the other's keys.
    @Test
    void disjointWritesFromBothServersMerge(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        SharedBookSync vSync = new SharedBookSync(vStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());

        // Vanilla loads the company (boot shape) and primes its baseline.
        var vSnap = vStore.readFresh(Kind.COMPANY, co.id());
        Company vCo = RecordCodec.decodeCompany(vSnap.fields());
        vSync.primeCompany(co.id(), vSnap.fields());

        // Hybrid sets the wage; vanilla deposits into the treasury -
        // each against its own baseline, hybrid first.
        co.setWage(120);
        assertTrue(hSync.syncCompany(co.id(), RecordCodec.encodeCompany(co), false));
        vCo.setTreasury(750);
        assertTrue(vSync.syncCompany(co.id(), RecordCodec.encodeCompany(vCo), false));

        Company merged = RecordCodec.decodeCompany(hStore.readFresh(Kind.COMPANY, co.id()).fields());
        assertEquals(120, merged.wage(), 1e-9, "hybrid's wage change must survive vanilla's write");
        assertEquals(750, merged.treasury(), 1e-9, "vanilla's treasury change must survive hybrid's write");
    }

    // Pin 17's substance: the treasury seam's delta shape conserves
    // money across servers - interleaved deposits/withdrawals on the
    // shared record sum exactly, and an over-draw refuses clean.
    @Test
    void treasuryDeltaSeamConservesAcrossServers(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());
        UUID id = co.id();

        assertEquals(MutateResult.OK, hStore.mutate(Kind.COMPANY, id, fields -> {
            fields.put("treasury", Double.toString(Double.parseDouble(fields.getOrDefault("treasury", "0")) + 100));
            return fields;
        }));
        assertEquals(MutateResult.OK, vStore.mutate(Kind.COMPANY, id, fields -> {
            double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
            if (t < 40) {
                return null;
            }
            fields.put("treasury", Double.toString(t - 40));
            return fields;
        }));
        assertEquals(MutateResult.CONFLICT_REFUSED, vStore.mutate(Kind.COMPANY, id, fields -> {
            double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
            if (t < 999) {
                return null; // insufficient: refuse, write nothing
            }
            fields.put("treasury", "0");
            return fields;
        }));
        double end = Double.parseDouble(hStore.readFresh(Kind.COMPANY, id).fields().get("treasury"));
        assertEquals(60, end, 1e-9);
    }

    // L7: a company dissolved on the owner never resurrects from the
    // peer's stale local save - sync refuses to recreate it, and the
    // reconcile input (sharedCompanyIds) no longer lists it.
    @Test
    void dissolvedCompanyIsNotResurrectedByPeerSave(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        SharedBookSync vSync = new SharedBookSync(vStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());

        var vSnap = vStore.readFresh(Kind.COMPANY, co.id());
        Company vCo = RecordCodec.decodeCompany(vSnap.fields());
        vSync.primeCompany(co.id(), vSnap.fields());

        // Owner dissolves: both records die (disbandCompany's shape).
        assertTrue(hStore.delete(Kind.COMPANY, co.id()));
        hSync.forgetCompany(co.id());

        // The peer's next ordinary save must NOT recreate the record.
        vCo.setWage(55);
        assertFalse(vSync.syncCompany(co.id(), RecordCodec.encodeCompany(vCo), false));
        assertNull(vStore.readFresh(Kind.COMPANY, co.id()));
        assertFalse(vSync.sharedCompanyIds().contains(co.id()));
    }

    // L4 / pin 16's engine half: with the mount gone the sync refuses
    // and writes nothing anywhere - there is no local fallback book
    // for the write-through to fall back TO.
    @Test
    void degradedSyncRefusesAndWritesNothing(@TempDir Path dir) {
        Path missing = dir.resolve("not-mounted");
        SharedRecordStore store = new SharedRecordStore(missing, "hybrid", 30, LOG);
        assertFalse(store.available());
        SharedBookSync sync = new SharedBookSync(store, LOG);
        Company co = new Company(UUID.randomUUID(), "MecCorp", UUID.randomUUID(), 1L);
        assertFalse(sync.syncCompany(co.id(), RecordCodec.encodeCompany(co), true));
        assertFalse(sync.syncListing(co.id(), RecordCodec.encodeListing(new MarketListing(co.id())), true));
        assertFalse(Files.exists(missing.resolve("companies")),
                "no record directory may be created by a refused sync");
    }

    // L6: list and delist mirror to the book - the peer reads listed
    // the moment the listing lands, and reads unlisted after delist
    // (the record stays, listed=false, exactly as freshListing reads).
    @Test
    void listAndDelistMirrorToTheBook(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());

        MarketListing l = new MarketListing(co.id());
        l.setListed(true);
        l.setLastPrice(12.5);
        // listCompany's create-through shape.
        assertTrue(hSync.syncListing(co.id(), RecordCodec.encodeListing(l), true));
        MarketListing peerView = RecordCodec.decodeListing(
                vStore.readFresh(Kind.LISTING, co.id()).fields());
        assertTrue(peerView.listed());
        assertEquals(12.5, peerView.lastPrice(), 1e-9);

        // Delist: a merge write of listed=false, not a delete.
        l.setListed(false);
        assertTrue(hSync.syncListing(co.id(), RecordCodec.encodeListing(l), false));
        MarketListing after = RecordCodec.decodeListing(
                vStore.readFresh(Kind.LISTING, co.id()).fields());
        assertFalse(after.listed());
    }

    // L6: an escrow draw lands on the book through the same merge -
    // the peer's fresh listing carries the escrow and its sources.
    @Test
    void escrowDrawMirrorsToTheBook(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());
        UUID loanId = UUID.randomUUID();
        String ceoKey = "PLAYER:" + co.ceo();

        MarketListing l = new MarketListing(co.id());
        l.setListed(true);
        l.addShares(ceoKey, 400);
        assertTrue(hSync.syncListing(co.id(), RecordCodec.encodeListing(l), true));

        l.applyEscrowDraw(loanId, Map.of(ceoKey, 100));
        assertTrue(hSync.syncListing(co.id(), RecordCodec.encodeListing(l), false));

        MarketListing peerView = RecordCodec.decodeListing(
                vStore.readFresh(Kind.LISTING, co.id()).fields());
        assertEquals(100, peerView.escrows().get(loanId));
        assertEquals(300, peerView.sharesOf(ceoKey));
    }

    // L2 / 20.6.2: the trade pair judges the LOCKED fresh listing -
    // a holder's tradedToday counts BOTH servers, so a buy that
    // would breach the unified cap refuses inside the protocol and
    // writes nothing (no committed local trade, no divergence).
    @Test
    void tradePairCountsTradedTodayAcrossBothServers(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedRecordStore vStore = vanilla(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());
        UUID id = co.id();
        String holderKey = "PLAYER:" + UUID.randomUUID();
        int cap = 50;

        MarketListing l = new MarketListing(id);
        l.setListed(true);
        l.setAuthorized(1000);
        l.setLastPrice(10);
        assertTrue(hSync.syncListing(id, RecordCodec.encodeListing(l), true));
        // Treasury seed for the redemption side.
        assertEquals(MutateResult.OK, hStore.mutate(Kind.COMPANY, id, fields -> {
            fields.put("treasury", "10000");
            return fields;
        }));

        // Vanilla's buy of 30 lands first (the pair protocol shape
        // coreBuyShared runs: treasury delta + listing delta applied
        // to the locked fresh records).
        var first = vStore.transactPair(id,
                fields -> {
                    fields.put("treasury", Double.toString(
                            Double.parseDouble(fields.getOrDefault("treasury", "0")) + 300));
                    return fields;
                },
                fields -> {
                    MarketListing tmp = RecordCodec.decodeListing(fields);
                    tmp.addShares(holderKey, 30);
                    tmp.tradedToday().merge(holderKey, 30, Integer::sum);
                    return RecordCodec.encodeListing(tmp);
                },
                300);
        assertEquals(MutateResult.OK, first);

        // Hybrid's buy of 30 more for the SAME holder breaches the
        // unified cap (30 + 30 > 50): the listing mutator refuses
        // against the locked record and the pair writes NOTHING.
        var second = hStore.transactPair(id,
                fields -> {
                    fields.put("treasury", Double.toString(
                            Double.parseDouble(fields.getOrDefault("treasury", "0")) + 300));
                    return fields;
                },
                fields -> {
                    MarketListing tmp = RecordCodec.decodeListing(fields);
                    if (tmp.tradedToday().getOrDefault(holderKey, 0) + 30 > cap) {
                        return null;
                    }
                    tmp.addShares(holderKey, 30);
                    tmp.tradedToday().merge(holderKey, 30, Integer::sum);
                    return RecordCodec.encodeListing(tmp);
                },
                300);
        assertEquals(MutateResult.CONFLICT_REFUSED, second);

        MarketListing end = RecordCodec.decodeListing(hStore.readFresh(Kind.LISTING, id).fields());
        assertEquals(30, end.sharesOf(holderKey), "the refused trade wrote no shares");
        assertEquals(30, end.tradedToday().get(holderKey), "tradedToday holds the one landed trade only");
        double treasury = Double.parseDouble(hStore.readFresh(Kind.COMPANY, id).fields().get("treasury"));
        assertEquals(10300, treasury, 1e-9, "the refused trade moved no treasury");
    }

    // A clean local copy syncs as a no-op: true, and the record's
    // revision does not move (the write-through is not a write pump).
    @Test
    void cleanSyncIsANoop(@TempDir Path dir) {
        SharedRecordStore hStore = hybrid(dir);
        SharedBookSync hSync = new SharedBookSync(hStore, LOG);
        Company co = foundOn(hStore, hSync, "MecCorp", UUID.randomUUID());
        long revBefore = hStore.readFresh(Kind.COMPANY, co.id()).revision();
        assertTrue(hSync.syncCompany(co.id(), RecordCodec.encodeCompany(co), false));
        assertEquals(revBefore, hStore.readFresh(Kind.COMPANY, co.id()).revision());
        assertFalse(hSync.companyDirty(co.id(), RecordCodec.encodeCompany(co)));
    }
}
