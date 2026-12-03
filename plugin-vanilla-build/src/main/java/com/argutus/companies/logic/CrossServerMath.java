package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * SPEC section 20: the pure arithmetic of the Shard-and-Refresh
 * spine. Bukkit-free, like every house logic class: revision gates,
 * lock staleness, write classes (20.4), the trade journal decision
 * (20.6.3), close arbitration (20.7), name collisions (20.8 / J4),
 * migration seniority (J8) and the zero-loss totals check (20.8.4).
 * Filesystem discipline lives in store/SharedRecordStore; record
 * shapes live in logic/RecordCodec.
 */
public final class CrossServerMath {

    private CrossServerMath() {
    }

    /** Spine rule 3 default (20.12, J13): a lock older than this may be stolen. */
    public static final int DEFAULT_LOCK_STALE_SECONDS = 30;
    /** Spine rule 3: a mutation retries exactly once after a revision mismatch. */
    public static final int REVISION_RETRIES = 1;

    /** The named refusal every shared action gives in degraded mode (20.10, J12). */
    public static final String DEGRADED_REFUSAL =
            "The cross-server company book is unavailable (shared directory not mounted) - "
                    + "this action is refused rather than written to a local book. Try again shortly.";

    /** The named refusal when a record changed under the actor twice (20.11.1). */
    public static final String CONFLICT_REFUSAL =
            "The record changed under you - try again.";

    // ---------- revision gate (spine rule 3) ----------

    /** A mutation may write only when the revision it read is still on disk. */
    public static boolean revisionMatches(long readRevision, long onDiskRevision) {
        return readRevision == onDiskRevision;
    }

    /** The revision a successful write stamps: always read + 1, never a jump. */
    public static long nextRevision(long readRevision) {
        return readRevision + 1;
    }

    // ---------- locks (20.10) ----------

    /** A lock is stealable only strictly past the stale timeout. */
    public static boolean lockStale(long lockCreatedMs, long nowMs, int staleSeconds) {
        return nowMs - lockCreatedMs > Math.max(1, staleSeconds) * 1000L;
    }

    /**
     * The one lock order the trade path requests (20.6.2 step 1):
     * the company record lock always precedes the listing record
     * lock (same company UUID; the kind prefix orders the pair).
     * Returns the two lock names in acquisition order.
     */
    public static List<String> tradeLockOrder(UUID companyId) {
        return List.of("companies-" + companyId, "listings-" + companyId);
    }

    /** True when {@code order} acquires locks in the canonical kind order. */
    public static boolean lockOrderCanonical(List<String> order) {
        List<String> sorted = new ArrayList<>(order);
        sorted.sort((a, b) -> {
            int ka = kindRank(a), kb = kindRank(b);
            return ka != kb ? Integer.compare(ka, kb) : a.compareTo(b);
        });
        return sorted.equals(order);
    }

    private static int kindRank(String lockName) {
        if (lockName.startsWith("companies-")) {
            return 0;
        }
        if (lockName.startsWith("listings-")) {
            return 1;
        }
        return 2;
    }

    // ---------- write classes (20.4, J2/J3) ----------

    public enum WriteClass {
        STRUCTURAL, TRANSACTIONAL, LOCAL_PHYSICAL
    }

    /** Structural acts (owner only): founding, dissolution on any path,
     *  listing/delisting, HQ moves, ownership transfer, collectivize /
     *  nationalize execution. CEO changes are NOT here (J3). */
    private static final Set<String> STRUCTURAL_ACTS = Set.of(
            "found", "disband", "dissolve", "list", "delist", "squeeze-out",
            "hq-move", "ownership-transfer", "collectivize", "nationalize");

    /** Transactional acts (either server, rule 3). CEO installation by
     *  pushout completion or control exercise lives here (J3). */
    private static final Set<String> TRANSACTIONAL_ACTS = Set.of(
            "hire", "fire", "board-add", "board-remove", "ceo-change",
            "pushout-call", "pushout-vote", "pushout-tally", "strike",
            "wage-set", "dividend-policy-set", "treasury-deposit", "treasury-withdraw",
            "payday", "upkeep", "trade", "escrow-draw", "escrow-restore", "escrow-execute",
            "donation", "contribution", "tenancy-grant", "charter-grant", "status-grant",
            "holdings-index");

    public static WriteClass writeClass(String act) {
        if (act == null) {
            return WriteClass.TRANSACTIONAL;
        }
        String a = act.toLowerCase(Locale.ROOT);
        if (STRUCTURAL_ACTS.contains(a)) {
            return WriteClass.STRUCTURAL;
        }
        if (a.startsWith("claim") || a.startsWith("unclaim") || a.equals("hq-anchor")
                || a.equals("storage") || a.equals("eviction")) {
            return WriteClass.LOCAL_PHYSICAL;
        }
        return WriteClass.TRANSACTIONAL;
    }

    /** Who may perform an act directly: structural acts only on the
     *  owner server (elsewhere they file a structural intent, 20.4). */
    public static boolean mayPerformDirectly(String act, boolean onOwnerServer) {
        return writeClass(act) != WriteClass.STRUCTURAL || onOwnerServer;
    }

    /** Owner follows the HQ (J2): the HQ's server, else the founding server. */
    public static String ownerFor(String foundingServer, String hqServer) {
        return hqServer != null && !hqServer.isBlank() ? hqServer : foundingServer;
    }

    // ---------- trade journal (20.6.3, J11) ----------

    public enum JournalDecision {
        /** Both target revisions already on disk: the trade fully applied. */
        DELETE_COMMITTED,
        /** Only the listing applied: apply the company treasury delta once. */
        ROLL_FORWARD,
        /** Neither applied: the external leg was refunded or never moved. */
        DISCARD
    }

    public static JournalDecision journalDecision(long listingRevNow, long companyRevNow,
                                                  long listingRevAfter, long companyRevAfter) {
        boolean listingApplied = listingRevNow >= listingRevAfter;
        boolean companyApplied = companyRevNow >= companyRevAfter;
        if (listingApplied && companyApplied) {
            return JournalDecision.DELETE_COMMITTED;
        }
        if (listingApplied) {
            return JournalDecision.ROLL_FORWARD;
        }
        return JournalDecision.DISCARD;
    }

    // ---------- payout claims (20.6.4, S2) ----------

    public enum PayoutClaimVerdict {
        /** The intent file still exists: the crash preceded the
         *  delete-commit, so the payment was never attempted. Drop
         *  the claim; the intent drains normally. */
        STALE_CLAIM,
        /** The payer-side balance already carries the payment: it
         *  landed and only the claim-clear was lost. Drop the claim,
         *  pay NOTHING - paying again would double-pay. */
        ALREADY_PAID,
        /** The payment never landed, or the balance moved in a way
         *  that cannot prove it did: pay it now. 20.6.4's rule -
         *  money waits, it never evaporates - breaks every tie
         *  toward paying; the caller logs the claim it pays. */
        PAY_NOW
    }

    /**
     * Recovery verdict for one claimed payout intent (20.6.4, S2).
     * {@code balanceBefore} is the payer-side balance the drainer
     * read in the same breath as claiming (NaN when no read was
     * recorded); {@code balanceNow} is the balance read at recovery.
     * A balance sitting on before+amount proves the pay landed; a
     * balance still on before proves it did not; anything else is
     * unprovable and pays.
     */
    public static PayoutClaimVerdict payoutClaimVerdict(boolean intentStillExists,
            double balanceBefore, double amount, double balanceNow) {
        if (intentStillExists) {
            return PayoutClaimVerdict.STALE_CLAIM;
        }
        if (Double.isNaN(balanceBefore) || Double.isNaN(balanceNow)) {
            return PayoutClaimVerdict.PAY_NOW;
        }
        if (Math.abs(balanceNow - (balanceBefore + amount)) <= 1e-6) {
            return PayoutClaimVerdict.ALREADY_PAID;
        }
        return PayoutClaimVerdict.PAY_NOW;
    }

    // ---------- the one close (20.7, J5) ----------

    public enum CloseAction {
        RUN_AS_PRIMARY, WAIT, RUN_AS_STANDBY, ALREADY_DONE, STEAL_AND_RUN
    }

    /**
     * Arbitration for one server at one beat. {@code claimState} is
     * "NONE", "CLAIMED" or "DONE"; {@code claimAgeMinutes} is the age
     * of a CLAIMED file. The primary runs at the beat; the standby
     * waits out the grace, then steals a stale claim or claims an
     * absent one. DONE is terminal for both.
     */
    public static CloseAction closeAction(boolean isPrimary, String claimState,
                                          long claimAgeMinutes, long graceMinutes) {
        if ("DONE".equals(claimState)) {
            return CloseAction.ALREADY_DONE;
        }
        if (isPrimary) {
            if ("NONE".equals(claimState)) {
                return CloseAction.RUN_AS_PRIMARY;
            }
            return claimAgeMinutes >= graceMinutes ? CloseAction.STEAL_AND_RUN : CloseAction.WAIT;
        }
        if ("NONE".equals(claimState)) {
            return CloseAction.RUN_AS_STANDBY;
        }
        return claimAgeMinutes >= graceMinutes ? CloseAction.STEAL_AND_RUN : CloseAction.WAIT;
    }

    /** A listing already stamped with today's close date is skipped (20.7). */
    public static boolean closeAlreadyApplied(String listingCloseDate, String today) {
        return today != null && today.equals(listingCloseDate);
    }

    // ---------- name collisions (20.8, J4) ----------

    /** Title-case tag for a founding server id: hybrid -> [Hybrid]. */
    public static String serverTag(String foundingServer) {
        if (foundingServer == null || foundingServer.isBlank()) {
            return "";
        }
        String s = foundingServer.toLowerCase(Locale.ROOT);
        return "[" + Character.toUpperCase(s.charAt(0)) + s.substring(1) + "]";
    }

    /**
     * The unified-surface display name: the founding tag appears ONLY
     * when the bare name collides with another company's (J4) and the
     * tag switch is on. Non-colliding names never carry a tag.
     */
    public static String displayName(String name, String foundingServer,
                                     boolean nameCollides, boolean tagEnabled) {
        if (!nameCollides || !tagEnabled) {
            return name;
        }
        String tag = serverTag(foundingServer);
        return tag.isEmpty() ? name : name + " " + tag;
    }

    /** Case-insensitive collision: a name held by more than one distinct company. */
    public static boolean nameCollides(String name, Collection<String> allNames) {
        if (name == null) {
            return false;
        }
        int hits = 0;
        for (String n : allNames) {
            if (name.equalsIgnoreCase(n) && ++hits > 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * Ambiguous name resolution (J4): a bare name matching two or
     * more companies resolves to NOTHING - the caller refuses and
     * lists both. Returns the single match count verdict: 0 = none,
     * 1 = unambiguous, 2 = ambiguous.
     */
    public static int nameResolution(int matchCount) {
        return Math.min(2, Math.max(0, matchCount));
    }

    // ---------- migration membership collisions (20.8.3, J8) ----------

    /** Seniority: the earlier joined-at survives. Ties keep the FIRST
     *  (hybrid-side) membership - deterministic, and reported either way. */
    public static boolean firstMembershipSurvives(long firstJoinedAt, long secondJoinedAt) {
        return firstJoinedAt <= secondJoinedAt;
    }

    // ---------- home government (20.5, J9) ----------

    /**
     * Re-homing happens only by re-incorporation: an HQ move into a
     * DIFFERENT faction's territory rewrites home-faction. Same
     * faction, wilderness, and government-TYPE changes never do.
     */
    public static boolean hqMoveRehomes(UUID currentHome, UUID newHqFaction) {
        return newHqFaction != null && !newHqFaction.equals(currentHome);
    }

    /** The home government is the home faction's LIVE government:
     *  a dissolved (locally unresolvable) home faction reads homeless. */
    public static boolean homeResolves(UUID homeFaction, boolean factionKnownLocally) {
        return homeFaction != null && factionKnownLocally;
    }

    // ---------- zero-loss totals (20.8.4) ----------

    /** The four figures the merge verifies exactly, before and after. */
    public record Totals(double treasurySum, int members, int outstandingShares, int escrowedShares) {
        public Totals plus(Totals o) {
            return new Totals(treasurySum + o.treasurySum, members + o.members,
                    outstandingShares + o.outstandingShares, escrowedShares + o.escrowedShares);
        }
    }

    /**
     * Zero-loss: money and shares must match to the cent EXACTLY;
     * members must match after accounting for the memberships the
     * report lists as dropped by the seniority rule (J8).
     */
    public static boolean zeroLoss(Totals before, Totals after, int reportedMemberDrops) {
        return Math.abs(before.treasurySum() - after.treasurySum()) < 0.000001
                && before.outstandingShares() == after.outstandingShares()
                && before.escrowedShares() == after.escrowedShares()
                && before.members() - reportedMemberDrops == after.members();
    }

    // ---------- write-through merge (20.4 rule 3, the 1.3.16 fix wave) ----------

    /** Spine stamps are store-owned: the merge never carries them. */
    public static boolean isStampKey(String key) {
        return "revision".equals(key) || "writer".equals(key);
    }

    /** A copy of {@code fields} without the spine stamps. */
    public static Map<String, String> withoutStamps(Map<String, String> fields) {
        Map<String, String> out = new TreeMap<>();
        if (fields != null) {
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (!isStampKey(e.getKey())) {
                    out.put(e.getKey(), e.getValue());
                }
            }
        }
        return out;
    }

    /**
     * The three-way merge every transactional write-through runs
     * (20.4 rule 3): {@code baseline} is the record as this server
     * last read or wrote it, {@code local} is this server's current
     * entity state, {@code fresh} is the record just re-read under
     * the lock. A key this server changed against the baseline takes
     * the local value (a key dropped locally stays dropped); every
     * other key takes the fresh value, so the peer's concurrent
     * writes to OTHER keys survive instead of being blindly
     * overwritten. This is what makes the revision gate real for
     * ordinary acts: hire/fire/board/wage changes publish as deltas
     * against the fresh record, never as stale whole-record copies.
     */
    public static Map<String, String> mergeFields(Map<String, String> baseline,
                                                  Map<String, String> local,
                                                  Map<String, String> fresh) {
        Map<String, String> base = withoutStamps(baseline);
        Map<String, String> loc = withoutStamps(local);
        Map<String, String> fre = withoutStamps(fresh);
        Set<String> keys = new TreeSet<>();
        keys.addAll(base.keySet());
        keys.addAll(loc.keySet());
        keys.addAll(fre.keySet());
        Map<String, String> out = new TreeMap<>();
        for (String key : keys) {
            boolean localChanged = !java.util.Objects.equals(loc.get(key), base.get(key));
            if (localChanged) {
                if (loc.containsKey(key)) {
                    out.put(key, loc.get(key));
                }
            } else if (fre.containsKey(key)) {
                out.put(key, fre.get(key));
            }
        }
        return out;
    }

    /** True when a write-through would change nothing on disk. */
    public static boolean mergeIsNoop(Map<String, String> baseline,
                                        Map<String, String> local,
                                        Map<String, String> fresh) {
        return mergeFields(baseline, local, fresh).equals(withoutStamps(fresh));
    }

    // ---------- daily-cycle partition (20.7, J15) ----------

    /**
     * Payday, strike timers and pushout tallies run on the OWNER
     * server only (20.7): the same company is never cycled twice.
     * With no owner recorded (pre-spine records) the founding server
     * runs the cycle, matching ownerFor's fallback.
     */
    public static boolean ownerRunsCycle(String ownerServer, String foundingServer, String serverId) {
        String owner = ownerFor(foundingServer, ownerServer);
        return owner != null && owner.equals(serverId);
    }

    /**
     * The shared record's last-payday stamp is the second lock on
     * payday: even if ownership moved between the two servers'
     * daily gates, a company paid inside the interval is not paid
     * again (20.7, the double-payday guard).
     */
    public static boolean paydayDue(long lastPaydayAtMs, long nowMs, long intervalMs) {
        if (lastPaydayAtMs <= 0) {
            return true;
        }
        return nowMs - lastPaydayAtMs >= Math.max(1L, intervalMs);
    }
}
