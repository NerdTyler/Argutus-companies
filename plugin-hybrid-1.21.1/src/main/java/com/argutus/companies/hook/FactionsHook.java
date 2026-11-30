package com.argutus.companies.hook;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Reflective hook into ArgutusFactions (softdepend), against its real
 * API - the same house pattern as Factions' own SkillsHook into Core:
 *   ArgutusFactions#manager() -> FactionManager
 *   FactionManager: claimOwnerAt(Location), factionOf(UUID), byId(UUID), byName(String)
 *   Faction: id(), name(), governmentId(), leader(), members() (MemberData.rank),
 *            treasury() -> TreasuryLedger balance()/deposit(double)/withdraw(double)
 *
 * Companies never writes to Factions state except through the faction
 * treasury ledger (state taxes, premiums, requisition compensation) -
 * the same ledger Factions itself uses. If Factions is absent, every
 * lookup degrades to wilderness/no-state and the rest of the plugin is
 * unaffected.
 */
public final class FactionsHook {

    /** Snapshot of a faction, read reflectively. rankLevel: 3 leader .. 0 recruit, -1 not a member. */
    public record FactionInfo(UUID id, String name, String governmentId, UUID leader,
                              double treasuryBalance, int rankLevelOfCaller) {
    }

    private final Logger logger;
    private boolean resolved;
    private boolean ok;
    private boolean absentWarned;
    private boolean notReadyWarned;
    private Object manager;
    private Method claimOwnerAtMethod;
    private Method factionOfMethod;
    private Method byIdMethod;
    private Method byNameMethod;
    private Method factionsMethod;
    private Method fId, fName, fGov, fLeader, fMembers, fTreasury;
    private Method tBalance, tDeposit, tWithdraw;
    private java.lang.reflect.Field memberRankField;

    public FactionsHook(Logger logger) {
        this.logger = logger;
    }

    private boolean resolve() {
        if (resolved) {
            return ok;
        }
        // Audit HIGH-1 (1.3.3), the ArgutusNPCs 1.4.2 pattern: TRANSIENT
        // outcomes (plugin absent, not yet enabled, manager not yet
        // built) are NEVER cached - the next call retries. Only a
        // genuine post-enable SIGNATURE failure hard-caches, with a
        // distinguishing log line. (The treasury/members sub-resolvers
        // below were already success-only and stay that way.)
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusFactions");
        if (plugin == null || !plugin.isEnabled()) {
            if (!absentWarned) {
                absentWarned = true;
                logger.info("ArgutusFactions not present (yet) - companies run stateless for now, will retry.");
            }
            return false;
        }
        Object mgrObj;
        try {
            mgrObj = plugin.getClass().getMethod("manager").invoke(plugin);
        } catch (java.lang.reflect.InvocationTargetException e) {
            // manager() exists but threw - target mid-enable: transient.
            if (!notReadyWarned) {
                notReadyWarned = true;
                logger.info("ArgutusFactions present but its manager is not ready yet - will retry.");
            }
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            resolved = true;
            ok = false;
            logger.warning("ArgutusFactions signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - government layer off.");
            return false;
        }
        if (mgrObj == null) {
            if (!notReadyWarned) {
                notReadyWarned = true;
                logger.info("ArgutusFactions present but its manager is not built yet - will retry.");
            }
            return false;
        }
        try {
            manager = mgrObj;
            Class<?> mgr = manager.getClass();
            claimOwnerAtMethod = mgr.getMethod("claimOwnerAt", Location.class);
            factionOfMethod = mgr.getMethod("factionOf", UUID.class);
            byIdMethod = mgr.getMethod("byId", UUID.class);
            byNameMethod = mgr.getMethod("byName", String.class);
            Class<?> factionClass = Class.forName("com.argutus.factions.model.Faction");
            fId = factionClass.getMethod("id");
            fName = factionClass.getMethod("name");
            fGov = factionClass.getMethod("governmentId");
            fLeader = factionClass.getMethod("leader");
            fMembers = factionClass.getMethod("members");
            fTreasury = factionClass.getMethod("treasury");
            // treasury methods live on TreasuryLedger; resolve lazily via a live faction if one exists.
            resolved = true;
            ok = true;
            logger.info("ArgutusFactions hooked - tenancy and government layer live.");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            resolved = true;
            ok = false;
            manager = null;
            logger.warning("ArgutusFactions signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - government layer off.");
            return false;
        }
    }

    public boolean available() {
        return resolve();
    }

    private boolean resolveTreasury(Object faction) {
        if (tBalance != null) {
            return true;
        }
        try {
            Object treasury = fTreasury.invoke(faction);
            if (treasury == null) {
                return false;
            }
            Class<?> ledger = treasury.getClass();
            tBalance = ledger.getMethod("balance");
            tDeposit = ledger.getMethod("deposit", double.class);
            tWithdraw = ledger.getMethod("withdraw", double.class);
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    private boolean resolveMembers(Object faction) {
        if (memberRankField != null) {
            return true;
        }
        try {
            Map<?, ?> members = (Map<?, ?>) fMembers.invoke(faction);
            if (members == null || members.isEmpty()) {
                return false; // try again on a later call with a populated faction
            }
            Object data = members.values().iterator().next();
            memberRankField = data.getClass().getField("rank");
            return true;
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    private FactionInfo info(Object faction, UUID caller) {
        if (faction == null) {
            return null;
        }
        try {
            UUID id = (UUID) fId.invoke(faction);
            String name = (String) fName.invoke(faction);
            String gov = (String) fGov.invoke(faction);
            UUID leader = (UUID) fLeader.invoke(faction);
            double balance = 0;
            if (resolveTreasury(faction)) {
                Object treasury = fTreasury.invoke(faction);
                balance = (double) tBalance.invoke(treasury);
            }
            int rankLevel = -1;
            if (caller != null) {
                if (caller.equals(leader)) {
                    rankLevel = 3;
                } else if (resolveMembers(faction)) {
                    Map<?, ?> members = (Map<?, ?>) fMembers.invoke(faction);
                    Object data = members == null ? null : members.get(caller);
                    if (data != null) {
                        Object rank = memberRankField.get(data);
                        String rn = rank == null ? "" : rank.toString();
                        rankLevel = switch (rn) {
                            case "LEADER" -> 3;
                            case "OFFICER" -> 2;
                            case "MEMBER" -> 1;
                            case "RECRUIT" -> 0;
                            default -> -1;
                        };
                    }
                }
            }
            return new FactionInfo(id, name, gov, leader, balance, rankLevel);
        } catch (ReflectiveOperationException e) {
            logger.warning("Factions read failed: " + e.getMessage());
            return null;
        }
    }

    /** The faction owning the chunk at this location, or null for wilderness. */
    public FactionInfo claimOwnerAt(Location loc, UUID caller) {
        if (!resolve() || loc == null) {
            return null;
        }
        try {
            return info(claimOwnerAtMethod.invoke(manager, loc), caller);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    public FactionInfo factionOf(UUID player) {
        if (!resolve() || player == null) {
            return null;
        }
        try {
            return info(factionOfMethod.invoke(manager, player), player);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    public FactionInfo byId(UUID id, UUID caller) {
        if (!resolve() || id == null) {
            return null;
        }
        try {
            return info(byIdMethod.invoke(manager, id), caller);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    public FactionInfo byName(String name, UUID caller) {
        if (!resolve() || name == null) {
            return null;
        }
        try {
            return info(byNameMethod.invoke(manager, name), caller);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /**
     * Every faction's name — for completions that must offer the same
     * target kinds the by-name resolver accepts (bank credit takes a
     * player, company, or faction name). Empty when the hook is down
     * or the read fails; the method resolves lazily and success-only,
     * like the treasury/members sub-resolvers.
     */
    public List<String> factionNames() {
        if (!resolve()) {
            return List.of();
        }
        try {
            if (factionsMethod == null) {
                factionsMethod = manager.getClass().getMethod("factions");
            }
            Object all = factionsMethod.invoke(manager);
            if (!(all instanceof Map<?, ?> map)) {
                return List.of();
            }
            List<String> names = new ArrayList<>();
            for (Object faction : map.values()) {
                Object name = fName.invoke(faction);
                if (name != null) {
                    names.add((String) name);
                }
            }
            return names;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return List.of();
        }
    }

    /** Move money into a faction treasury (state taxes, premiums owed). Returns success. */
    public boolean treasuryDeposit(UUID factionId, double amount) {
        return treasuryMove(factionId, amount, true);
    }

    /** Move money out of a faction treasury (contract premiums, requisition compensation). */
    public boolean treasuryWithdraw(UUID factionId, double amount) {
        return treasuryMove(factionId, amount, false);
    }

    private boolean treasuryMove(UUID factionId, double amount, boolean deposit) {
        if (!resolve() || factionId == null || amount <= 0) {
            return false;
        }
        try {
            Object faction = byIdMethod.invoke(manager, factionId);
            if (faction == null || !resolveTreasury(faction)) {
                return false;
            }
            Object treasury = fTreasury.invoke(faction);
            Object result = deposit ? tDeposit.invoke(treasury, amount) : tWithdraw.invoke(treasury, amount);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    public double treasuryBalance(UUID factionId) {
        FactionInfo info = byId(factionId, null);
        return info == null ? 0 : info.treasuryBalance();
    }
}
