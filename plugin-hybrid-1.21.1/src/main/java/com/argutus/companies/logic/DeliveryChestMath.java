package com.argutus.companies.logic;

import org.bukkit.event.inventory.InventoryAction;

/**
 * Deposit-only delivery chests (SPEC section 6, 1.3.4): the pure
 * decisions behind DeliveryChestListener, kept Bukkit-light so the
 * rule is unit-testable. A hauler with an ACCEPTED delivery contract
 * may place the contract's item into the contract's designated chest
 * — and nothing else, in either direction: the permission exists to
 * fulfil one contract, so it carries exactly that contract's item
 * (junk cannot be dumped through it), and every unit placed is a
 * verifiable unit credited to the contract's delivered count.
 */
public final class DeliveryChestMath {

    /** What the guard does with one click inside the guarded chest. */
    public enum Decision {
        /** Cursor places contract items into the chest: allow, credit the placed amount. */
        CREDIT_CURSOR,
        /** Shift-click moves a contract-item stack from the hauler's inventory into the chest: allow, credit. */
        CREDIT_STACK,
        /** Anything that would withdraw, swap, or place a non-contract item: cancel. */
        BLOCK,
        /** The hauler's own inventory housekeeping, no chest involvement: leave alone. */
        PASS
    }

    private DeliveryChestMath() {
    }

    /**
     * Classify one click while the guarded chest is open to its hauler.
     * clickedTop = the click landed in the chest itself; cursorIsContractItem
     * / stackIsContractItem describe the item on the cursor and the clicked
     * stack. The top inventory fails closed: the only legitimate acts
     * there are deposits of the contract item.
     */
    public static Decision classify(InventoryAction action, boolean clickedTop,
                                    boolean cursorIsContractItem, boolean stackIsContractItem) {
        if (action == InventoryAction.COLLECT_TO_CURSOR) {
            // A double-click sweep can pull matching stacks out of the
            // chest even when the click lands in the hauler's inventory.
            return Decision.BLOCK;
        }
        if (clickedTop) {
            return switch (action) {
                case PLACE_ONE, PLACE_SOME, PLACE_ALL ->
                        cursorIsContractItem ? Decision.CREDIT_CURSOR : Decision.BLOCK;
                default -> Decision.BLOCK;
            };
        }
        if (action == InventoryAction.MOVE_TO_OTHER_INVENTORY) {
            return stackIsContractItem ? Decision.CREDIT_STACK : Decision.BLOCK;
        }
        return Decision.PASS;
    }

    /**
     * Room left for one material in a container: the free space in its
     * existing partial stacks of that material, plus whole empty slots.
     * sameMaterialStacks holds the amounts of that material's stacks
     * only; other contents neither add nor remove room.
     */
    public static int spaceFor(int[] sameMaterialStacks, int emptySlots, int maxStackSize) {
        if (maxStackSize <= 0) {
            return 0;
        }
        int space = Math.max(0, emptySlots) * maxStackSize;
        for (int amount : sameMaterialStacks) {
            space += Math.max(0, maxStackSize - Math.max(0, amount));
        }
        return space;
    }

    /** How much of an offered stack actually lands: bounded by the offer and the room. */
    public static int placed(int offered, int space) {
        return Math.max(0, Math.min(Math.max(0, offered), Math.max(0, space)));
    }
}
