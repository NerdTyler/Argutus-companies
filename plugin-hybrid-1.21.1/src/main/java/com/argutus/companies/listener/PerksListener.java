package com.argutus.companies.listener;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.model.Company;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerRespawnEvent;

/**
 * Death cover (SPEC section 12): when a member respawns, the company
 * treasury reimburses the standard ArgutusFactions respawn fee
 * (25 for faction members, 50 for the factionless - mirroring the
 * Factions config defaults) if the treasury can afford it.
 */
public final class PerksListener implements Listener {

    private final ArgutusCompanies plugin;

    public PerksListener(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        CompanyManager manager = plugin.manager();
        Company co = manager.companyOf(player.getUniqueId());
        if (co == null || co.striking()) {
            return;
        }
        var cfg = plugin.getConfig();
        FactionsHook.FactionInfo faction = manager.factions() == null ? null
                : manager.factions().factionOf(player.getUniqueId());
        double fee = faction != null
                ? cfg.getDouble("perks.death-cover-faction-fee", 25)
                : cfg.getDouble("perks.death-cover-factionless-fee", 50);
        if (fee <= 0) {
            return;
        }
        // Delay one tick so the reimbursement lands after Factions' own charge.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (co.treasuryWithdraw(fee)) {
                manager.deposit(player.getUniqueId(), fee);
                manager.msg(player, "Death cover: " + co.name() + " covered your "
                        + CompanyManager.money(fee) + " respawn fee.");
                manager.save();
            }
        }, 5L);
    }
}
