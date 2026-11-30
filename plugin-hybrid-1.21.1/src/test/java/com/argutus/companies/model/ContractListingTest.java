package com.argutus.companies.model;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Contract listing origin/destination lines (SPEC section 6, 1.3.4):
 * one source of truth feeding the GUI lore and the text board, so a
 * hauler reads the same origin and destination on both surfaces
 * before accepting. Unstamped contracts (Companies' own post flows)
 * name no chest and no town — the lines say so by their absence.
 */
class ContractListingTest {

    private Contract contract() {
        return new Contract(UUID.randomUUID(), Contract.PosterType.FACTION, UUID.randomUUID(),
                "Argutus", "fascist", Contract.Kind.DELIVERY, "OAK_LOG", 64,
                "Director materials for CITIZEN_HOUSE in Argutus", 147.2, true, 0L, 72_000L);
    }

    @Test
    void unstampedContractNamesPosterOnlyAndNoChest() {
        Contract ct = contract();
        assertEquals("Argutus", ct.originLine());
        assertNull(ct.deliveryLine());
        assertNull(ct.pointParts());
    }

    @Test
    void stampedContractNamesTownFactionAndChest() {
        Contract ct = contract();
        ct.stampDelivery("Capital", "world;-27;84;-67");
        assertEquals("Capital · Argutus", ct.originLine());
        assertEquals("Capital chest · world -27, 84, -67", ct.deliveryLine());
        assertEquals("world", ct.pointParts()[0]);
        assertEquals("-27", ct.pointParts()[1]);
    }

    @Test
    void malformedPointReadsAsNoChest() {
        Contract ct = contract();
        ct.stampDelivery("Capital", "not-a-point");
        assertNull(ct.deliveryLine());
        assertNull(ct.pointParts());
        ct.setDeliveryPoint("world;x;y;z");
        assertNull(ct.deliveryLine());
    }
}
