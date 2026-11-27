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
 */
public final class CoreHook {

    private final Logger logger;
    private boolean resolved;
    private Object skillsModule;
    private Method awardXpMethod;
    private Object[] skillConstants;

    public CoreHook(Logger logger) {
        this.logger = logger;
    }

    private boolean resolve() {
        if (resolved) {
            return skillsModule != null;
        }
        resolved = true;
        try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusCore");
            if (plugin == null) {
                logger.info("ArgutusCore not present - industry/crew XP bonuses off.");
                return false;
            }
            List<?> modules = (List<?>) plugin.getClass().getMethod("modules").invoke(plugin);
            for (Object module : modules) {
                String name = String.valueOf(module.getClass().getMethod("name").invoke(module));
                if ("skills".equalsIgnoreCase(name)) {
                    skillsModule = module;
                }
            }
            if (skillsModule == null) {
                logger.warning("ArgutusCore present but Skills module not enabled - XP bonuses off.");
                return false;
            }
            Class<?> skillClass = Class.forName("com.argutus.core.skills.Skill");
            skillConstants = (Object[]) skillClass.getMethod("values").invoke(null);
            awardXpMethod = skillsModule.getClass().getMethod("awardXp", Player.class, skillClass, double.class);
            logger.info("ArgutusCore Skills hooked - industry/crew XP bonuses live.");
            return true;
        } catch (ReflectiveOperationException e) {
            logger.warning("ArgutusCore hook failed (" + e.getMessage() + ") - XP bonuses off.");
            skillsModule = null;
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
