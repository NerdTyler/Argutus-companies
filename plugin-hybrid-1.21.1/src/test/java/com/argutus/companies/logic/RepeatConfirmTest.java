package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit-fix SMALL-1 pins (1.3.14): the text bank forgive leg's
 * repeat-to-confirm arming — a repeat executes only for the SAME
 * loan, only inside the window; a different loan, no arm, or an
 * expired arm never executes.
 */
class RepeatConfirmTest {

    private static final long T0 = 1_000_000L;
    private static final String LOAN_A = "aaaaaaaa-0000-0000-0000-000000000001";
    private static final String LOAN_B = "bbbbbbbb-0000-0000-0000-000000000002";

    @Test
    void armRecordsKeyAndWindowExpiry() {
        RepeatConfirm.Armed armed = RepeatConfirm.arm(LOAN_A, T0);
        assertEquals(LOAN_A, armed.key());
        assertEquals(T0 + RepeatConfirm.WINDOW_MILLIS, armed.expiresAtMillis());
        assertEquals(30_000L, RepeatConfirm.WINDOW_MILLIS);
    }

    @Test
    void repeatOfSameLoanInsideWindowMatches() {
        RepeatConfirm.Armed armed = RepeatConfirm.arm(LOAN_A, T0);
        assertTrue(RepeatConfirm.matches(armed, LOAN_A, T0));
        assertTrue(RepeatConfirm.matches(armed, LOAN_A, T0 + RepeatConfirm.WINDOW_MILLIS - 1));
    }

    @Test
    void differentLoanNeverMatches() {
        // The confirm state must not leak across loans: arming A
        // and repeating the command for B is a fresh quote, not an
        // execution of B (and not an execution of A either).
        RepeatConfirm.Armed armed = RepeatConfirm.arm(LOAN_A, T0);
        assertFalse(RepeatConfirm.matches(armed, LOAN_B, T0 + 1));
    }

    @Test
    void expiredArmNeverMatches() {
        RepeatConfirm.Armed armed = RepeatConfirm.arm(LOAN_A, T0);
        assertFalse(RepeatConfirm.matches(armed, LOAN_A, T0 + RepeatConfirm.WINDOW_MILLIS));
        assertFalse(RepeatConfirm.matches(armed, LOAN_A, T0 + RepeatConfirm.WINDOW_MILLIS + 60_000));
    }

    @Test
    void noArmOrNullKeyNeverMatches() {
        assertFalse(RepeatConfirm.matches(null, LOAN_A, T0));
        assertFalse(RepeatConfirm.matches(RepeatConfirm.arm(LOAN_A, T0), null, T0));
    }

    @Test
    void rearmingForAnotherLoanReplacesTheArm() {
        // Arming B after A (the map holds one arm per player) leaves
        // only B confirmable — A must be re-quoted.
        RepeatConfirm.Armed armed = RepeatConfirm.arm(LOAN_A, T0);
        armed = RepeatConfirm.arm(LOAN_B, T0 + 1_000);
        assertFalse(RepeatConfirm.matches(armed, LOAN_A, T0 + 2_000));
        assertTrue(RepeatConfirm.matches(armed, LOAN_B, T0 + 2_000));
    }
}
