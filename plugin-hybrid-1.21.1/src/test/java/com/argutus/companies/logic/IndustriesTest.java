package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IndustriesTest {

    @Test
    void sixIndustriesMappedToSkills() {
        // Six Core-job industries plus banking (SPEC section 18.1) and
        // builder (SPEC 28, build competition), chartered company
        // industries with no skill bucket.
        assertEquals(8, Industries.ALL.size());
        assertTrue(Industries.valid("banking"));
        assertNull(Industries.byId("banking").skillName());
        assertFalse(Industries.isWorkBlock("banking", "GOLD_ORE"));
        assertTrue(Industries.valid("builder"));
        assertNull(Industries.byId("builder").skillName());
        assertFalse(Industries.isWorkBlock("builder", "STONE"));
        assertEquals("MINING", Industries.byId("miner").skillName());
        assertEquals("WOODCUTTING", Industries.byId("woodcutter").skillName());
        assertEquals("EXCAVATION", Industries.byId("digger").skillName());
        assertEquals("FARMING", Industries.byId("farmer").skillName());
        assertEquals("FISHING", Industries.byId("fisher").skillName());
        assertEquals("COMBAT", Industries.byId("hunter").skillName());
        assertNull(Industries.byId("banker"));
        assertFalse(Industries.valid("banker"));
        assertTrue(Industries.valid("MINER"));
    }

    @Test
    void workBlockDetection() {
        assertTrue(Industries.isWorkBlock("miner", "IRON_ORE"));
        assertTrue(Industries.isWorkBlock("miner", "DEEPSLATE_DIAMOND_ORE"));
        assertTrue(Industries.isWorkBlock("miner", "ANCIENT_DEBRIS"));
        assertFalse(Industries.isWorkBlock("miner", "STONE"));
        assertTrue(Industries.isWorkBlock("woodcutter", "OAK_LOG"));
        assertTrue(Industries.isWorkBlock("woodcutter", "CRIMSON_STEM"));
        assertFalse(Industries.isWorkBlock("woodcutter", "OAK_PLANKS"));
        assertTrue(Industries.isWorkBlock("digger", "GRAVEL"));
        assertFalse(Industries.isWorkBlock("digger", "STONE"));
        assertTrue(Industries.isWorkBlock("farmer", "WHEAT"));
        assertFalse(Industries.isWorkBlock("farmer", "DIRT"));
        assertFalse(Industries.isWorkBlock("fisher", "COD")); // event-based, not blocks
    }
}
