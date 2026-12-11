package com.argutus.companies.gui;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** SPEC 30 (1.3.28): the charter rent/tax-farm tile rides the member hub. */
class CharterHistoryGuiTest {

    @Test
    void memberHubCarriesCharterHistoryTile() {
        assertEquals(36, Menus.hubSlots(true, false, true).get("charter-history"));
        assertEquals(36, Menus.hubSlots(true, false, false).get("charter-history"));
    }

    @Test
    void guestHubHasNoCharterHistoryTile() {
        assertFalse(Menus.hubSlots(false, false, false).containsKey("charter-history"));
        assertFalse(Menus.hubSlots(false, true, false).containsKey("charter-history"));
    }

    @Test
    void hubSlotsStayUnique() {
        for (Map<String, Integer> slots : java.util.List.of(
                Menus.hubSlots(false, false, false), Menus.hubSlots(false, true, false),
                Menus.hubSlots(true, false, true), Menus.hubSlots(true, false, false))) {
            assertEquals(slots.size(), new java.util.HashSet<>(slots.values()).size());
        }
    }
}
