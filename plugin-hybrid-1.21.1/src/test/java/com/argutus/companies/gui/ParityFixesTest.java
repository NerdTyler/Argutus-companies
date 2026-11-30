package com.argutus.companies.gui;

import com.argutus.companies.model.Loan;
import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 13A/16/18.12 interface parity, 1.3.5: the pure decisions behind
 * the fixed GUI legs, pinned the same way HubLayoutParityTest pins the
 * hub layout. Each test names the text leg it now matches.
 */
class ParityFixesTest {

    // V-02: the bank screen promises "Approve / counter / decline" and
    // the text leg has bank approve|counter|decline — the application
    // item must carry all three decisions.
    @Test
    void bankAppClickModes() {
        assertEquals("approve", Menus.bankAppClick(false, ClickType.LEFT));
        assertEquals("counter", Menus.bankAppClick(false, ClickType.RIGHT));
        assertEquals("counter", Menus.bankAppClick(false, ClickType.MIDDLE));
        assertEquals("decline", Menus.bankAppClick(true, ClickType.LEFT));
        assertEquals("decline", Menus.bankAppClick(true, ClickType.SHIFT_LEFT));
        assertEquals("decline", Menus.bankAppClick(true, ClickType.RIGHT));
    }

    // V-05: a faction borrower id matches neither the player's UUID nor
    // their company id — the borrower screen must still show the
    // faction's pending applications (BankManager.authorizeBorrower
    // accepts faction signers, and the wizard offers faction borrowing).
    @Test
    void borrowerAppVisibilityCoversFactionBorrowers() {
        UUID player = UUID.randomUUID();
        UUID company = UUID.randomUUID();
        UUID faction = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        assertTrue(Menus.borrowerAppVisible(Loan.PartyType.PLAYER, player, player, company, faction));
        assertTrue(Menus.borrowerAppVisible(Loan.PartyType.COMPANY, company, player, company, faction));
        assertTrue(Menus.borrowerAppVisible(Loan.PartyType.FACTION, faction, player, company, faction));
        // A faction id only matches when the borrower TYPE is faction:
        assertFalse(Menus.borrowerAppVisible(Loan.PartyType.COMPANY, faction, player, company, faction));
        // Someone else's application never shows:
        assertFalse(Menus.borrowerAppVisible(Loan.PartyType.FACTION, other, player, company, faction));
        assertFalse(Menus.borrowerAppVisible(Loan.PartyType.FACTION, faction, player, company, null));
        assertFalse(Menus.borrowerAppVisible(Loan.PartyType.COMPANY, other, player, null, faction));
    }

    // V-06: "0 disables payday" — the wage prompt accepts 0 exactly like
    // wage set 0; every money-moving prompt stays positive-only.
    @Test
    void wagePromptAcceptsZeroOthersStayPositive() {
        assertTrue(Menus.amountAccepted(0, true));
        assertFalse(Menus.amountAccepted(0, false));
        assertFalse(Menus.amountAccepted(-1, true));
        assertFalse(Menus.amountAccepted(-1, false));
        assertTrue(Menus.amountAccepted(250, true));
        assertTrue(Menus.amountAccepted(250, false));
    }

    // V-09: the browse picker is the text company list's twin (own
    // company included); state/spy/mole pickers exclude your own.
    @Test
    void pickerMembershipByPurpose() {
        assertTrue(Menus.pickerIncludesOwn("browse"));
        assertTrue(Menus.pickerIncludesOwn(null));
        assertFalse(Menus.pickerIncludesOwn("state"));
        assertFalse(Menus.pickerIncludesOwn("spy"));
        assertFalse(Menus.pickerIncludesOwn("mole"));
    }

    // V-12: the loan-apply bank picker pages at 18 (slots 9-26) instead
    // of silently dropping every bank past the eighteenth.
    // 1.3.10 (audit S1): a page past the end now CLAMPS to the last
    // page like pageSlice does — the old pin asserted the empty
    // sublist, which was exactly the blank-grid landing S1 removes.
    @Test
    void bankPickerPagesAtEighteen() {
        List<Integer> banks = IntStream.range(0, 40).boxed().toList();
        assertEquals(18, Menus.bankPickerSlice(banks, 0).size());
        assertEquals(18, Menus.bankPickerSlice(banks, 1).size());
        assertEquals(4, Menus.bankPickerSlice(banks, 2).size());
        assertEquals(4, Menus.bankPickerSlice(banks, 3).size());
        assertEquals(36, Menus.bankPickerSlice(banks, 3).get(0));
        assertEquals(0, Menus.bankPickerSlice(banks, -1).get(0));
        assertEquals(36, Menus.bankPickerSlice(banks, 2).get(0));
    }

    // V-15: the state screen prints the caller's real rank (the manager
    // gates tenancy at Officer+); rank 0/1 are never labelled Officer+.
    @Test
    void factionRankLabelsAreReal() {
        assertEquals("Leader", Menus.factionRankLabel(3));
        assertEquals("Officer+", Menus.factionRankLabel(2));
        assertEquals("Member", Menus.factionRankLabel(1));
        assertEquals("Recruit", Menus.factionRankLabel(0));
        assertEquals("Not a member", Menus.factionRankLabel(-1));
    }
}
