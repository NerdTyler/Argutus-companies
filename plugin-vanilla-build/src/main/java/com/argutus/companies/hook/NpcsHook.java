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
 *
 * Heir read (audit C-6 refinement, Tyler's realism directive
 * 2026-11-27: inheritance before escheat): NPCs 1.3.2 exposes no
 * citizen-keyed heir method - its succession reads are
 * designatedHeirOf(UUID player) (player-keyed) and the public
 * records() collection of NpcRecord (id / parentA / parentB /
 * partnerId / state). The best available read mirrors NPCs' OWN
 * first-heir rule (its DeathPurse waterfall, SPEC 28.1: living
 * children are the FIRST heirs): scan records() for a living
 * citizen whose parentA or parentB is the deceased. The probe is
 * defensive: any reflection failure, an absent plugin, or an
 * unreadable record set returns null - "no heir readable" - and
 * the caller falls back to the company pool. Shares are never
 * moved on a guess.
 */
public final class NpcsHook {

    private final Logger logger;
    private boolean resolved;
    private boolean ok;
    private boolean absentWarned;
    private boolean notReadyWarned;
    private Object manager;
    private Method balanceM, withdrawM, depositM, receivableM, nameM;
    private boolean heirResolved;
    private Method recordsM, recIdM, recParentAM, recParentBM, recStateM;
    private boolean giftResolved;
    private Method giftM;

    public NpcsHook(Logger logger) {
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
        // distinguishing log line.
        Plugin plugin = Bukkit.getPluginManager().getPlugin("ArgutusNPCs");
        if (plugin == null || !plugin.isEnabled()) {
            if (!absentWarned) {
                absentWarned = true;
                logger.info("ArgutusNPCs not present (yet) - citizen share holders cannot trade or be paid for now, will retry.");
            }
            return false;
        }
        Object mgrObj;
        try {
            mgrObj = plugin.getClass().getMethod("manager").invoke(plugin);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (!notReadyWarned) {
                notReadyWarned = true;
                logger.info("ArgutusNPCs present but its manager is not ready yet - will retry.");
            }
            return false;
        } catch (ReflectiveOperationException | RuntimeException e) {
            resolved = true;
            ok = false;
            logger.warning("ArgutusNPCs signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - citizen share rails OFF.");
            return false;
        }
        if (mgrObj == null) {
            if (!notReadyWarned) {
                notReadyWarned = true;
                logger.info("ArgutusNPCs present but its manager is not built yet - will retry.");
            }
            return false;
        }
        try {
            manager = mgrObj;
            Class<?> mc = manager.getClass();
            balanceM = mc.getMethod("citizenPurse", UUID.class);
            withdrawM = mc.getMethod("withdrawCitizenPurse", UUID.class, double.class);
            depositM = mc.getMethod("depositCitizenPurse", UUID.class, double.class);
            receivableM = mc.getMethod("citizenReceivable", UUID.class);
            nameM = mc.getMethod("citizenName", UUID.class);
            resolved = true;
            ok = true;
            logger.info("ArgutusNPCs hooked - citizen investors live (SPEC 19.15).");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            resolved = true;
            ok = false;
            manager = null;
            logger.warning("ArgutusNPCs citizen purse signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - citizen share rails OFF.");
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

    private boolean resolveHeir() {
        if (heirResolved) {
            return recordsM != null;
        }
        // Audit HIGH-1 (1.3.3): a not-yet-resolved base seam is
        // TRANSIENT - it must not latch the heir lookup off for the
        // session. Only a genuine records() signature failure against
        // the resolved manager hard-caches.
        if (!resolve()) {
            return false;
        }
        try {
            recordsM = manager.getClass().getMethod("records");
            heirResolved = true;
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            heirResolved = true;
            recordsM = null;
            logger.warning("ArgutusNPCs records() signature failure (hard-cached, will not retry): "
                    + e.getMessage() + " - citizen heir lookups off.");
            return false;
        }
    }

    /** Resolve the NpcRecord accessors off the first live record seen. */
    private boolean resolveRecordAccessors(Object rec) {
        if (recIdM != null) {
            return true;
        }
        try {
            Class<?> rc = rec.getClass();
            recIdM = rc.getMethod("id");
            recParentAM = rc.getMethod("parentA");
            recParentBM = rc.getMethod("parentB");
            recStateM = rc.getMethod("state");
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /**
     * The heir of a dead/departed citizen: the first LIVING citizen
     * (deterministic, lowest record id) whose parentA or parentB is
     * the deceased - NPCs' own first-heir rule (SPEC 28.1). Returns
     * null when no heir exists OR none can be read; the caller
     * treats both as "no heir" and settles to the company pool.
     */
    public UUID citizenHeir(UUID citizenId) {
        if (citizenId == null || !resolveHeir()) {
            return null;
        }
        try {
            Object all = recordsM.invoke(manager);
            if (!(all instanceof Iterable<?> iterable)) {
                return null;
            }
            UUID best = null;
            for (Object rec : iterable) {
                if (rec == null || !resolveRecordAccessors(rec)) {
                    continue;
                }
                Object state = recStateM.invoke(rec);
                String stateName = state == null ? "" : state.toString();
                if ("DEAD".equals(stateName) || "QUIT".equals(stateName)) {
                    continue;
                }
                String pa = String.valueOf(recParentAM.invoke(rec));
                String pb = String.valueOf(recParentBM.invoke(rec));
                if (!citizenId.toString().equals(pa) && !citizenId.toString().equals(pb)) {
                    continue;
                }
                Object id = recIdM.invoke(rec);
                if (id instanceof UUID uuid && !uuid.equals(citizenId)
                        && (best == null || uuid.toString().compareTo(best.toString()) < 0)) {
                    best = uuid;
                }
            }
            return best;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    // ---------- §71 company-gift record seam (1.3.14) ----------

    /**
     * Resolve NpcManager.recordCompanyGift(UUID, UUID, double, String)
     * SEPARATELY from the citizen-purse chain (the stampDelivery
     * pattern): a pre-§71 NPCs jar must not hard-fail the purse rail,
     * and a missing record seam only means no honour books — the
     * Companies act that called it still completes (§71.6: money
     * never waits on recognition).
     */
    private boolean resolveGift() {
        if (giftResolved) {
            return giftM != null;
        }
        if (!resolve()) {
            return false; // transient: base seam not up yet, retry next call
        }
        try {
            giftM = manager.getClass().getMethod("recordCompanyGift",
                    UUID.class, UUID.class, double.class, String.class);
            giftResolved = true;
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            giftResolved = true;
            giftM = null;
            logger.info("ArgutusNPCs predates §71 (no recordCompanyGift) - company gifts will not book honour.");
            return false;
        }
    }

    /**
     * Book a completed company gift into NPCs' §71 company-donor
     * ledger: recordCompanyGift(factionId, companyId, amount, form),
     * form one of DonationMath.FORM_* ("WRITE_OFF" / "WAIVER" /
     * "COIN"). Returns true only when NPCs recorded it; false means
     * NPCs is absent or pre-§71 — the caller completes its act
     * regardless and says so on its result line.
     */
    public boolean recordCompanyGift(UUID factionId, UUID companyId, double amount, String form) {
        if (factionId == null || companyId == null || amount <= 0 || form == null || !resolveGift()) {
            return false;
        }
        try {
            Object r = giftM.invoke(manager, factionId, companyId, amount, form);
            return !(r instanceof Boolean b) || b;
        } catch (ReflectiveOperationException | RuntimeException e) {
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
