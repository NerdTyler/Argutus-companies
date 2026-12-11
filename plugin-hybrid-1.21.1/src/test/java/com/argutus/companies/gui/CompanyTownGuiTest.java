package com.argutus.companies.gui;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * SPEC 27 (1.3.25): the company-towns tile rides the member hub
 * (CEO-enabled, others CEO-only lore) and never the guest hub —
 * a company town needs a company.
 */
class CompanyTownGuiTest {

    @Test
    void memberHubCarriesCompanyTownsTile() {
        assertEquals(27, Menus.hubSlots(true, false, true).get("company-towns"));
        assertEquals(27, Menus.hubSlots(true, false, false).get("company-towns"));
    }

    @Test
    void guestHubHasNoCompanyTownsTile() {
        assertFalse(Menus.hubSlots(false, false, false).containsKey("company-towns"));
        assertFalse(Menus.hubSlots(false, true, false).containsKey("company-towns"));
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
