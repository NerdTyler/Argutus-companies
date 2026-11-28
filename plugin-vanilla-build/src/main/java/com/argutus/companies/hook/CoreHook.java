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

    // ---------- the shared Jobs daily counter (audit A-1) ----------

    /**
     * Candidate names for Core's public earn-through-counter API on
     * the Jobs module, probed in order. The API contract this hook
     * relies on: the method RECORDS the full amount against the
     * player's shared Jobs daily counter (the same counter Jobs
     * actions use, same 1,000/day cap) and returns how much of it
     * the counter allowed as MONEY - either as a Number, or as an
     * outcome object exposing money() (and optionally xp()). Any
     * overflow above the cap flips to banked skill XP on Core's
     * side, exactly as Jobs earnings do. A void or Boolean return is
     * NOT accepted: the payout cannot be verified, so the route
     * reports unreachable and the exchange fails CLOSED (sells
     * nothing) rather than minting uncapped.
     */
    private static final String[] COUNTER_METHOD_NAMES = {
            "earnThroughCounter", "earnViaCounter", "routeThroughCounter",
            "earnCapped", "earnExternal", "earnMoney"
    };

    private boolean jobsResolved;
    private Object jobsModule;
    private Method counterMethod;
    private boolean counterTakesPlayer;
    private boolean counterTakesLabel;

    /** The result of routing one earning through the shared counter. */
    public record CounterResult(boolean reachable, double money, double xp) {
        static CounterResult down() {
            return new CounterResult(false, 0, 0);
        }
    }

    private boolean resolveJobsCounter() {
        if (jobsResolved) {
            return counterMethod != null;
        }
        jobsResolved = true;
        try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusCore");
            if (plugin == null) {
                return false;
            }
            List<?> modules = (List<?>) plugin.getClass().getMethod("modules").invoke(plugin);
            for (Object module : modules) {
                String name = String.valueOf(module.getClass().getMethod("name").invoke(module));
                if ("jobs".equalsIgnoreCase(name)) {
                    jobsModule = module;
                }
            }
            if (jobsModule == null) {
                logger.warning("ArgutusCore present but Jobs module not enabled - company exchange CLOSED (audit A-1 fail-closed).");
                return false;
            }
            Class<?> mc = jobsModule.getClass();
            for (String name : COUNTER_METHOD_NAMES) {
                counterMethod = probeCounter(mc, name, java.util.UUID.class, false);
                if (counterMethod != null) {
                    counterTakesPlayer = false;
                    counterTakesLabel = false;
                    break;
                }
                counterMethod = probeCounter(mc, name, Player.class, false);
                if (counterMethod != null) {
                    counterTakesPlayer = true;
                    counterTakesLabel = false;
                    break;
                }
                counterMethod = probeCounter(mc, name, java.util.UUID.class, true);
                if (counterMethod != null) {
                    counterTakesPlayer = false;
                    counterTakesLabel = true;
                    break;
                }
                counterMethod = probeCounter(mc, name, Player.class, true);
                if (counterMethod != null) {
                    counterTakesPlayer = true;
                    counterTakesLabel = true;
                    break;
                }
            }
            if (counterMethod == null) {
                logger.warning("No earn-through-counter API found on ArgutusCore's Jobs module - "
                        + "company exchange CLOSED (audit A-1 fail-closed: no counter, no mint).");
                return false;
            }
            logger.info("ArgutusCore Jobs counter hooked (" + counterMethod.getName()
                    + ") - company exchange earnings share the Jobs daily cap.");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Jobs counter hook failed (" + e.getMessage() + ") - company exchange CLOSED.");
            jobsModule = null;
            counterMethod = null;
            return false;
        }
    }

    private static Method probeCounter(Class<?> mc, String name, Class<?> whoType, boolean label) {
        try {
            return label
                    ? mc.getMethod(name, whoType, double.class, String.class)
                    : mc.getMethod(name, whoType, double.class);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /** True when exchange earnings can be routed through the shared Jobs counter. */
    public boolean counterAvailable() {
        return resolveJobsCounter();
    }

    /**
     * Route one earning (an exchange sale's gross) through the shared
     * Jobs daily counter. The counter records the earning; the result
     * says how much may be PAID as money. The remainder is overflow,
     * banked as skill XP by Core. Unreachable = pay NOTHING.
     */
    public CounterResult routeThroughCounter(Player player, double amount) {
        if (!resolveJobsCounter() || player == null || amount <= 0) {
            return CounterResult.down();
        }
        try {
            Object who = counterTakesPlayer ? player : player.getUniqueId();
            Object result = counterTakesLabel
                    ? counterMethod.invoke(jobsModule, who, amount, "company-exchange")
                    : counterMethod.invoke(jobsModule, who, amount);
            if (result instanceof Number n) {
                double money = Math.max(0, Math.min(amount, n.doubleValue()));
                return new CounterResult(true, money, Math.max(0, amount - money));
            }
            if (result != null) {
                // Outcome-object shape: money() required, xp() optional.
                try {
                    Object m = result.getClass().getMethod("money").invoke(result);
                    if (m instanceof Number mn) {
                        double money = Math.max(0, Math.min(amount, mn.doubleValue()));
                        double xp = Math.max(0, amount - money);
                        try {
                            Object x = result.getClass().getMethod("xp").invoke(result);
                            if (x instanceof Number xn) {
                                xp = Math.max(0, xn.doubleValue());
                            }
                        } catch (NoSuchMethodException ignored) {
                            // xp() is optional; the remainder is the overflow
                        }
                        return new CounterResult(true, money, xp);
                    }
                } catch (NoSuchMethodException ignored) {
                    // not an outcome object - unverifiable, fail closed
                }
            }
            logger.warning("Jobs counter returned an unverifiable result - exchange sale refused (fail-closed).");
            return CounterResult.down();
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("Jobs counter route failed: " + e.getMessage());
            return CounterResult.down();
        }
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
