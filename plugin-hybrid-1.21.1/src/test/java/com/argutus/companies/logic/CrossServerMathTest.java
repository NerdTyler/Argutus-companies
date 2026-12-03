package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.13 pins 2, 3, 7, 8, 12 + the J-calls that are pure
 * arithmetic: revision gate, lock staleness/order, write classes
 * (J2/J3), journal decision (J11), close arbitration (J5), name
 * collisions (J4), seniority (J8), home government (J9), zero-loss.
 */
class CrossServerMathTest {

    // pin 2: the revision gate
    @Test
    void revisionGateMatchesOnlyExact() {
        assertTrue(CrossServerMath.revisionMatches(7, 7));
        assertFalse(CrossServerMath.revisionMatches(7, 8));
        assertFalse(CrossServerMath.revisionMatches(8, 7));
        assertEquals(8, CrossServerMath.nextRevision(7));
    }

    // pin 3: lock staleness is strictly past the timeout (J13: 30s)
    @Test
    void lockStaleOnlyPastTimeout() {
        long t0 = 1_000_000L;
        assertFalse(CrossServerMath.lockStale(t0, t0 + 30_000L, 30));
        assertTrue(CrossServerMath.lockStale(t0, t0 + 30_001L, 30));
        assertFalse(CrossServerMath.lockStale(t0, t0 + 1_000L, 30));
    }

    // pin 3: the trade path's lock order is company before listing, only
    @Test
    void tradeLockOrderIsCompanyThenListing() {
        UUID id = UUID.randomUUID();
        List<String> order = CrossServerMath.tradeLockOrder(id);
        assertEquals(List.of("companies-" + id, "listings-" + id), order);
        assertTrue(CrossServerMath.lockOrderCanonical(order));
        assertFalse(CrossServerMath.lockOrderCanonical(List.of(order.get(1), order.get(0))));
    }

    // 20.4 + J3: CEO changes are transactional; create/dissolve/list/HQ-move are structural
    @Test
    void writeClassesFollowSection204() {
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("disband"));
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("dissolve"));
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("list"));
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("delist"));
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("hq-move"));
        assertEquals(CrossServerMath.WriteClass.STRUCTURAL, CrossServerMath.writeClass("nationalize"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("ceo-change"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("hire"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("fire"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("treasury-withdraw"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("trade"));
        assertEquals(CrossServerMath.WriteClass.TRANSACTIONAL, CrossServerMath.writeClass("escrow-execute"));
        assertEquals(CrossServerMath.WriteClass.LOCAL_PHYSICAL, CrossServerMath.writeClass("claim"));
        assertTrue(CrossServerMath.mayPerformDirectly("ceo-change", false));
        assertTrue(CrossServerMath.mayPerformDirectly("disband", true));
        assertFalse(CrossServerMath.mayPerformDirectly("disband", false));
    }

    // J2: owner follows the HQ, founding server until then
    @Test
    void ownerFollowsHq() {
        assertEquals("vanilla", CrossServerMath.ownerFor("hybrid", "vanilla"));
        assertEquals("hybrid", CrossServerMath.ownerFor("hybrid", null));
        assertEquals("hybrid", CrossServerMath.ownerFor("hybrid", ""));
    }

    // pin 6: journal decisions
    @Test
    void journalDecisions() {
        assertEquals(CrossServerMath.JournalDecision.DELETE_COMMITTED,
                CrossServerMath.journalDecision(5, 9, 5, 9));
        assertEquals(CrossServerMath.JournalDecision.ROLL_FORWARD,
                CrossServerMath.journalDecision(5, 8, 5, 9));
        assertEquals(CrossServerMath.JournalDecision.DISCARD,
                CrossServerMath.journalDecision(4, 8, 5, 9));
    }

    // tail pin (S2): payout claim recovery verdicts - the intent
    // still existing means the pay was never attempted; a balance
    // carrying exactly before+amount proves the pay landed; every
    // other shape pays (money waits, it never evaporates).
    @Test
    void payoutClaimVerdicts() {
        assertEquals(CrossServerMath.PayoutClaimVerdict.STALE_CLAIM,
                CrossServerMath.payoutClaimVerdict(true, 100, 40, 100));
        assertEquals(CrossServerMath.PayoutClaimVerdict.ALREADY_PAID,
                CrossServerMath.payoutClaimVerdict(false, 100, 40, 140));
        assertEquals(CrossServerMath.PayoutClaimVerdict.PAY_NOW,
                CrossServerMath.payoutClaimVerdict(false, 100, 40, 100));
        // Unrecorded balance read: cannot prove it landed - pay.
        assertEquals(CrossServerMath.PayoutClaimVerdict.PAY_NOW,
                CrossServerMath.payoutClaimVerdict(false, Double.NaN, 40, 140));
        // Balance moved by something else entirely: unprovable - pay.
        assertEquals(CrossServerMath.PayoutClaimVerdict.PAY_NOW,
                CrossServerMath.payoutClaimVerdict(false, 100, 40, 175));
    }

    // pin 7: close arbitration - one winner, stale claim stolen, DONE terminal
    @Test
    void closeArbitration() {
        assertEquals(CrossServerMath.CloseAction.RUN_AS_PRIMARY,
                CrossServerMath.closeAction(true, "NONE", 0, 15));
        assertEquals(CrossServerMath.CloseAction.WAIT,
                CrossServerMath.closeAction(false, "CLAIMED", 5, 15));
        assertEquals(CrossServerMath.CloseAction.STEAL_AND_RUN,
                CrossServerMath.closeAction(false, "CLAIMED", 15, 15));
        assertEquals(CrossServerMath.CloseAction.RUN_AS_STANDBY,
                CrossServerMath.closeAction(false, "NONE", 99, 15));
        assertEquals(CrossServerMath.CloseAction.ALREADY_DONE,
                CrossServerMath.closeAction(true, "DONE", 0, 15));
        assertEquals(CrossServerMath.CloseAction.ALREADY_DONE,
                CrossServerMath.closeAction(false, "DONE", 99, 15));
    }

    // pin 8: a listing already closed today is skipped
    @Test
    void closeIdempotencyStamp() {
        assertTrue(CrossServerMath.closeAlreadyApplied("2026-11-30", "2026-11-30"));
        assertFalse(CrossServerMath.closeAlreadyApplied("2026-11-29", "2026-11-30"));
        assertFalse(CrossServerMath.closeAlreadyApplied("", "2026-11-30"));
    }

    // J4: the tag shows ONLY on colliding names
    @Test
    void nameTagOnlyOnCollision() {
        assertEquals("MecCorp", CrossServerMath.displayName("MecCorp", "vanilla", false, true));
        assertEquals("MecCorp [Vanilla]", CrossServerMath.displayName("MecCorp", "vanilla", true, true));
        assertEquals("MecCorp [Hybrid]", CrossServerMath.displayName("MecCorp", "hybrid", true, true));
        assertEquals("MecCorp", CrossServerMath.displayName("MecCorp", "vanilla", true, false));
        assertTrue(CrossServerMath.nameCollides("MecCorp", List.of("MecCorp", "meccorp", "Other")));
        assertFalse(CrossServerMath.nameCollides("MecCorp", List.of("MecCorp", "Other")));
        assertEquals(2, CrossServerMath.nameResolution(5));
        assertEquals(1, CrossServerMath.nameResolution(1));
        assertEquals(0, CrossServerMath.nameResolution(0));
    }

    // J8: seniority - earlier joined-at survives, ties keep the first
    @Test
    void seniorityKeepsEarlierMembership() {
        assertTrue(CrossServerMath.firstMembershipSurvives(100, 200));
        assertFalse(CrossServerMath.firstMembershipSurvives(200, 100));
        assertTrue(CrossServerMath.firstMembershipSurvives(100, 100));
    }

    // pin 12 / J9: re-homing only by cross-faction HQ move; wilderness never orphans
    @Test
    void homeGovernmentRules() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertTrue(CrossServerMath.hqMoveRehomes(a, b));
        assertFalse(CrossServerMath.hqMoveRehomes(a, a));
        assertFalse(CrossServerMath.hqMoveRehomes(a, null));
        assertTrue(CrossServerMath.homeResolves(a, true));
        assertFalse(CrossServerMath.homeResolves(a, false)); // dissolved / other server: homeless fallbacks
        assertFalse(CrossServerMath.homeResolves(null, true));
    }

    // 20.8.4: zero-loss - money/shares exact, members net of reported drops
    @Test
    void zeroLossVerification() {
        var before = new CrossServerMath.Totals(10_000.0, 12, 5_000, 300);
        assertTrue(CrossServerMath.zeroLoss(before, new CrossServerMath.Totals(10_000.0, 11, 5_000, 300), 1));
        assertTrue(CrossServerMath.zeroLoss(before, before, 0));
        assertFalse(CrossServerMath.zeroLoss(before, new CrossServerMath.Totals(9_999.99, 12, 5_000, 300), 0));
        assertFalse(CrossServerMath.zeroLoss(before, new CrossServerMath.Totals(10_000.0, 12, 4_999, 300), 0));
        assertFalse(CrossServerMath.zeroLoss(before, new CrossServerMath.Totals(10_000.0, 12, 5_000, 299), 0));
        assertFalse(CrossServerMath.zeroLoss(before, new CrossServerMath.Totals(10_000.0, 10, 5_000, 300), 1));
    }
}
