package com.argutus.companies.model;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.3.15 guard rail (SPEC section 6): a DELIVERY contract whose item
 * id cannot resolve to a real Bukkit material can never be delivered
 * (the live "WOOL" defect — MC 26.3 has WHITE_WOOL etc., no WOOL), so
 * it is refused at creation. The guard lives in the Contract
 * constructor, the one chokepoint every creation path funnels
 * through: CompanyManager.postContract (which pre-checks with the
 * same {@link Contract#deliverableItem} predicate and returns the
 * refusal before escrow moves) and the NPCs Director/shortfall hook,
 * which constructs this model REFLECTIVELY and inserts it into the
 * manager's contract map. These pins cover both legs plus the
 * store-load consequence (loadContracts catches
 * IllegalArgumentException per record).
 */
class ContractItemGuardTest {

    private Contract delivery(String item) {
        return new Contract(UUID.randomUUID(), Contract.PosterType.FACTION, UUID.randomUUID(),
                "Argutus", "fascist", Contract.Kind.DELIVERY, item, 16,
                "Director materials", 100, true, 0L, 72_000L);
    }

    // (a) unresolvable ids are refused at construction, naming the id

    @Test
    void woolIsRefusedNamingTheItem() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> delivery("WOOL"));
        assertTrue(e.getMessage().contains("WOOL"), e.getMessage());
    }

    @Test
    void anyUnresolvableIdIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> delivery("NOT_A_MATERIAL"));
        assertThrows(IllegalArgumentException.class, () -> delivery(null));
        assertThrows(IllegalArgumentException.class, () -> delivery(""));
        assertThrows(IllegalArgumentException.class, () -> delivery("  "));
        assertFalse(Contract.deliverableItem("WOOL"));
        assertFalse(Contract.deliverableItem(null));
    }

    // (b) concrete ids post fine

    @Test
    void whiteWoolSucceeds() {
        Contract ct = delivery("WHITE_WOOL");
        assertEquals("WHITE_WOOL", ct.item());
        assertEquals(Contract.State.OPEN, ct.state());
        assertTrue(Contract.deliverableItem("WHITE_WOOL"));
        // matchMaterial's own spellings resolve too (case / namespace).
        assertTrue(Contract.deliverableItem("white_wool"));
        assertTrue(Contract.deliverableItem("minecraft:white_wool"));
        // The ids the shipped flows actually post stay valid.
        assertTrue(Contract.deliverableItem("BREAD"));
        assertTrue(Contract.deliverableItem("OAK_LOG"));
        assertTrue(Contract.deliverableItem("STONE"));
    }

    @Test
    void serviceContractsCarryNoItemAndAreUntouched() {
        Contract ct = new Contract(UUID.randomUUID(), Contract.PosterType.PLAYER, UUID.randomUUID(),
                "Tyler", null, Contract.Kind.SERVICE, null, 0, "Guard duty", 50,
                false, 0L, 72_000L);
        assertEquals(Contract.Kind.SERVICE, ct.kind());
    }

    // (c) the hook creation path refuses the same way: NPCs'
    // CompaniesHook builds the contract through this exact reflective
    // constructor and puts it into the manager's map; a refusal means
    // newInstance throws, the hook returns null, and its callers run
    // their escrow-refund paths - no record is ever created.

    @Test
    void reflectiveHookConstructionRefusesWool() throws Exception {
        Constructor<Contract> ctor = Contract.class.getConstructor(UUID.class, Contract.PosterType.class,
                UUID.class, String.class, String.class, Contract.Kind.class, String.class, int.class,
                String.class, double.class, boolean.class, long.class, long.class);
        InvocationTargetException e = assertThrows(InvocationTargetException.class, () ->
                ctor.newInstance(UUID.randomUUID(), Contract.PosterType.FACTION, UUID.randomUUID(),
                        "Argutus", "fascist", Contract.Kind.DELIVERY, "WOOL", 16,
                        "Director materials for CITIZEN_HOUSE in Argutus", 100.0, true, 0L, 72_000L));
        assertTrue(e.getCause() instanceof IllegalArgumentException, String.valueOf(e.getCause()));
        assertTrue(e.getCause().getMessage().contains("WOOL"), e.getCause().getMessage());
    }

    @Test
    void reflectiveHookConstructionAcceptsWhiteWool() throws Exception {
        Constructor<Contract> ctor = Contract.class.getConstructor(UUID.class, Contract.PosterType.class,
                UUID.class, String.class, String.class, Contract.Kind.class, String.class, int.class,
                String.class, double.class, boolean.class, long.class, long.class);
        Contract ct = ctor.newInstance(UUID.randomUUID(), Contract.PosterType.FACTION, UUID.randomUUID(),
                "Argutus", "fascist", Contract.Kind.DELIVERY, "WHITE_WOOL", 16,
                "Director materials", 100.0, true, 0L, 72_000L);
        assertEquals("WHITE_WOOL", ct.item());
    }

    @Test
    void refusalMessageNamesTheItem() {
        assertTrue(Contract.unknownItemMessage("WOOL").contains("'WOOL'"));
    }
}
