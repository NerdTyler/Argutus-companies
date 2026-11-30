package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * V-16 (SPEC 6 parity): ONE contract-description limit for both post
 * surfaces. The GUI wizard truncated at 48 chars while the text post
 * stored the whole line; the limit now lives in ContractMath and is
 * enforced inside CompanyManager.postContract, so identical input
 * stores an identical description whichever leg posted it.
 */
class ContractDescriptionParityTest {

    @Test
    void shortDescriptionsPassThrough() {
        assertEquals("Haul 64 oak logs", ContractMath.normalizeDescription("Haul 64 oak logs"));
        assertEquals("", ContractMath.normalizeDescription(""));
        assertEquals("", ContractMath.normalizeDescription(null));
    }

    @Test
    void limitIsFortyEight() {
        String exact = "x".repeat(ContractMath.MAX_DESCRIPTION_LENGTH);
        assertEquals(48, ContractMath.MAX_DESCRIPTION_LENGTH);
        assertEquals(exact, ContractMath.normalizeDescription(exact));
    }

    @Test
    void longDescriptionsTruncateToTheLimit() {
        String over = "y".repeat(200);
        String normalized = ContractMath.normalizeDescription(over);
        assertEquals(48, normalized.length());
        assertEquals(over.substring(0, 48), normalized);
    }
}
