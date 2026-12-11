package com.argutus.companies.logic;

import com.argutus.companies.model.Contract;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * SPEC section 22.2 (1.3.19): the ContractRecord shard codec
 * round-trips every field the peer server needs to render and
 * settle the contract - per state, including the origin-server
 * tag and the delivery stamp.
 */
class ContractCodecTest {

    private Contract base(Contract.Kind kind) {
        Contract ct = new Contract(UUID.randomUUID(), Contract.PosterType.FACTION,
                UUID.randomUUID(), "The Imperium", "monarchy", kind,
                kind == Contract.Kind.DELIVERY ? "WHITE_WOOL" : "",
                kind == Contract.Kind.DELIVERY ? 64 : 0,
                "Haul it, carefully: north gate", 1250.5, true, 111_000L, 222_000L);
        ct.setRevision(3);
        ct.setWriter("hybrid");
        return ct;
    }

    private void assertRoundTrip(Contract ct) {
        Map<String, String> fields = RecordCodec.encodeContract(ct);
        Contract back = RecordCodec.decodeContract(fields);
        assertEquals(ct.id(), back.id());
        assertEquals(ct.posterType(), back.posterType());
        assertEquals(ct.posterId(), back.posterId());
        assertEquals(ct.posterName(), back.posterName());
        assertEquals(ct.posterGov(), back.posterGov());
        assertEquals(ct.kind(), back.kind());
        assertEquals(ct.item(), back.item());
        assertEquals(ct.amount(), back.amount());
        assertEquals(ct.delivered(), back.delivered());
        assertEquals(ct.description(), back.description());
        assertEquals(ct.reward(), back.reward());
        assertEquals(ct.state(), back.state());
        assertEquals(ct.acceptorCompany(), back.acceptorCompany());
        assertEquals(ct.acceptorPlayer(), back.acceptorPlayer());
        assertEquals(ct.openToIndividuals(), back.openToIndividuals());
        assertEquals(ct.createdAt(), back.createdAt());
        assertEquals(ct.expiresAt(), back.expiresAt());
        assertEquals(ct.acceptedAt(), back.acceptedAt());
        assertEquals(ct.completionRequested(), back.completionRequested());
        assertEquals(ct.giftDeclared(), back.giftDeclared());
        assertEquals(ct.originTown(), back.originTown());
        assertEquals(ct.deliveryPoint(), back.deliveryPoint());
        assertEquals(ct.originServer(), back.originServer());
        assertEquals(ct.revision(), back.revision());
        assertEquals(ct.writer(), back.writer());
        assertEquals(ct.taxLots(), back.taxLots());
    }

    @Test
    void openDeliveryRoundTrips() {
        Contract ct = base(Contract.Kind.DELIVERY);
        ct.setOriginServer("hybrid");
        ct.stampDelivery("Capital", "world;10;64;-30");
        assertRoundTrip(ct);
    }

    @Test
    void acceptedCompanyRoundTrips() {
        Contract ct = base(Contract.Kind.DELIVERY);
        ct.setState(Contract.State.ACCEPTED);
        ct.setAcceptorCompany(UUID.randomUUID());
        ct.setAcceptedAt(150_000L);
        ct.setDelivered(17);
        ct.setOriginServer("vanilla");
        assertRoundTrip(ct);
    }

    @Test
    void acceptedIndividualServiceRoundTrips() {
        Contract ct = base(Contract.Kind.SERVICE);
        ct.setState(Contract.State.ACCEPTED);
        ct.setAcceptorPlayer(UUID.randomUUID());
        ct.setAcceptedAt(150_000L);
        ct.setCompletionRequested(true);
        assertRoundTrip(ct);
    }

    @Test
    void giftDeclaredRoundTrips() {
        Contract ct = base(Contract.Kind.DELIVERY);
        ct.setState(Contract.State.ACCEPTED);
        ct.setAcceptorCompany(UUID.randomUUID());
        ct.setGiftDeclared(true);
        ct.setOriginServer("hybrid");
        assertRoundTrip(ct);
    }

    @Test
    void terminalStatesRoundTrip() {
        for (Contract.State s : new Contract.State[]{
                Contract.State.COMPLETED, Contract.State.EXPIRED, Contract.State.CANCELLED}) {
            Contract ct = base(Contract.Kind.DELIVERY);
            ct.setState(s);
            ct.setDelivered(64);
            ct.setOriginServer("vanilla");
            assertRoundTrip(ct);
        }
    }

    @Test
    void playerPosterWithoutGovRoundTrips() {
        Contract ct = new Contract(UUID.randomUUID(), Contract.PosterType.PLAYER,
                UUID.randomUUID(), "Steve", null, Contract.Kind.SERVICE, "", 0,
                "Guard the gate", 75.0, false, 5L, 6L);
        ct.setRevision(1);
        ct.setWriter("vanilla");
        assertRoundTrip(ct);
        assertNull(RecordCodec.decodeContract(RecordCodec.encodeContract(ct)).posterGov());
        assertNull(RecordCodec.decodeContract(RecordCodec.encodeContract(ct)).originServer());
    }

    /** Section 24 (1.3.22): deposit tax lots ride the shard, wilderness lot included. */
    @Test
    void taxLotsRoundTrip() {
        Contract ct = base(Contract.Kind.DELIVERY);
        ct.setState(Contract.State.ACCEPTED);
        ct.setAcceptorCompany(UUID.randomUUID());
        ct.setDelivered(64);
        ct.addTaxLot(UUID.randomUUID(), "fascist", 40);
        ct.addTaxLot(null, null, 24);
        ct.setOriginServer("vanilla");
        assertRoundTrip(ct);
    }

    /** Section 24: a pre-1.3.22 shard without tax-lots loads with no lots (legacy share). */
    @Test
    void oldShardWithoutTaxLotsLoads() {
        Contract ct = base(Contract.Kind.DELIVERY);
        ct.setDelivered(30);
        Map<String, String> fields = RecordCodec.encodeContract(ct);
        fields.remove("tax-lots");
        Contract back = RecordCodec.decodeContract(fields);
        assertEquals(30, back.delivered());
        assertEquals(java.util.List.of(), back.taxLots());
    }

    /** A shard naming an item this server cannot resolve still decodes (the restore path). */
    @Test
    void unresolvableItemStillDecodes() {
        Contract ct = Contract.restore(UUID.randomUUID(), Contract.PosterType.PLAYER,
                UUID.randomUUID(), "Modder", null, Contract.Kind.DELIVERY, "create:brass_ingot",
                12, "Modded haul", 40.0, true, 1L, 2L);
        ct.setRevision(1);
        ct.setWriter("hybrid");
        ct.setOriginServer("hybrid");
        assertRoundTrip(ct);
    }
}
