package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.4 rule 3 / 20.7 (J15) pins for the 1.3.16 fix
 * wave: the three-way merge every transactional write-through runs,
 * and the daily-cycle partition predicates CompanyManager's payday
 * and strike cycles are gated by.
 */
class CrossServerMergeTest {

    private Map<String, String> fields(String... kv) {
        Map<String, String> m = new TreeMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    void localChangeWinsItsKey() {
        Map<String, String> merged = CrossServerMath.mergeFields(
                fields("wage", "50", "treasury", "100"),
                fields("wage", "80", "treasury", "100"),
                fields("wage", "50", "treasury", "100"));
        assertEquals("80", merged.get("wage"));
        assertEquals("100", merged.get("treasury"));
    }

    @Test
    void peerChangeToOtherKeysSurvives() {
        // The whole point of the merge (L1/L2): the peer's write to a
        // key this server did not touch is NOT blindly overwritten.
        Map<String, String> merged = CrossServerMath.mergeFields(
                fields("wage", "50", "treasury", "100"),
                fields("wage", "80", "treasury", "100"),
                fields("wage", "50", "treasury", "999"));
        assertEquals("80", merged.get("wage"));
        assertEquals("999", merged.get("treasury"));
    }

    @Test
    void localDeletionRemovesTheKey() {
        Map<String, String> merged = CrossServerMath.mergeFields(
                fields("monopoly.faction", "abc", "wage", "50"),
                fields("wage", "50"),
                fields("monopoly.faction", "abc", "wage", "50"));
        assertFalse(merged.containsKey("monopoly.faction"));
        assertEquals("50", merged.get("wage"));
    }

    @Test
    void freshOnlyKeysAreKeptAndStampsNeverMerge() {
        Map<String, String> merged = CrossServerMath.mergeFields(
                fields("wage", "50"),
                fields("wage", "50"),
                fields("wage", "50", "home-faction", "fac-1", "revision", "7", "writer", "vanilla"));
        assertEquals("fac-1", merged.get("home-faction"));
        assertFalse(merged.containsKey("revision"), "the store stamps revisions, never the merge");
        assertFalse(merged.containsKey("writer"));
    }

    @Test
    void noopDetection() {
        Map<String, String> base = fields("wage", "50", "treasury", "100");
        assertTrue(CrossServerMath.mergeIsNoop(base, base, base));
        assertFalse(CrossServerMath.mergeIsNoop(base,
                fields("wage", "51", "treasury", "100"), base));
    }

    // J15 partition: payday/strike/pushout cycles run on the owner.
    @Test
    void ownerRunsCycleOnlyOnTheOwner() {
        assertTrue(CrossServerMath.ownerRunsCycle("hybrid", "hybrid", "hybrid"));
        assertFalse(CrossServerMath.ownerRunsCycle("vanilla", "hybrid", "hybrid"));
        // No owner recorded (pre-spine record): the founding server runs it.
        assertTrue(CrossServerMath.ownerRunsCycle("", "vanilla", "vanilla"));
        assertFalse(CrossServerMath.ownerRunsCycle(null, "vanilla", "hybrid"));
    }

    // The double-payday lock: a company paid inside the interval is
    // not paid again, whoever owns it now.
    @Test
    void paydayDueRespectsTheSharedStamp() {
        long now = 1_700_000_000_000L;
        long day = 86_400_000L;
        assertTrue(CrossServerMath.paydayDue(0, now, day), "never paid: due");
        assertTrue(CrossServerMath.paydayDue(now - day, now, day), "a full interval ago: due");
        assertFalse(CrossServerMath.paydayDue(now - day + 1, now, day), "inside the interval: not due");
        assertFalse(CrossServerMath.paydayDue(now, now, day), "just paid: not due");
    }
}
