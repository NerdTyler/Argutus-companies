package com.argutus.companies.store;

import com.argutus.companies.logic.RecordCodec;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.13 pins 2-7, 9-11, 15-17 against a temp directory
 * standing in for the bind mount: two store instances on one
 * directory ARE the two servers (hybrid + vanilla).
 */
class SharedRecordStoreTest {

    private static final Logger LOG = Logger.getLogger("test");

    private SharedRecordStore hybrid(Path dir) {
        return new SharedRecordStore(dir, "hybrid", 30, LOG);
    }

    private SharedRecordStore vanilla(Path dir) {
        return new SharedRecordStore(dir, "vanilla", 30, LOG);
    }

    private Map<String, String> companyFields(UUID id, double treasury) {
        Company co = new Company(id, "MecCorp", UUID.randomUUID(), 1L);
        co.setTreasury(treasury);
        co.setRevision(1);
        co.setWriter("hybrid");
        return RecordCodec.encodeCompany(co);
    }

    private Map<String, String> listingFields(UUID id) {
        MarketListing l = new MarketListing(id);
        l.setListed(true);
        l.setLastPrice(5.0);
        l.setRevision(1);
        l.setWriter("hybrid");
        return RecordCodec.encodeListing(l);
    }

    // pin 11/15: a record created by one server reads fresh on the other
    @Test
    void createReadsFreshAcrossServers(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        assertTrue(hybrid(dir).create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 500)));
        var snap = vanilla(dir).readFresh(SharedRecordStore.Kind.COMPANY, id);
        assertNotNull(snap);
        assertEquals("500.0", snap.fields().get("treasury"));
        assertEquals("hybrid", snap.writer());
        assertFalse(vanilla(dir).create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 1)));
    }

    // pin 2: mismatch writes NOTHING; mutate retries once and lands
    @Test
    void revisionGateAndRetryOnce(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        var h = hybrid(dir);
        var v = vanilla(dir);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 100)));
        var stale = h.readFresh(SharedRecordStore.Kind.COMPANY, id);
        // The other server moves the record first.
        assertEquals(SharedRecordStore.MutateResult.OK, v.mutate(SharedRecordStore.Kind.COMPANY, id, f -> {
            f.put("treasury", "150.0");
            return f;
        }));
        // A write gated on the stale revision is refused and writes nothing.
        try (var lock = h.acquireLock("companies-" + id)) {
            assertNotNull(lock);
            assertFalse(h.tryWrite(SharedRecordStore.Kind.COMPANY, id, stale.revision(), companyFields(id, 999)));
        }
        assertEquals("150.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
        // mutate (read-fresh -> modify -> write) lands on the current revision.
        assertEquals(SharedRecordStore.MutateResult.OK, h.mutate(SharedRecordStore.Kind.COMPANY, id, f -> {
            f.put("treasury", "175.0");
            return f;
        }));
        var now = v.readFresh(SharedRecordStore.Kind.COMPANY, id);
        assertEquals("175.0", now.fields().get("treasury"));
        assertEquals("hybrid", now.writer());
        assertEquals(3, now.revision());
    }

    // pin 2/16: a refusing mutator (insufficient funds) writes nothing
    @Test
    void refusingMutatorWritesNothing(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        var h = hybrid(dir);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 50)));
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED,
                h.mutate(SharedRecordStore.Kind.COMPANY, id, f -> null));
        var snap = h.readFresh(SharedRecordStore.Kind.COMPANY, id);
        assertEquals("50.0", snap.fields().get("treasury"));
        assertEquals(1, snap.revision());
        assertEquals(SharedRecordStore.MutateResult.MISSING,
                h.mutate(SharedRecordStore.Kind.COMPANY, UUID.randomUUID(), f -> f));
    }

    // pin 3: a fresh lock blocks; a stale lock is stolen (J13)
    @Test
    void lockBlockingAndStaleSteal(@TempDir Path dir) throws Exception {
        var h = hybrid(dir);
        var v = vanilla(dir);
        try (var lock = h.acquireLock("companies-x")) {
            assertNotNull(lock);
            assertNull(v.acquireLock("companies-x"));
        }
        // Forge a dead lock 10 minutes old: stealable, and logged.
        Path lockDir = dir.resolve("locks").resolve("companies-y.lock");
        Files.createDirectories(lockDir);
        Files.writeString(lockDir.resolve("stamp"), "hybrid\n" + (System.currentTimeMillis() - 600_000) + "\n",
                StandardCharsets.UTF_8);
        try (var stolen = v.acquireLock("companies-y")) {
            assertNotNull(stolen);
        }
    }

    // pins 4/5: the pair trade commits both records, journal deleted,
    // and tradedToday accumulates across writers toward the one cap
    @Test
    void transactPairCommitsBothRecords(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        var h = hybrid(dir);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 1000)));
        assertTrue(h.create(SharedRecordStore.Kind.LISTING, id, listingFields(id)));
        var v = vanilla(dir);
        assertEquals(SharedRecordStore.MutateResult.OK, v.transactPair(id,
                f -> {
                    f.put("treasury", "1105.0");
                    return f;
                },
                f -> {
                    f.put("traded-today", "");
                    f.put("last-price", "5.25");
                    return f;
                },
                105.0));
        assertTrue(v.journalIds().isEmpty());
        assertEquals("1105.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
        assertEquals("5.25", h.readFresh(SharedRecordStore.Kind.LISTING, id).fields().get("last-price"));
        // An aborting mutator leaves both records untouched.
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED, v.transactPair(id,
                f -> null, f -> f, 0));
        assertEquals("1105.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
    }

    // pin 6: journal roll-forward lands the delta exactly once
    @Test
    void journalRollForwardExactlyOnce(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        var h = hybrid(dir);
        // Listing applied (revision 2), company not (still revision 1).
        Map<String, String> co = companyFields(id, 1000);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, id, co));
        Map<String, String> li = listingFields(id);
        li.put("revision", "2");
        Path liFile = dir.resolve("listings").resolve(id + ".yml");
        Files.createDirectories(liFile.getParent());
        Files.writeString(liFile, SharedRecordStore.serialize(li), StandardCharsets.UTF_8);
        // The journal of the crashed trade.
        Map<String, String> j = new TreeMap<>();
        j.put("company", id.toString());
        j.put("company-revision-after", "2");
        j.put("listing-revision-after", "2");
        j.put("treasury-delta", "105.0");
        j.put("writer", "hybrid");
        Path jFile = dir.resolve("journal").resolve(UUID.randomUUID() + ".yml");
        Files.createDirectories(jFile.getParent());
        Files.writeString(jFile, SharedRecordStore.serialize(j), StandardCharsets.UTF_8);

        int[] first = h.recoverJournals();
        assertEquals(1, first[1]); // rolled forward
        assertEquals("1105.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
        int[] second = h.recoverJournals();
        assertEquals(0, second[1]); // idempotent: no double-apply
        assertEquals("1105.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
    }

    // pin 6: neither-applied journal is discarded; both-applied is deleted
    @Test
    void journalDiscardAndCommitted(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        var h = hybrid(dir);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, id, companyFields(id, 10)));
        assertTrue(h.create(SharedRecordStore.Kind.LISTING, id, listingFields(id)));
        writeJournal(dir, id, 9, 9, 50); // neither applied (records at rev 1)
        int[] r = h.recoverJournals();
        assertEquals(1, r[2]);
        assertEquals("10.0", h.readFresh(SharedRecordStore.Kind.COMPANY, id).fields().get("treasury"));
        writeJournal(dir, id, 1, 1, 50); // both already at the target revisions
        int[] r2 = h.recoverJournals();
        assertEquals(1, r2[0]);
        assertTrue(h.journalIds().isEmpty());
    }

    private void writeJournal(Path dir, UUID companyId, long coAfter, long liAfter, double delta) throws Exception {
        Map<String, String> j = new TreeMap<>();
        j.put("company", companyId.toString());
        j.put("company-revision-after", Long.toString(coAfter));
        j.put("listing-revision-after", Long.toString(liAfter));
        j.put("treasury-delta", Double.toString(delta));
        j.put("writer", "hybrid");
        Path f = dir.resolve("journal").resolve(UUID.randomUUID() + ".yml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, SharedRecordStore.serialize(j), StandardCharsets.UTF_8);
    }

    // pin 7: two runners, one claim; DONE terminal; stale claim stolen
    @Test
    void closeClaimSingleWinner(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        long now = System.currentTimeMillis();
        assertEquals(SharedRecordStore.ClaimResult.CLAIMED, h.claimClose("2026-11-30", now, 15));
        assertEquals(SharedRecordStore.ClaimResult.CLAIMED_BY_OTHER, v.claimClose("2026-11-30", now, 15));
        assertEquals(SharedRecordStore.ClaimResult.ALREADY_MINE, h.claimClose("2026-11-30", now, 15));
        assertFalse(v.completeClose("2026-11-30", "nope")); // not the owner
        assertTrue(h.completeClose("2026-11-30", "listings=3"));
        assertEquals("DONE", v.closeState("2026-11-30"));
        assertEquals(SharedRecordStore.ClaimResult.DONE, v.claimClose("2026-11-30", now + 3_600_000, 15));
        // A claim abandoned past the grace is stolen by the standby.
        assertEquals(SharedRecordStore.ClaimResult.CLAIMED, h.claimClose("2026-12-01", now, 15));
        assertEquals(SharedRecordStore.ClaimResult.STOLEN,
                v.claimClose("2026-12-01", now + 16 * 60_000L, 15));
    }

    // pin 9: payout intents - pay once; an undrained intent waits
    @Test
    void payoutIntentLifecycle(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        Map<String, String> intent = new TreeMap<>();
        intent.put("kind", "citizen-dividend");
        intent.put("target", UUID.randomUUID().toString());
        intent.put("amount", "42.5");
        UUID id = h.writePayoutIntent("vanilla", intent);
        assertNotNull(id);
        assertEquals(1, v.payoutIntentIds("vanilla").size());
        assertEquals(0, h.payoutIntentIds("hybrid").size());
        // Not drained (NPCs absent on vanilla): the intent stays put.
        assertEquals(1, v.payoutIntentIds("vanilla").size());
        assertEquals("42.5", v.readPayoutIntent("vanilla", id).get("amount"));
        // Drain = pay + delete; a second drain finds nothing (no double-pay).
        assertTrue(v.deletePayoutIntent("vanilla", id));
        assertFalse(v.deletePayoutIntent("vanilla", id));
        assertTrue(v.payoutIntentIds("vanilla").isEmpty());
    }

    private Map<String, String> dividendIntent() {
        Map<String, String> intent = new TreeMap<>();
        intent.put("kind", "citizen-dividend");
        intent.put("target", UUID.randomUUID().toString());
        intent.put("amount", "40");
        return intent;
    }

    // tail pin (S2): the claim journals the obligation and the
    // intent delete commits - after a claim, the payment lives
    // ONLY in the claim; a release restores the intent under its
    // original UUID with the claim-only fields stripped.
    @Test
    void payoutClaimCommitsAndReleases(@TempDir Path dir) {
        var v = vanilla(dir);
        UUID id = v.writePayoutIntent("vanilla", dividendIntent());
        Map<String, String> claim = new TreeMap<>(v.readPayoutIntent("vanilla", id));
        claim.put("balance-before", "100");
        assertTrue(v.claimPayoutIntent("vanilla", id, claim));
        // Committed: inbox empty, claim carries payload + balance read.
        assertTrue(v.payoutIntentIds("vanilla").isEmpty());
        assertEquals(1, v.payoutClaimIds("vanilla").size());
        Map<String, String> held = v.readPayoutClaim("vanilla", id);
        assertEquals("40", held.get("amount"));
        assertEquals("100", held.get("balance-before"));
        assertEquals("vanilla", held.get("claimed-by"));
        // A second drain cannot claim what a crashed one owns.
        assertFalse(v.claimPayoutIntent("vanilla", id, claim));
        // Failed payment: release restores the intent, same UUID,
        // claim-only fields gone.
        assertTrue(v.releasePayoutClaim("vanilla", id));
        assertTrue(v.payoutClaimIds("vanilla").isEmpty());
        Map<String, String> restored = v.readPayoutIntent("vanilla", id);
        assertNotNull(restored);
        assertEquals("40", restored.get("amount"));
        assertNull(restored.get("balance-before"));
        assertNull(restored.get("claimed-by"));
        // Claiming the restored intent and settling clears everything.
        assertTrue(v.claimPayoutIntent("vanilla", id, claim));
        assertTrue(v.deletePayoutClaim("vanilla", id));
        assertTrue(v.payoutClaimIds("vanilla").isEmpty());
        assertTrue(v.payoutIntentIds("vanilla").isEmpty());
    }

    // tail pin (S2): crash AFTER the commit but BEFORE the pay -
    // recovery pays exactly once (the drain sequence, driven at
    // store level with a fake purse, as the manager drives it).
    @Test
    void crashBeforePayRecoveryPaysExactlyOnce(@TempDir Path dir) {
        var v = vanilla(dir);
        UUID id = v.writePayoutIntent("vanilla", dividendIntent());
        double[] purse = {100};
        Map<String, String> claim = new TreeMap<>(v.readPayoutIntent("vanilla", id));
        claim.put("balance-before", Double.toString(purse[0]));
        assertTrue(v.claimPayoutIntent("vanilla", id, claim));
        // CRASH: no pay, no claim-clear. Recovery runs the verdict:
        assertEquals(1, v.payoutClaimIds("vanilla").size());
        assertEquals(com.argutus.companies.logic.CrossServerMath.PayoutClaimVerdict.PAY_NOW,
                com.argutus.companies.logic.CrossServerMath.payoutClaimVerdict(
                        v.readPayoutIntent("vanilla", id) != null, 100, 40, purse[0]));
        purse[0] += 40; // the recovery pay lands
        assertTrue(v.deletePayoutClaim("vanilla", id));
        // A second recovery finds nothing to pay again.
        assertTrue(v.payoutClaimIds("vanilla").isEmpty());
        assertEquals(140, purse[0], 1e-9);
    }

    // tail pin (S2): crash AFTER the pay but BEFORE the claim-clear -
    // the balance proves the pay landed; recovery settles the
    // claim and pays NOTHING a second time.
    @Test
    void crashAfterPayRecoveryDoesNotRepay(@TempDir Path dir) {
        var v = vanilla(dir);
        UUID id = v.writePayoutIntent("vanilla", dividendIntent());
        double[] purse = {100};
        Map<String, String> claim = new TreeMap<>(v.readPayoutIntent("vanilla", id));
        claim.put("balance-before", Double.toString(purse[0]));
        assertTrue(v.claimPayoutIntent("vanilla", id, claim));
        purse[0] += 40; // the pay lands...
        // CRASH: ...but the claim-clear never runs. Recovery:
        assertEquals(com.argutus.companies.logic.CrossServerMath.PayoutClaimVerdict.ALREADY_PAID,
                com.argutus.companies.logic.CrossServerMath.payoutClaimVerdict(
                        v.readPayoutIntent("vanilla", id) != null, 100, 40, purse[0]));
        assertTrue(v.deletePayoutClaim("vanilla", id));
        assertEquals(140, purse[0], 1e-9); // paid once, never twice
    }

    // tail pin (S2): crash BETWEEN the claim journal and the
    // delete-commit leaves claim + intent side by side - the claim
    // is stale (the pay was never attempted), recovery drops it,
    // and the intent then drains normally, paying once.
    @Test
    void staleClaimLeavesTheIntentDrainable(@TempDir Path dir) {
        var v = vanilla(dir);
        UUID id = v.writePayoutIntent("vanilla", dividendIntent());
        Map<String, String> claim = new TreeMap<>(v.readPayoutIntent("vanilla", id));
        claim.put("balance-before", "100");
        assertTrue(v.claimPayoutIntent("vanilla", id, claim));
        // Rebuild the mid-claim crash state: the intent file is
        // (again) present next to the claim.
        assertTrue(v.writePayoutIntent("vanilla", id, dividendIntent()));
        assertEquals(com.argutus.companies.logic.CrossServerMath.PayoutClaimVerdict.STALE_CLAIM,
                com.argutus.companies.logic.CrossServerMath.payoutClaimVerdict(
                        v.readPayoutIntent("vanilla", id) != null, 100, 40, 100));
        assertTrue(v.deletePayoutClaim("vanilla", id));
        // The intent drains through the plain path, exactly once.
        assertEquals(1, v.payoutIntentIds("vanilla").size());
        assertTrue(v.deletePayoutIntent("vanilla", id));
        assertTrue(v.payoutIntentIds("vanilla").isEmpty());
    }

    // pin 10: structural intent changes NO record; a gone company is a no-op
    @Test
    void structuralIntentRoundTrip(@TempDir Path dir) {
        UUID companyId = UUID.randomUUID();
        var h = hybrid(dir);
        assertTrue(h.create(SharedRecordStore.Kind.COMPANY, companyId, companyFields(companyId, 77)));
        Map<String, String> intent = new TreeMap<>();
        intent.put("act", "disband");
        intent.put("company", companyId.toString());
        UUID id = vanilla(dir).writeStructuralIntent(intent);
        assertNotNull(id);
        assertEquals(1, h.structuralIntentIds().size());
        assertEquals("vanilla", h.readStructuralIntent(id).get("filed-by"));
        // Filing changed no record.
        assertEquals("77.0", h.readFresh(SharedRecordStore.Kind.COMPANY, companyId).fields().get("treasury"));
        assertTrue(h.deleteStructuralIntent(id));
        assertTrue(h.structuralIntentIds().isEmpty());
    }

    // pin 17 / J12: degraded mode refuses and writes NO local fallback
    @Test
    void degradedModeRefusesWithoutFallback(@TempDir Path dir) {
        Path missing = dir.resolve("not-mounted");
        var store = new SharedRecordStore(missing, "hybrid", 30, LOG);
        assertFalse(store.available());
        assertEquals(SharedRecordStore.MutateResult.UNAVAILABLE,
                store.mutate(SharedRecordStore.Kind.COMPANY, UUID.randomUUID(), f -> f));
        assertFalse(store.create(SharedRecordStore.Kind.COMPANY, UUID.randomUUID(), Map.of()));
        assertNull(store.readFresh(SharedRecordStore.Kind.COMPANY, UUID.randomUUID()));
        assertFalse(Files.exists(missing)); // nothing was created - no forked book
    }

    // 20.10: a corrupt record is quarantined and reads as absent
    @Test
    void corruptRecordQuarantined(@TempDir Path dir) throws Exception {
        UUID id = UUID.randomUUID();
        Path f = dir.resolve("companies").resolve(id + ".yml");
        Files.createDirectories(f.getParent());
        Files.writeString(f, "this is not a record\n", StandardCharsets.UTF_8);
        var h = hybrid(dir);
        assertNull(h.readFresh(SharedRecordStore.Kind.COMPANY, id));
        assertFalse(Files.exists(f));
        try (var s = Files.list(f.getParent())) {
            assertTrue(s.anyMatch(p -> p.getFileName().toString().contains(".corrupt-")));
        }
    }
}
