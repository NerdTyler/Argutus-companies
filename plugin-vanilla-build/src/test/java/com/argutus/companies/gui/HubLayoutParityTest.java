package com.argutus.companies.gui;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 13A/16 interface parity, pinned on the hub layout data
 * (Menus.hubSlots — the exact slots screenHub renders). The contracts
 * board is a public surface: the text board (/company contract list)
 * reads the shared contract store to anyone, member or not, so BOTH
 * hub branches must offer its entry point. Regression pinned here:
 * 1.3.3 placed the Contracts board button only in the member branch,
 * leaving a company-less player (e.g. a faction leader whose own
 * Director posts the contracts) with no GUI path to the board.
 */
class HubLayoutParityTest {

    @Test
    void companylessHubOffersContractsBoard() {
        assertEquals(23, Menus.hubSlots(false, false, false).get("open:contracts"));
        assertEquals(23, Menus.hubSlots(false, true, false).get("open:contracts"));
    }

    @Test
    void memberHubOffersContractsBoard() {
        assertEquals(23, Menus.hubSlots(true, false, true).get("open:contracts"));
        assertEquals(23, Menus.hubSlots(true, false, false).get("open:contracts"));
    }

    @Test
    void contractsParityAcrossBranches() {
        Integer guest = Menus.hubSlots(false, false, false).get("open:contracts");
        Integer member = Menus.hubSlots(true, false, true).get("open:contracts");
        assertEquals(member, guest,
                "contracts board must sit at the same hub slot for members and non-members");
    }

    @Test
    void publicSurfacesReachableWithoutCompany() {
        Map<String, Integer> guest = Menus.hubSlots(false, false, false);
        assertTrue(guest.containsKey("open:contracts"));
        assertTrue(guest.containsKey("open:picker-browse"));
        assertTrue(guest.containsKey("openbank"));
        assertTrue(guest.containsKey("openmarket"));
    }

    @Test
    void memberOnlyActionsStayMemberOnly() {
        Map<String, Integer> guest = Menus.hubSlots(false, true, false);
        assertFalse(guest.containsKey("open:treasury"));
        assertFalse(guest.containsKey("open:governance"));
        assertFalse(guest.containsKey("open:industry"));
        assertFalse(guest.containsKey("leave"));
    }

    @Test
    void conditionalButtonsFollowTheirFlags() {
        assertFalse(Menus.hubSlots(false, false, false).containsKey("accept-invite"));
        assertEquals(22, Menus.hubSlots(false, true, false).get("accept-invite"));
        assertFalse(Menus.hubSlots(true, false, true).containsKey("leave"));
        assertEquals(33, Menus.hubSlots(true, false, false).get("leave"));
    }

    @Test
    void noTwoButtonsShareASlot() {
        List<Map<String, Integer>> layouts = List.of(
                Menus.hubSlots(false, false, false), Menus.hubSlots(false, true, false),
                Menus.hubSlots(true, false, true), Menus.hubSlots(true, false, false));
        for (Map<String, Integer> layout : layouts) {
            assertEquals(layout.size(), new HashSet<>(layout.values()).size(),
                    "hub layout has a slot collision: " + layout);
        }
    }
}
