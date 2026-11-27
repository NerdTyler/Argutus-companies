package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClimateTableTest {

    private final ClimateTable table = new ClimateTable(null);

    @Test
    void specDefaults() {
        assertTrue(table.of("fascist").charterRequired());
        assertEquals(0.8, table.of("fascist").contractRate(), 0.001);
        assertEquals(0.5, table.of("fascist").upkeepSubsidy(), 0.001);
        assertTrue(table.of("monarchy").charterRequired());
        assertEquals(1.25, table.of("junta").contractRate(), 0.001);
        assertEquals(0.10, table.of("theocracy").faithPremium(), 0.001);
        assertEquals(0.5, table.of("feudal").claimCostFactor(), 0.001);
        assertEquals(1.0, table.of("warband").tributePerClaim(), 0.001);
        assertEquals(0.0, table.of("warband").taxRate(), 0.001);
        assertFalse(table.of("republic").seizuresAllowed());
        assertEquals(1.5, table.of("collective").crewAmp(), 0.001);
        assertEquals(0.01, table.of("oligarchy").taxRate(), 0.001);
        assertEquals(0.0, table.of("anarchist").taxRate(), 0.001);
        assertFalse(table.of("anarchist").seizuresAllowed());
    }

    @Test
    void wildernessForUnknownOrNull() {
        assertEquals(0.0, table.of(null).taxRate(), 0.001);
        assertEquals(0.0, table.of("not-a-government").taxRate(), 0.001);
        assertFalse(table.of(null).charterRequired());
    }

    @Test
    void allElevenGovernmentsPresent() {
        assertEquals(11, table.all().size());
    }
}
