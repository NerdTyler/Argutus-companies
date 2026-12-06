package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HqLawMathTest {

    private static final List<String> GOVS = List.of("fascist", "monarchy", "theocracy", "feudal",
            "junta", "technocracy", "republic", "collective", "oligarchy", "warband", "anarchist");

    private static final Map<String, Map<HqLawMath.Relation, HqLawMath.Requirement>> MATRIX =
            HqLawMath.defaultMatrix();

    private static HqLawMath.Requirement req(String gov, HqLawMath.Relation rel) {
        return HqLawMath.requirement(MATRIX, gov, rel);
    }

    @Test
    void matrixCoversEveryGovernmentAndRelation() {
        assertEquals(GOVS.size(), MATRIX.size());
        for (String gov : GOVS) {
            for (HqLawMath.Relation rel : HqLawMath.Relation.values()) {
                assertTrue(MATRIX.get(gov).containsKey(rel), gov + " missing " + rel);
            }
        }
    }

    @Test
    void stateCompaniesAreNeverAskedForAnInstrument() {
        for (String gov : GOVS) {
            assertEquals(HqLawMath.Requirement.NONE, req(gov, HqLawMath.Relation.STATE), gov);
        }
    }

    @Test
    void charterGovernmentsCharterDomesticAndForeignAlike() {
        for (String gov : List.of("fascist", "monarchy")) {
            assertEquals(HqLawMath.Requirement.CHARTER, req(gov, HqLawMath.Relation.MEMBER), gov);
            assertEquals(HqLawMath.Requirement.CHARTER, req(gov, HqLawMath.Relation.FOREIGN), gov);
        }
    }

    @Test
    void licenceByGrantGovernmentsUseTenancy() {
        for (String gov : List.of("theocracy", "feudal", "junta")) {
            assertEquals(HqLawMath.Requirement.TENANCY, req(gov, HqLawMath.Relation.MEMBER), gov);
            assertEquals(HqLawMath.Requirement.TENANCY, req(gov, HqLawMath.Relation.FOREIGN), gov);
        }
    }

    @Test
    void openGovernmentsFreeMembersAndGateForeignersOnTenancy() {
        for (String gov : List.of("technocracy", "republic", "collective", "oligarchy", "warband")) {
            assertEquals(HqLawMath.Requirement.NONE, req(gov, HqLawMath.Relation.MEMBER), gov);
            assertEquals(HqLawMath.Requirement.TENANCY, req(gov, HqLawMath.Relation.FOREIGN), gov);
        }
    }

    @Test
    void anarchistAndWildernessAskNothing() {
        for (HqLawMath.Relation rel : HqLawMath.Relation.values()) {
            assertEquals(HqLawMath.Requirement.NONE, req("anarchist", rel));
            assertEquals(HqLawMath.Requirement.NONE, req(null, rel));
            assertEquals(HqLawMath.Requirement.NONE, req("no-such-gov", rel));
        }
    }

    @Test
    void verdictsHonourHeldInstruments() {
        var charterMissing = HqLawMath.verdict(MATRIX, "fascist", HqLawMath.Relation.FOREIGN, false, true);
        assertEquals("charter", charterMissing.missing());
        var charterHeld = HqLawMath.verdict(MATRIX, "fascist", HqLawMath.Relation.FOREIGN, true, false);
        assertTrue(charterHeld.lawful());
        assertNull(charterHeld.missing());
        var tenancyMissing = HqLawMath.verdict(MATRIX, "republic", HqLawMath.Relation.FOREIGN, true, false);
        assertEquals("tenancy", tenancyMissing.missing());
        var tenancyHeld = HqLawMath.verdict(MATRIX, "republic", HqLawMath.Relation.FOREIGN, false, true);
        assertTrue(tenancyHeld.lawful());
        var free = HqLawMath.verdict(MATRIX, "republic", HqLawMath.Relation.MEMBER, false, false);
        assertTrue(free.lawful());
    }

    @Test
    void configTableReadsDefaultsAndOverrides() {
        HqLawTable table = new HqLawTable(null);
        assertEquals(HqLawMath.Requirement.CHARTER,
                table.requirement("monarchy", HqLawMath.Relation.FOREIGN));
        assertEquals(HqLawMath.Requirement.NONE,
                table.requirement("anarchist", HqLawMath.Relation.FOREIGN));
        assertEquals(HqLawMath.Requirement.TENANCY,
                table.requirement("collective", HqLawMath.Relation.FOREIGN));
    }

    @Test
    void parseRejectsGarbage() {
        assertEquals(HqLawMath.Requirement.CHARTER, HqLawMath.parse(" charter "));
        assertNull(HqLawMath.parse("banana"));
        assertNull(HqLawMath.parse(null));
    }
}
