package com.argutus.companies.hook;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.List;
import java.util.logging.Logger;

/**
 * Reflective hook into ArgutusCore (softdepend), same pattern as
 * ArgutusFactions' SkillsHook: ArgutusCore#modules() -> the "skills"
 * module (com.argutus.core.skills.SkillsModule) with
 * awardXp(Player, Skill, double) and levelOf(UUID, Skill).
 * Used for the industry and crew XP bonuses (SPEC sections 5, 12).
 * If Core is absent the bonuses silently do not fire.
 *
 * Resolution discipline (audit HIGH-1, 1.3.3 - the proven ArgutusNPCs
 * 1.4.2 pattern): TRANSIENT outcomes (Core absent, present but not yet
 * enabled, or enabled with its Skills module not yet in the module
 * list) are NEVER cached - the next call retries. Only a genuine
 * post-enable SIGNATURE failure (Skill enum / awardXp method missing
 * from an enabled Core) hard-caches, with a distinguishing log line.
 *
 * RETIRED (audit HIGH-8, 1.3.3): the 1.3.1-era Jobs daily-counter seam
 * (resolveJobsCounter / counterAvailable / routeThroughCounter) is
 * gone. It probed method names that match nothing Core exposes, its
 * latch made counterAvailable() permanently false, and a tree-wide
 * grep verified NO caller existed in either Companies variant - the
 * counter routing itself was deliberately removed under Tyler's
 * realism directive (2026-11-27) in favour of the treasury-funded
 * exchange. The seam and its fail-closed comments were a loaded trap
 * next to the economy; do not re-wire any sell path through a counter
 * probe here. If counter routing is ever wanted again, Core's real API
 * is JobsModule.earnThroughDailyCounter(Player, String, double, String)
 * and it needs a fresh, explicit design - not a resurrection of this.
 */
public final class CoreHook {

    private final Logger logger;
    private boolean resolved;
    private boolean ok;
    private boolean absentWarned;
    private boolean notReadyWarned;
    private Object skillsModule;
    private Method awardXpMethod;
    private Object[] skillConstants;

    public CoreHook(Logger logger) {
        this.logger = logger;
    }

    private boolean resolve() {
        if (resolved) {
            return ok;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusCore");
        if (plugin == null || !plugin.isEnabled()) {
            // TRANSIENT: absent or still enabling - never cached.
            if (!absentWarned) {
                absentWarned = true;
                logger.info("ArgutusCore not present (yet) - industry/crew XP bonuses off for now, will retry.");
            }
            return false;
        }
        Object found = null;
        try {
            List<?> modules = (List<?>) plugin.getClass().getMethod("modules").invoke(plugin);
            for (Object module : modules) {
                String name = String.valueOf(module.getClass().getMethod("name").invoke(module));
                if ("skills".equalsIgnoreCase(name)) {
                    found = module;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            // modules() itself unreadable on an enabled Core: genuine
            // signature failure - hard-cache with a distinguishing line.
            resolved = true;
            ok = false;
            logger.warning("ArgutusCore Skills signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - XP bonuses off.");
            return false;
        }
        if (found == null) {
            // TRANSIENT: Core enabled but the Skills module is not in
            // its module list yet (or failed to enable) - never cached.
            if (!notReadyWarned) {
                notReadyWarned = true;
                logger.info("ArgutusCore present but Skills module not enabled yet - XP bonuses will retry.");
            }
            return false;
        }
        try {
            Class<?> skillClass = Class.forName("com.argutus.core.skills.Skill");
            Object[] constants = (Object[]) skillClass.getMethod("values").invoke(null);
            Method award = found.getClass().getMethod("awardXp", Player.class, skillClass, double.class);
            skillsModule = found;
            skillConstants = constants;
            awardXpMethod = award;
            resolved = true;
            ok = true;
            logger.info("ArgutusCore Skills hooked - industry/crew XP bonuses live.");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Genuine post-enable signature failure - hard-cache.
            resolved = true;
            ok = false;
            skillsModule = null;
            logger.warning("ArgutusCore Skills signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - XP bonuses off.");
            return false;
        }
    }

    public boolean available() {
        return resolve();
    }

    /** Award bonus skill XP by skill enum name (MINING, WOODCUTTING, ...). */
    public void awardXp(Player player, String skillName, double amount) {
        if (!resolve() || player == null || amount <= 0) {
            return;
        }
        try {
            Object skill = null;
            for (Object c : skillConstants) {
                if (c.toString().equalsIgnoreCase(skillName)) {
                    skill = c;
                    break;
                }
            }
            if (skill == null) {
                return;
            }
            awardXpMethod.invoke(skillsModule, player, skill, amount);
        } catch (ReflectiveOperationException e) {
            logger.warning("awardXp failed: " + e.getMessage());
        }
    }
}
