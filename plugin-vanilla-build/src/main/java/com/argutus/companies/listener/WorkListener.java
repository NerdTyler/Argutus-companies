package com.argutus.companies.listener;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.logic.ClimateTable;
import com.argutus.companies.logic.Industries;
import com.argutus.companies.model.Company;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Industry + crew XP bonuses (SPEC sections 5, 12), paid through
 * ArgutusCore's Skills awardXp via the reflective CoreHook.
 *
 * Each qualifying work action on the company's own land adds
 * (industry% + crew% + tier points) of one XP unit to a per-player
 * accumulator; whole XP is awarded as it accrues, so a 10% bonus is
 * exactly 1 bonus XP per 10 actions. Bonuses are off while the company
 * is in debt or on strike, and player-placed blocks never count
 * (anti-farm, mirroring ArgutusCore's placed-block tracker idea).
 */
public final class WorkListener implements Listener {

    private final ArgutusCompanies plugin;
    /** "player|skill" -> fractional bonus XP pending. */
    private final Map<String, Double> pending = new HashMap<>();
    /** block key -> placement time (anti-farm). */
    private final Map<String, Long> placedBlocks = new HashMap<>();

    public WorkListener(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    private CompanyManager manager() {
        return plugin.manager();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        var loc = event.getBlock().getLocation();
        placedBlocks.put(loc.getWorld().getName() + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ(),
                System.currentTimeMillis());
        if (placedBlocks.size() > 4096) {
            long cutoff = System.currentTimeMillis() - 600_000;
            placedBlocks.values().removeIf(t -> t < cutoff);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        var loc = event.getBlock().getLocation();
        String blockKey = loc.getWorld().getName() + ":" + loc.getBlockX() + ":" + loc.getBlockY() + ":" + loc.getBlockZ();
        if (placedBlocks.remove(blockKey) != null) {
            return; // player-placed: no bonus (Core applies the same rule to base XP)
        }
        Company co = manager().companyOf(player.getUniqueId());
        if (co == null || co.industry() == null) {
            return;
        }
        if (!Industries.isWorkBlock(co.industry(), event.getBlock().getType().name())) {
            return;
        }
        award(player, co, loc);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH) {
            return;
        }
        Player player = event.getPlayer();
        Company co = manager().companyOf(player.getUniqueId());
        if (co == null || !"fisher".equals(co.industry())) {
            return;
        }
        award(player, co, player.getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKill(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof Monster)) {
            return;
        }
        Player killer = event.getEntity().getKiller();
        if (killer == null) {
            return;
        }
        Company co = manager().companyOf(killer.getUniqueId());
        if (co == null || !"hunter".equals(co.industry())) {
            return;
        }
        award(killer, co, killer.getLocation());
    }

    private void award(Player player, Company co, org.bukkit.Location loc) {
        if (co.inDebt() || co.striking()) {
            return; // perks pause in debt and during strikes (SPEC sections 8, 9, 12)
        }
        // Work must happen on the company's own land for the industry bonus.
        Company landOwner = manager().companyAt(CompanyManager.chunkKey(loc));
        if (landOwner != co) {
            return;
        }
        var cfg = plugin.getConfig();
        double percent = cfg.getDouble("industry.bonus-percent", 10);
        // Crew bonus: a company-mate nearby.
        double radius = cfg.getDouble("crew.radius", 16);
        boolean crewed = false;
        for (Player other : player.getWorld().getPlayers()) {
            if (other.equals(player)) {
                continue;
            }
            if (co.isMember(other.getUniqueId()) && other.getLocation().distanceSquared(loc) <= radius * radius) {
                crewed = true;
                break;
            }
        }
        if (crewed) {
            percent += cfg.getDouble("crew.bonus-percent", 10);
        }
        percent += com.argutus.companies.logic.TierMath.bonusPoints(manager().tierOf(co), manager().thresholds());
        // Technocracy certification: certified companies run more efficiently.
        if (co.certified(System.currentTimeMillis())) {
            percent *= 1.5;
        }
        // Collective climate: the workforce amplifies the crew bonus.
        ClimateTable.Climate hqClimate = manager().climateOf(manager().hqGovernment(co));
        if (crewed && hqClimate.crewAmp() > 1.0) {
            percent *= hqClimate.crewAmp();
        }
        Industries.Industry industry = Industries.byId(co.industry());
        if (industry == null || manager().core() == null) {
            return;
        }
        String key = player.getUniqueId() + "|" + industry.skillName();
        double accrued = pending.getOrDefault(key, 0.0) + percent / 100.0;
        int whole = (int) Math.floor(accrued);
        pending.put(key, accrued - whole);
        if (whole > 0) {
            manager().core().awardXp(player, industry.skillName(), whole);
        }
    }
}
