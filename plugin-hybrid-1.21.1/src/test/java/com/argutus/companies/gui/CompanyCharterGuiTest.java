package com.argutus.companies.gui;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * SPEC 28 (1.3.26): the "Charter sovereign faction" tile rides the
 * member hub (CEO-enabled, others CEO-only lore) beside company
 * towns, and never the guest hub — chartering needs a company.
 */
class CompanyCharterGuiTest {

    @Test
    void memberHubCarriesCharterTile() {
        assertEquals(35, Menus.hubSlots(true, false, true).get("charter-faction"));
        assertEquals(35, Menus.hubSlots(true, false, false).get("charter-faction"));
    }

    @Test
    void guestHubHasNoCharterTile() {
        assertFalse(Menus.hubSlots(false, false, false).containsKey("charter-faction"));
        assertFalse(Menus.hubSlots(false, true, false).containsKey("charter-faction"));
    }

    @Test
    void tileSlotCollidesWithNothing() {
        for (boolean ceo : new boolean[]{true, false}) {
            Map<String, Integer> member = Menus.hubSlots(true, false, ceo);
            assertEquals(member.size(), new HashSet<>(member.values()).size(),
                    "hub layout has a slot collision: " + member);
        }
    }
}
