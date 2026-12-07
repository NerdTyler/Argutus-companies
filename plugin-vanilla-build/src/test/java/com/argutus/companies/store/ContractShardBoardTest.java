package com.argutus.companies.store;

import com.argutus.companies.logic.ContractMath;
import com.argutus.companies.logic.RecordCodec;
import com.argutus.companies.model.Contract;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 22 (1.3.19) against a temp directory standing in
 * for the bind mount: two SharedRecordStore instances on one
 * directory ARE the two servers (hybrid + vanilla), running the
 * same claim composition CompanyManager runs - fresh decode, the
 * ContractMath gate, absorb the intended state, encode.
 */
class ContractShardBoardTest {

    private static final Logger LOG = Logger.getLogger("test");
    private static final SharedRecordStore.Kind CONTRACT = SharedRecordStore.Kind.CONTRACT;

    private SharedRecordStore hybrid(Path dir) {
        return new SharedRecordStore(dir, "hybrid", 30, LOG);
    }

    private SharedRecordStore vanilla(Path dir) {
        return new SharedRecordStore(dir, "vanilla", 30, LOG);
    }

    private Contract posting(UUID id, String item, int amount, double reward) {
        Contract ct = new Contract(id, Contract.PosterType.PLAYER, UUID.randomUUID(),
                "Poster", null, Contract.Kind.DELIVERY, item, amount, "Haul it",
                reward, true, 1_000L, 999_000L);
        return ct;
    }

    /** The manager's claim composition (22.3), verbatim in miniature. */
    private SharedRecordStore.MutateResult claim(SharedRecordStore store, Contract local,
                                                 Contract.State target) {
        return store.mutate(CONTRACT, local.id(), fields -> {
            Contract fresh = RecordCodec.decodeContract(fields);
            if (!ContractMath.transitionClaimable(fresh.state(), target)) {
                return null;
            }
            int freshDelivered = fresh.delivered();
            fresh.absorbFrom(local);
            fresh.setDelivered(Math.max(freshDelivered, local.delivered()));
            return RecordCodec.encodeContract(fresh);
        });
    }

    private Contract read(SharedRecordStore store, UUID id) {
        var snap = store.readFresh(CONTRACT, id);
        return snap == null ? null : RecordCodec.decodeContract(snap.fields());
    }

    @Test
    void shardRoundTripPerState(@TempDir Path dir) {
        var h = hybrid(dir);
        for (Contract.State state : Contract.State.values()) {
            Contract ct = posting(UUID.randomUUID(), "WHITE_WOOL", 10, 100.0);
            ct.setState(state);
            ct.setOriginServer("hybrid");
            ct.stampDelivery("Capital", "world;1;2;3");
            assertTrue(h.create(CONTRACT, ct.id(), RecordCodec.encodeContract(ct)));
            Contract back = read(vanilla(dir), ct.id());
            assertNotNull(back);
            assertEquals(state, back.state());
            assertEquals("hybrid", back.originServer());
            assertEquals("Capital", back.originTown());
            assertEquals("world;1;2;3", back.deliveryPoint());
            assertEquals(100.0, back.reward());
        }
        assertEquals(Contract.State.values().length, h.recordIds(CONTRACT).size());
    }

    @Test
    void migrationMergesTwoBoardsShardWinsCollision(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        UUID shared1 = UUID.randomUUID();
        UUID shared2 = UUID.randomUUID();
        UUID onlyHybrid = UUID.randomUUID();
        UUID onlyVanilla = UUID.randomUUID();

        // Hybrid's local board: the shared pair (in its versions) + its own.
        Contract hShared2 = posting(shared2, "STONE", 5, 50.0);
        hShared2.setDelivered(2);
        List<Contract> hybridLocal = List.of(
                posting(shared1, "WHITE_WOOL", 10, 100.0), hShared2, posting(onlyHybrid, "DIRT", 3, 10.0));
        // Vanilla's local board: the same pair (its own, older copies) + its own.
        List<Contract> vanillaLocal = List.of(
                posting(shared1, "WHITE_WOOL", 10, 100.0), posting(shared2, "STONE", 5, 50.0),
                posting(onlyVanilla, "SAND", 7, 20.0));

        var r1 = ContractMigration.migrate(h, hybridLocal, LOG);
        assertEquals(3, r1.created());
        assertEquals(0, r1.collisions());
        assertEquals(0, r1.failed());

        var r2 = ContractMigration.migrate(v, vanillaLocal, LOG);
        assertEquals(1, r2.created());
        assertEquals(2, r2.collisions());
        assertEquals(0, r2.failed());

        assertEquals(4, h.recordIds(CONTRACT).size());
        // The shard (hybrid's, installed first) wins the collision:
        // its delivered count stands, vanilla's copy was dropped.
        assertEquals(2, read(v, shared2).delivered());
        // Origin stamps: the migrating server owns unset records;
        // the collided record keeps the first installer's stamp.
        assertEquals("hybrid", read(v, onlyHybrid).originServer());
        assertEquals("vanilla", read(h, onlyVanilla).originServer());
        assertEquals("hybrid", read(v, shared2).originServer());
    }

    @Test
    void acceptanceContentionExactlyOneWinner(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        UUID id = UUID.randomUUID();
        Contract posted = posting(id, "WHITE_WOOL", 10, 100.0);
        posted.setOriginServer("hybrid");
        assertTrue(h.create(CONTRACT, id, RecordCodec.encodeContract(posted)));

        // Both servers read the OPEN record and accept for different companies.
        Contract hCopy = read(h, id);
        Contract vCopy = read(v, id);
        UUID hCompany = UUID.randomUUID();
        UUID vCompany = UUID.randomUUID();
        hCopy.setAcceptorCompany(hCompany);
        hCopy.setState(Contract.State.ACCEPTED);
        hCopy.setAcceptedAt(5_000L);
        vCopy.setAcceptorCompany(vCompany);
        vCopy.setState(Contract.State.ACCEPTED);
        vCopy.setAcceptedAt(6_000L);

        assertEquals(SharedRecordStore.MutateResult.OK, claim(v, vCopy, Contract.State.ACCEPTED));
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED,
                claim(h, hCopy, Contract.State.ACCEPTED));

        Contract settled = read(h, id);
        assertEquals(Contract.State.ACCEPTED, settled.state());
        assertEquals(vCompany, settled.acceptorCompany()); // the winner's stamp, exactly one
        assertEquals(6_000L, settled.acceptedAt());
    }

    @Test
    void completionClaimFromNonOriginServer(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        UUID id = UUID.randomUUID();
        Contract posted = posting(id, "WHITE_WOOL", 10, 100.0);
        posted.setOriginServer("hybrid"); // posted on hybrid...
        assertTrue(h.create(CONTRACT, id, RecordCodec.encodeContract(posted)));
        Contract accepted = read(h, id);
        accepted.setAcceptorCompany(UUID.randomUUID());
        accepted.setState(Contract.State.ACCEPTED);
        assertEquals(SharedRecordStore.MutateResult.OK, claim(h, accepted, Contract.State.ACCEPTED));

        // ...accepted there, completed from VANILLA: the claim lands
        // the same, because the record - not the server - is the book.
        Contract vCopy = read(v, id);
        vCopy.setState(Contract.State.COMPLETED);
        assertEquals(SharedRecordStore.MutateResult.OK, claim(v, vCopy, Contract.State.COMPLETED));
        assertEquals(Contract.State.COMPLETED, read(h, id).state());
        // And hybrid can no longer expire what vanilla settled.
        Contract hCopy = read(h, id);
        hCopy.setState(Contract.State.EXPIRED);
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED,
                claim(h, hCopy, Contract.State.EXPIRED));
    }

    @Test
    void expirySettlesExactlyOnce(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        UUID id = UUID.randomUUID();
        assertTrue(h.create(CONTRACT, id, RecordCodec.encodeContract(posting(id, "DIRT", 1, 5.0))));

        Contract hCopy = read(h, id);
        hCopy.setState(Contract.State.EXPIRED);
        Contract vCopy = read(v, id);
        vCopy.setState(Contract.State.EXPIRED);
        assertEquals(SharedRecordStore.MutateResult.OK, claim(h, hCopy, Contract.State.EXPIRED));
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED,
                claim(v, vCopy, Contract.State.EXPIRED));
        // A late cancel after expiry is refused too: settled is settled.
        Contract late = read(v, id);
        late.setState(Contract.State.CANCELLED);
        assertEquals(SharedRecordStore.MutateResult.CONFLICT_REFUSED,
                claim(v, late, Contract.State.CANCELLED));
        assertEquals(Contract.State.EXPIRED, read(h, id).state());
    }

    /** The applyDelivery merge (22.3): two haulers, one tally, one crossing write. */
    private int deliver(SharedRecordStore store, UUID id, int give, AtomicBoolean crossed) {
        AtomicBoolean won = new AtomicBoolean(false);
        var result = store.mutate(CONTRACT, id, fields -> {
            crossed.set(false);
            Contract fresh = RecordCodec.decodeContract(fields);
            if (fresh.state() != Contract.State.ACCEPTED) {
                return null;
            }
            int add = ContractMath.mergedDelivered(fresh.delivered(), give, fresh.amount())
                    - fresh.delivered();
            if (add <= 0) {
                return null;
            }
            fresh.setDelivered(fresh.delivered() + add);
            if (fresh.delivered() >= fresh.amount()) {
                fresh.setState(Contract.State.COMPLETED);
                crossed.set(true);
            }
            won.set(true);
            return RecordCodec.encodeContract(fresh);
        });
        return result == SharedRecordStore.MutateResult.OK && won.get()
                ? Math.min(give, Integer.MAX_VALUE) : 0;
    }

    @Test
    void deliveriesMergeAcrossServersAndCrossOnce(@TempDir Path dir) {
        var h = hybrid(dir);
        var v = vanilla(dir);
        UUID id = UUID.randomUUID();
        assertTrue(h.create(CONTRACT, id, RecordCodec.encodeContract(posting(id, "WHITE_WOOL", 10, 100.0))));
        Contract accepted = read(h, id);
        accepted.setAcceptorCompany(UUID.randomUUID());
        accepted.setState(Contract.State.ACCEPTED);
        assertEquals(SharedRecordStore.MutateResult.OK, claim(h, accepted, Contract.State.ACCEPTED));

        AtomicBoolean hCrossed = new AtomicBoolean(false);
        AtomicBoolean vCrossed = new AtomicBoolean(false);
        deliver(h, id, 4, hCrossed);
        assertEquals(4, read(v, id).delivered()); // vanilla sees hybrid's tally fresh
        deliver(v, id, 4, vCrossed);
        assertEquals(8, read(h, id).delivered());
        assertTrue(!hCrossed.get() && !vCrossed.get());
        deliver(v, id, 5, vCrossed); // only 2 fit the quota; this write crosses it
        Contract done = read(h, id);
        assertEquals(10, done.delivered());
        assertEquals(Contract.State.COMPLETED, done.state());
        assertTrue(vCrossed.get()); // exactly the crossing write flips - and pays
        // A further delivery against the settled record is refused.
        AtomicBoolean late = new AtomicBoolean(false);
        assertEquals(0, deliver(h, id, 1, late));
    }
}
