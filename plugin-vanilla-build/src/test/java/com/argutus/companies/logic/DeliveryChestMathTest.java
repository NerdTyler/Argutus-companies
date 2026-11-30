package com.argutus.companies.logic;

import com.argutus.companies.logic.DeliveryChestMath.Decision;
import org.bukkit.event.inventory.InventoryAction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Deposit-only delivery chests (SPEC section 6, 1.3.4): the guard's
 * click classification and capacity math. The rule being pinned: the
 * hauler's permission carries the contract's item only, into the one
 * designated chest, and nothing — theirs or the town's — comes out.
 */
class DeliveryChestMathTest {

    // ---------- classification: deposits of the contract item ----------

    @Test
    void placingTheContractItemCredits() {
        assertEquals(Decision.CREDIT_CURSOR,
                DeliveryChestMath.classify(InventoryAction.PLACE_ALL, true, true, false));
        assertEquals(Decision.CREDIT_CURSOR,
                DeliveryChestMath.classify(InventoryAction.PLACE_SOME, true, true, false));
        assertEquals(Decision.CREDIT_CURSOR,
                DeliveryChestMath.classify(InventoryAction.PLACE_ONE, true, true, false));
    }

    @Test
    void shiftClickingTheContractItemInCredits() {
        assertEquals(Decision.CREDIT_STACK,
                DeliveryChestMath.classify(InventoryAction.MOVE_TO_OTHER_INVENTORY, false, false, true));
    }

    // ---------- classification: the junk rule ----------

    @Test
    void placingAnyOtherItemIsBlocked() {
        assertEquals(Decision.BLOCK,
                DeliveryChestMath.classify(InventoryAction.PLACE_ALL, true, false, false));
        assertEquals(Decision.BLOCK,
                DeliveryChestMath.classify(InventoryAction.PLACE_ONE, true, false, true));
    }

    @Test
    void shiftClickingJunkInIsBlocked() {
        assertEquals(Decision.BLOCK,
                DeliveryChestMath.classify(InventoryAction.MOVE_TO_OTHER_INVENTORY, false, false, false));
    }

    // ---------- classification: nothing comes back out ----------

    @Test
    void withdrawalsFromTheChestAreBlocked() {
        for (InventoryAction action : new InventoryAction[]{
                InventoryAction.PICKUP_ALL, InventoryAction.PICKUP_HALF,
                InventoryAction.PICKUP_ONE, InventoryAction.PICKUP_SOME,
                InventoryAction.SWAP_WITH_CURSOR, InventoryAction.HOTBAR_SWAP,
                InventoryAction.HOTBAR_MOVE_AND_READD, InventoryAction.MOVE_TO_OTHER_INVENTORY,
                InventoryAction.DROP_ONE_SLOT, InventoryAction.DROP_ALL_SLOT,
                InventoryAction.CLONE_STACK, InventoryAction.NOTHING, InventoryAction.UNKNOWN}) {
            assertEquals(Decision.BLOCK, DeliveryChestMath.classify(action, true, true, true),
                    "withdrawal-shaped action leaked: " + action);
        }
    }

    @Test
    void collectToCursorIsBlockedFromEitherSide() {
        // A double-click in the hauler's own inventory still sweeps
        // matching stacks out of the open chest.
        assertEquals(Decision.BLOCK,
                DeliveryChestMath.classify(InventoryAction.COLLECT_TO_CURSOR, false, false, true));
        assertEquals(Decision.BLOCK,
                DeliveryChestMath.classify(InventoryAction.COLLECT_TO_CURSOR, true, true, true));
    }

    // ---------- classification: own-inventory housekeeping passes ----------

    @Test
    void ownInventoryManagementPasses() {
        assertEquals(Decision.PASS,
                DeliveryChestMath.classify(InventoryAction.PICKUP_ALL, false, false, true));
        assertEquals(Decision.PASS,
                DeliveryChestMath.classify(InventoryAction.SWAP_WITH_CURSOR, false, true, false));
        assertEquals(Decision.PASS,
                DeliveryChestMath.classify(InventoryAction.HOTBAR_SWAP, false, false, false));
        assertEquals(Decision.PASS,
                DeliveryChestMath.classify(InventoryAction.DROP_ONE_SLOT, false, false, true));
    }

    // ---------- capacity math ----------

    @Test
    void spaceCountsPartialStacksAndEmptySlots() {
        // Two partial stacks of the item (10 and 60 of 64) + 1 empty slot.
        assertEquals(54 + 4 + 64, DeliveryChestMath.spaceFor(new int[]{10, 60}, 1, 64));
    }

    @Test
    void spaceIgnoresFullStacksAndClampsNonsense() {
        assertEquals(0, DeliveryChestMath.spaceFor(new int[]{64, 64}, 0, 64));
        assertEquals(0, DeliveryChestMath.spaceFor(new int[]{}, 0, 64));
        assertEquals(0, DeliveryChestMath.spaceFor(new int[]{10}, -1, 0));
        assertEquals(0, DeliveryChestMath.spaceFor(new int[]{70}, 0, 64)); // over-full stack adds nothing, never negative
    }

    @Test
    void placedIsBoundedByOfferAndSpace() {
        assertEquals(30, DeliveryChestMath.placed(30, 64));
        assertEquals(64, DeliveryChestMath.placed(100, 64));
        assertEquals(0, DeliveryChestMath.placed(10, 0));
        assertEquals(0, DeliveryChestMath.placed(-5, 64));
        assertEquals(0, DeliveryChestMath.placed(10, -5));
    }
}
