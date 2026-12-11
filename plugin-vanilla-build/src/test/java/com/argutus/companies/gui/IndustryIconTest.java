package com.argutus.companies.gui;

import com.argutus.companies.logic.Industries;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 1.3.18: the industry screen built its icon map inline with only the
 * six Core-job industries, so banking — the seventh entry in
 * Industries.ALL, with a null skill — resolved to a null Material and
 * item(...) died on new ItemStack(null); the Industry button never
 * opened. Menus.industryIcon now carries banking (GOLD_INGOT) and
 * falls back to PAPER for any unmapped id, so no industry, present or
 * future, can crash the screen that way again. Pinned here.
 */
class IndustryIconTest {

    @Test
    void everyIndustryResolvesToANonNullIcon() {
        for (Industries.Industry ind : Industries.ALL) {
            assertNotNull(Menus.industryIcon(ind.jobId()),
                    "no icon for industry " + ind.jobId());
        }
    }

    @Test
    void knownIndustryIcons() {
        assertEquals(Material.IRON_PICKAXE, Menus.industryIcon("miner"));
        assertEquals(Material.IRON_AXE, Menus.industryIcon("woodcutter"));
        assertEquals(Material.IRON_SHOVEL, Menus.industryIcon("digger"));
        assertEquals(Material.WHEAT, Menus.industryIcon("farmer"));
        assertEquals(Material.FISHING_ROD, Menus.industryIcon("fisher"));
        assertEquals(Material.IRON_SWORD, Menus.industryIcon("hunter"));
        assertEquals(Material.GOLD_INGOT, Menus.industryIcon("banking"));
        assertEquals(Material.BRICKS, Menus.industryIcon("builder"));
    }

    @Test
    void unmappedIdsFallBackToPaper() {
        assertEquals(Material.PAPER, Menus.industryIcon("astrology"));
        assertEquals(Material.PAPER, Menus.industryIcon(""));
        assertEquals(Material.PAPER, Menus.industryIcon(null));
    }

    @Test
    void iconLookupIsCaseInsensitive() {
        assertEquals(Material.GOLD_INGOT, Menus.industryIcon("BANKING"));
        assertEquals(Material.IRON_PICKAXE, Menus.industryIcon("Miner"));
    }
}
