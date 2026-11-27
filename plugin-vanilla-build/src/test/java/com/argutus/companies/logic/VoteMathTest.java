package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoteMathTest {

    @Test
    void majorityThresholds() {
        assertEquals(1, VoteMath.majorityOf(0));
        assertEquals(1, VoteMath.majorityOf(1));
        assertEquals(2, VoteMath.majorityOf(2));
        assertEquals(2, VoteMath.majorityOf(3));
        assertEquals(3, VoteMath.majorityOf(4));
        assertEquals(3, VoteMath.majorityOf(5));
    }

    @Test
    void strictMajority() {
        assertFalse(VoteMath.passes(2, 4));
        assertTrue(VoteMath.passes(3, 4));
        assertTrue(VoteMath.passes(1, 1));
        assertFalse(VoteMath.passes(0, 3));
    }
}
