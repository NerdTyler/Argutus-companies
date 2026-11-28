package com.argutus.companies.hook;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Reflective hook into ArgutusNPCs (softdepend), house pattern -
 * the citizen money rail for CITIZEN share holders (SPEC 19.15).
 *
 * A citizen's money is their purse, and the purse lives ONLY in
 * ArgutusNPCs' store (NPCs section 16's closed loop). Companies
 * never keeps a citizen balance: it reaches the purse through the
 * NPCs manager's public seam family (the same family Tournaments'
 * champion shares use), resolved reflectively:
 *   ArgutusNPCs#manager() -> NpcManager
 *   citizenPurse(UUID) -> double (-1 when no such citizen)
 *   withdrawCitizenPurse(UUID, double) -> boolean
 *   depositCitizenPurse(UUID, double) -> boolean (false: dead/departed)
 *   citizenReceivable(UUID) -> boolean
 *   citizenName(UUID) -> String (null when unknown)
 *
 * If ArgutusNPCs is absent, the rail reports unavailable: citizen
 * buys fail cleanly at the draw, and the close skips citizen
 * dividends (the money stays in the paying treasury - a missing
 * or refusing rail never destroys money).
 */
public final class NpcsHook {

    private final Logger logger;
    private boolean resolved;
    private boolean ok;
    private Object manager;
    private Method balanceM, withdrawM, depositM, receivableM, nameM;

    public NpcsHook(Logger logger) {
        this.logger = logger;
    }

    private boolean resolve() {
        if (resolved) {
            return ok;
        }
        resolved = true;
        try {
            Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusNPCs");
            if (plugin == null) {
                logger.info("ArgutusNPCs not present - citizen share holders cannot trade or be paid.");
                return false;
            }
            manager = plugin.getClass().getMethod("manager").invoke(plugin);
            Class<?> mc = manager.getClass();
            balanceM = mc.getMethod("citizenPurse", UUID.class);
            withdrawM = mc.getMethod("withdrawCitizenPurse", UUID.class, double.class);
            depositM = mc.getMethod("depositCitizenPurse", UUID.class, double.class);
            receivableM = mc.getMethod("citizenReceivable", UUID.class);
            nameM = mc.getMethod("citizenName", UUID.class);
            ok = true;
            logger.info("ArgutusNPCs hooked - citizen investors live (SPEC 19.15).");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            logger.warning("ArgutusNPCs citizen purse seam not found (" + e.getMessage()
                    + ") - citizen share rails OFF.");
            ok = false;
            return false;
        }
    }

    public boolean available() {
        return resolve();
    }

    /** Purse balance; 0 when the citizen is unknown or the rail is down. */
    public double citizenPurseBalance(UUID citizenId) {
        if (!resolve() || citizenId == null) {
            return 0;
        }
        try {
            double v = ((Number) balanceM.invoke(manager, citizenId)).doubleValue();
            return Math.max(0, v); // the seam's -1 sentinel means "no such citizen"
        } catch (ReflectiveOperationException e) {
            return 0;
        }
    }

    public boolean citizenPurseWithdraw(UUID citizenId, double amount) {
        if (!resolve() || citizenId == null || amount <= 0) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(withdrawM.invoke(manager, citizenId, amount));
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** True when the purse accepted the money; false means pay nothing on this rail. */
    public boolean citizenPurseDeposit(UUID citizenId, double amount) {
        if (!resolve() || citizenId == null || amount <= 0) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(depositM.invoke(manager, citizenId, amount));
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** True when a payout to this citizen can actually land (living record on the rail). */
    public boolean citizenReceivable(UUID citizenId) {
        if (!resolve() || citizenId == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(receivableM.invoke(manager, citizenId));
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** The citizen's display name, or null when unknown / the hook is down. */
    public String citizenName(UUID citizenId) {
        if (!resolve() || citizenId == null) {
            return null;
        }
        try {
            Object v = nameM.invoke(manager, citizenId);
            return v == null ? null : v.toString();
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}
