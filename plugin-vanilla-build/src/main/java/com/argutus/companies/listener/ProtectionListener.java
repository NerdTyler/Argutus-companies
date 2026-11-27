package com.argutus.companies.listener;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Role;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;

/**
 * Protected land (SPEC section 12): company claims are member-only
 * build/break - including against the landlord faction's members (the
 * company controls building on its claims; the faction is landlord,
 * not owner). Also gates company-storage withdrawals by role.
 */
public final class ProtectionListener implements Listener {

    private final ArgutusCompanies plugin;

    public ProtectionListener(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    private CompanyManager manager() {
        return plugin.manager();
    }

    private boolean blocked(Player player, org.bukkit.Location loc) {
        Company co = manager().companyAt(CompanyManager.chunkKey(loc));
        if (co == null) {
            return false;
        }
        if (player.hasPermission("argutuscompanies.admin")) {
            return false;
        }
        if (co.isMember(player.getUniqueId())) {
            return false;
        }
        manager().msg(player, "This land belongs to " + co.name() + " - only its members may build here.");
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (blocked(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (blocked(event.getPlayer(), event.getBlock().getLocation())) {
            event.setCancelled(true);
        }
    }

    // Company storage: employees may deposit but not withdraw (SPEC section 12).
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStorageClick(InventoryClickEvent event) {
        Company co = manager().storageOwner(event.getInventory());
        if (co == null || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        Role role = co.roleOf(player.getUniqueId());
        if (role == null) {
            event.setCancelled(true);
            return;
        }
        if (role == Role.EMPLOYEE) {
            InventoryAction action = event.getAction();
            boolean takes = switch (action) {
                case PICKUP_ALL, PICKUP_HALF, PICKUP_ONE, PICKUP_SOME,
                     MOVE_TO_OTHER_INVENTORY, COLLECT_TO_CURSOR,
                     SWAP_WITH_CURSOR, HOTBAR_SWAP, HOTBAR_MOVE_AND_READD -> event.getClickedInventory() == event.getInventory();
                default -> false;
            };
            if (takes) {
                event.setCancelled(true);
                manager().msg(player, "Employees may deposit into company storage, but only the board may withdraw.");
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onStorageDrag(InventoryDragEvent event) {
        Company co = manager().storageOwner(event.getInventory());
        if (co == null || !(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (co.roleOf(player.getUniqueId()) == null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onStorageClose(InventoryCloseEvent event) {
        Company co = manager().storageOwner(event.getInventory());
        if (co != null) {
            manager().persistStorage(co);
            manager().save();
        }
    }
}
