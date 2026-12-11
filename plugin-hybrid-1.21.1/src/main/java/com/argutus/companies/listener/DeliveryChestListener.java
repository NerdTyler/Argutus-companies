package com.argutus.companies.listener;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.logic.DeliveryChestMath;
import com.argutus.companies.model.Contract;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Deposit-only delivery chests (SPEC section 6, 1.3.4). A contract
 * stamped with a delivery point (the posting town's designated chest)
 * grants its acceptor — free agent or company hauler alike — access
 * to that ONE chest for the life of the ACCEPTED contract: they may
 * open it (even inside faction-claimed land, where Factions' HIGH
 * protection would otherwise refuse them; this listener runs at
 * HIGHEST and lifts exactly that refusal, for exactly that block)
 * and place the contract's item in. Nothing comes back out, and no
 * other item goes in — the permission carries the contract's item
 * only, so it cannot be used to dump junk into a town's stores.
 * Deposits credit the same delivered counter the /company contract
 * deliver command feeds; completion pays through the same path.
 * Scope is read from live contract state on every event, so the
 * access ends with the contract: completion, cancellation, expiry.
 * Everyone who is not that contract's acceptor is untouched — the
 * town's own people use their chest exactly as before. The click
 * decisions themselves live in DeliveryChestMath (unit-pinned); this
 * class is the Bukkit wiring, following the deposit-only precedent
 * ProtectionListener set for company storage.
 */
public final class DeliveryChestListener implements Listener {

    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    private final ArgutusCompanies plugin;

    public DeliveryChestListener(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    private CompanyManager manager() {
        return plugin.manager();
    }

    /** The player's own accepted contract designating this chest, else null. */
    private Contract guardedContract(Player player, List<Location> candidates) {
        for (Location loc : candidates) {
            Contract ct = manager().deliveryContractFor(player, loc);
            if (ct != null) {
                return ct;
            }
        }
        return null;
    }

    /** The designated chest block among the candidates (the tax jurisdiction, SPEC section 24). */
    private Location guardedChestLocation(Player player, List<Location> candidates) {
        for (Location loc : candidates) {
            if (manager().deliveryContractFor(player, loc) != null) {
                return loc;
            }
        }
        return null;
    }

    /** A chest block plus the other half when it is one side of a double chest. */
    private List<Location> chestCandidates(Block block) {
        List<Location> out = new ArrayList<>();
        out.add(block.getLocation());
        if (block.getState() instanceof Chest) {
            for (BlockFace face : SIDES) {
                Block neighbour = block.getRelative(face);
                if (neighbour.getState() instanceof Chest) {
                    out.add(neighbour.getLocation());
                }
            }
        }
        return out;
    }

    private List<Location> chestCandidates(Inventory inv) {
        List<Location> out = new ArrayList<>();
        Location base = inv.getLocation();
        if (base != null) {
            out.addAll(chestCandidates(base.getBlock()));
        }
        return out;
    }

    private boolean isChestInventory(Inventory inv) {
        return inv.getHolder() instanceof Chest || inv.getHolder() instanceof DoubleChest;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) {
            return;
        }
        if (!event.isCancelled()) {
            return; // nothing to rescue — the open proceeds (or not) on other rules
        }
        if (!(event.getClickedBlock().getState() instanceof Chest)) {
            return;
        }
        Player player = event.getPlayer();
        if (guardedContract(player, chestCandidates(event.getClickedBlock())) != null) {
            event.setCancelled(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !isChestInventory(event.getInventory())) {
            return;
        }
        List<Location> candidates = chestCandidates(event.getInventory());
        Contract ct = guardedContract(player, candidates);
        if (ct == null) {
            return;
        }
        Location chestLoc = guardedChestLocation(player, candidates);
        Material mat = Material.matchMaterial(ct.item() == null ? "" : ct.item());
        ItemStack cursor = player.getItemOnCursor();
        ItemStack current = event.getCurrentItem();
        boolean cursorIsContractItem = mat != null && cursor.getType() == mat;
        boolean stackIsContractItem = mat != null && current != null && current.getType() == mat;
        boolean clickedTop = event.getClickedInventory() == event.getInventory();
        switch (DeliveryChestMath.classify(event.getAction(), clickedTop, cursorIsContractItem, stackIsContractItem)) {
            case BLOCK -> {
                event.setCancelled(true);
                manager().msg(player, "Deposit only: this chest takes " + ct.item()
                        + " for your accepted contract — nothing else goes in, and nothing comes back out.");
            }
            case CREDIT_CURSOR -> credit(player, ct, mat,
                    event.getAction() == InventoryAction.PLACE_ONE ? 1 : cursor.getAmount(), event.getInventory(), chestLoc);
            case CREDIT_STACK -> credit(player, ct, mat, current == null ? 0 : current.getAmount(), event.getInventory(), chestLoc);
            case PASS -> {
                // the hauler's own inventory housekeeping — no chest involvement
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !isChestInventory(event.getInventory())) {
            return;
        }
        Contract ct = guardedContract(player, chestCandidates(event.getInventory()));
        if (ct == null) {
            return;
        }
        int topSize = event.getInventory().getSize();
        for (int raw : event.getRawSlots()) {
            if (raw < topSize) {
                // Drags into the chest are refused outright under the
                // guard (their per-slot split cannot be credited
                // exactly); click and shift-click deposits remain.
                event.setCancelled(true);
                manager().msg(player, "Deposit only: click or shift-click " + ct.item() + " in — no dragging.");
                return;
            }
        }
    }

    /** Credit what an allowed deposit actually lands, computed from the pre-click chest. */
    private void credit(Player player, Contract ct, Material mat, int offered, Inventory chest, Location chestLoc) {
        if (mat == null || offered <= 0) {
            return;
        }
        List<Integer> stacks = new ArrayList<>();
        int empty = 0;
        for (ItemStack stack : chest.getContents()) {
            if (stack == null || stack.getType() == Material.AIR) {
                empty++;
            } else if (stack.getType() == mat) {
                stacks.add(stack.getAmount());
            }
        }
        int[] amounts = stacks.stream().mapToInt(Integer::intValue).toArray();
        int space = DeliveryChestMath.spaceFor(amounts, empty, mat.getMaxStackSize());
        int placed = DeliveryChestMath.placed(offered, space);
        if (placed > 0) {
            manager().creditChestDelivery(player, ct, placed, chestLoc);
        }
    }
}
