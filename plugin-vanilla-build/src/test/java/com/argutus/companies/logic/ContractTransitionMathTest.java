package com.argutus.companies.logic;

import com.argutus.companies.model.Contract;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 22.3 (1.3.19): the pure single-winner verdicts -
 * the claim gate every cross-server transition runs, the publish
 * gate for map-driven writes, and the delivered-count merge.
 */
class ContractTransitionMathTest {

    private static final Contract.State OPEN = Contract.State.OPEN;
    private static final Contract.State ACCEPTED = Contract.State.ACCEPTED;
    private static final Contract.State COMPLETED = Contract.State.COMPLETED;
    private static final Contract.State EXPIRED = Contract.State.EXPIRED;
    private static final Contract.State CANCELLED = Contract.State.CANCELLED;

    @Test
    void claimGateMatrix() {
        // ACCEPTED is claimable only from OPEN.
        assertTrue(ContractMath.transitionClaimable(OPEN, ACCEPTED));
        assertFalse(ContractMath.transitionClaimable(ACCEPTED, ACCEPTED));
        assertFalse(ContractMath.transitionClaimable(COMPLETED, ACCEPTED));
        // COMPLETED only from ACCEPTED.
        assertTrue(ContractMath.transitionClaimable(ACCEPTED, COMPLETED));
        assertFalse(ContractMath.transitionClaimable(OPEN, COMPLETED));
        assertFalse(ContractMath.transitionClaimable(EXPIRED, COMPLETED));
        // CANCELLED / EXPIRED from either live state, never from a settled one.
        for (Contract.State target : new Contract.State[]{CANCELLED, EXPIRED}) {
            assertTrue(ContractMath.transitionClaimable(OPEN, target));
            assertTrue(ContractMath.transitionClaimable(ACCEPTED, target));
            assertFalse(ContractMath.transitionClaimable(COMPLETED, target));
            assertFalse(ContractMath.transitionClaimable(EXPIRED, target));
            assertFalse(ContractMath.transitionClaimable(CANCELLED, target));
        }
        // Nothing ever claims back to OPEN, and nulls never claim.
        assertFalse(ContractMath.transitionClaimable(ACCEPTED, OPEN));
        assertFalse(ContractMath.transitionClaimable(null, ACCEPTED));
        assertFalse(ContractMath.transitionClaimable(OPEN, null));
    }

    @Test
    void publishGateMatrix() {
        // Same-state field sync is legal only while the record is live.
        assertTrue(ContractMath.publishTransitionLegal(OPEN, OPEN));
        assertTrue(ContractMath.publishTransitionLegal(ACCEPTED, ACCEPTED));
        assertFalse(ContractMath.publishTransitionLegal(COMPLETED, COMPLETED));
        assertFalse(ContractMath.publishTransitionLegal(EXPIRED, EXPIRED));
        // Legal claims publish; illegal ones are refused (peer truth wins).
        assertTrue(ContractMath.publishTransitionLegal(OPEN, ACCEPTED));
        assertTrue(ContractMath.publishTransitionLegal(ACCEPTED, COMPLETED));
        assertFalse(ContractMath.publishTransitionLegal(COMPLETED, ACCEPTED));
        assertFalse(ContractMath.publishTransitionLegal(EXPIRED, CANCELLED));
        assertFalse(ContractMath.publishTransitionLegal(CANCELLED, COMPLETED));
        assertFalse(ContractMath.publishTransitionLegal(OPEN, COMPLETED));
    }

    @Test
    void isLiveStates() {
        assertTrue(ContractMath.isLive(OPEN));
        assertTrue(ContractMath.isLive(ACCEPTED));
        assertFalse(ContractMath.isLive(COMPLETED));
        assertFalse(ContractMath.isLive(EXPIRED));
        assertFalse(ContractMath.isLive(CANCELLED));
    }

    @Test
    void deliveredMergeCapsAtQuota() {
        assertEquals(7, ContractMath.mergedDelivered(3, 4, 10));
        assertEquals(10, ContractMath.mergedDelivered(8, 5, 10));
        assertEquals(10, ContractMath.mergedDelivered(10, 5, 10));
        assertEquals(0, ContractMath.mergedDelivered(0, 0, 10));
        assertEquals(3, ContractMath.mergedDelivered(3, -2, 10)); // a negative give never un-delivers
    }
}
