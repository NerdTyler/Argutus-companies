package com.argutus.companies.gui;

import com.argutus.companies.CompanyManager;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import com.argutus.companies.model.Role;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.3.10 GUI-flow audit fixes — the pins for the four LARGE findings
 * and the pure seams behind the SMALL ones.
 *
 * L1 (chat capture): a prompt resolves a line as ACCEPT / CANCEL /
 * EXPIRED by the pure Prompts.outcome table — expiry beats the text,
 * the cancel word beats acceptance — and every prompt carries a
 * 120-second expiry, so a fumbled or abandoned prompt can never
 * strand the player out of the GUI it came from.
 *
 * L2 (offline member actions): CompanyManager carries UUID
 * overloads of fire / boardAdd / boardRemove / pushoutCall, so the
 * GUI acts on the member's RECORD whether or not they are online;
 * the Player overloads the text leg calls stay in place.
 *
 * L3 (state door): the no-company hub branch carries the state
 * picker at the same slot as the member branch.
 *
 * L4 (borrower footer): the borrower screen's fixed chrome lives in
 * borrowerSlots — all distinct, and the loan pager's Previous arrow
 * (50) can never again overwrite Apply for a loan (45).
 */
class GuiFlowFixesTest {

    // ---------- L1: chat-capture resolution ----------

    @Test
    void promptsCarryARealExpiry() {
        assertEquals(120_000L, Prompts.EXPIRY_MILLIS);
        assertTrue(Prompts.EXPIRY_MILLIS > 0);
    }

    @Test
    void promptOutcomeAcceptsOrdinaryTextBeforeExpiry() {
        assertEquals(Prompts.Outcome.ACCEPT, Prompts.outcome(1_000L, "250", 500L));
        assertEquals(Prompts.Outcome.ACCEPT, Prompts.outcome(1_000L, "First Bank", 1_000L));
    }

    @Test
    void promptOutcomeCancelWordCancels() {
        assertEquals(Prompts.Outcome.CANCEL, Prompts.outcome(1_000L, "cancel", 500L));
        assertEquals(Prompts.Outcome.CANCEL, Prompts.outcome(1_000L, "  Cancel  ", 500L));
    }

    @Test
    void promptOutcomeExpiryBeatsEvenTheCancelWord() {
        assertEquals(Prompts.Outcome.EXPIRED, Prompts.outcome(1_000L, "cancel", 1_001L));
        assertEquals(Prompts.Outcome.EXPIRED, Prompts.outcome(1_000L, "250", 2_000L));
    }

    // ---------- L2: member actions act on the record ----------

    private static Method uuidOverload(String name) throws Exception {
        return CompanyManager.class.getMethod(name, Player.class, Company.class, UUID.class);
    }

    @Test
    void memberActionsHaveUuidOverloads() throws Exception {
        for (String name : List.of("fire", "boardAdd", "boardRemove", "pushoutCall")) {
            Method m = uuidOverload(name);
            assertNotNull(m, name);
            assertEquals(String.class, m.getReturnType(), name);
        }
    }

    @Test
    void memberActionsKeepThePlayerOverloadsTheTextLegCalls() throws Exception {
        for (String name : List.of("fire", "boardAdd", "boardRemove", "pushoutCall")) {
            assertNotNull(CompanyManager.class.getMethod(name, Player.class, Company.class, Player.class), name);
        }
    }

    // ---------- L3: state door in the no-company hub ----------

    @Test
    void guestHubCarriesTheStateDoorAtTheMemberSlot() {
        Map<String, Integer> guest = Menus.hubSlots(false, false, false);
        Map<String, Integer> member = Menus.hubSlots(true, false, false);
        assertEquals(31, guest.get("open:picker-state"));
        assertEquals(member.get("open:picker-state"), guest.get("open:picker-state"));
    }

    @Test
    void guestHubHasNoSlotCollisions() {
        Map<String, Integer> guest = Menus.hubSlots(false, true, false);
        assertEquals(guest.size(), new HashSet<>(guest.values()).size());
    }

    // ---------- L4: borrower chrome can never collide ----------

    @Test
    void borrowerSlotsAreAllDistinct() {
        Map<String, Integer> slots = Menus.borrowerSlots();
        assertEquals(slots.size(), new HashSet<>(slots.values()).size());
    }

    @Test
    void loanPagerNeverOverwritesApply() {
        Map<String, Integer> slots = Menus.borrowerSlots();
        assertEquals(45, slots.get("apply"));
        assertEquals(50, slots.get("loansPrev"));
        assertFalse(slots.get("apply").equals(slots.get("loansPrev")));
        assertFalse(slots.get("apply").equals(slots.get("confirmPrev")));
        assertEquals(49, slots.get("back"));
    }

    // ---------- S1: paging seams ----------

    @Test
    void hasNextPageTruthTable() {
        assertFalse(Menus.hasNextPage(0, 45, 0));
        assertFalse(Menus.hasNextPage(0, 45, 45));
        assertTrue(Menus.hasNextPage(0, 45, 46));
        assertFalse(Menus.hasNextPage(1, 45, 90));
        assertTrue(Menus.hasNextPage(1, 45, 91));
        assertFalse(Menus.hasNextPage(0, 27, 27));
        assertTrue(Menus.hasNextPage(0, 27, 28));
    }

    @Test
    void clampPageTruthTable() {
        assertEquals(0, Menus.clampPage(5, 0, 45));
        assertEquals(1, Menus.clampPage(5, 46, 45));
        assertEquals(0, Menus.clampPage(-1, 100, 45));
        assertEquals(1, Menus.clampPage(1, 100, 45));
        assertEquals(2, Menus.clampPage(2, 100, 45));
    }

    // ---------- Tail fix 1.3.11: NEW-1 footer arrow + S2 loan return ----------

    @Test
    void nextArrowShownTruthTable() {
        // An unnoted screen keeps the historical always-render.
        assertTrue(Menus.nextArrowShown(-1, 0, 45));
        // A screen that notes an EMPTY list (the loan detail and the
        // market company page, re-audit NEW-1) draws no arrow at all.
        assertFalse(Menus.nextArrowShown(0, 0, 45));
        // A noted list shows the arrow exactly when a next page exists.
        assertFalse(Menus.nextArrowShown(45, 0, 45));
        assertTrue(Menus.nextArrowShown(46, 0, 45));
        assertFalse(Menus.nextArrowShown(90, 1, 45));
        assertTrue(Menus.nextArrowShown(91, 1, 45));
    }

    @Test
    void loanReturnPrefersTheExactParentHolder() {
        MenuHolder parent = new MenuHolder("bank-book");
        parent.page = 2;
        MenuHolder loan = new MenuHolder("bank-loan");
        loan.parent = parent;
        MenuHolder back = Menus.loanReturn(loan, UUID.randomUUID());
        // Identity, not a copy: the parent's page rides along.
        org.junit.jupiter.api.Assertions.assertSame(parent, back);
        assertEquals(2, back.page);
    }

    @Test
    void loanReturnFallsBackToTheBorrowerPageWhenColdOpened() {
        MenuHolder loan = new MenuHolder("bank-loan");
        UUID bank = UUID.randomUUID();
        MenuHolder back = Menus.loanReturn(loan, bank);
        assertEquals("borrower", back.screen);
        assertEquals(bank, back.companyId);
        assertNull(Menus.loanReturn(new MenuHolder("bank-loan"), null).companyId);
    }

    // ---------- S3: contract detail render gates ----------

    @Test
    void contractConfirmOfferedOnlyToPosterWithCompletionRequested() {
        assertTrue(Menus.contractConfirmOffered(Contract.State.ACCEPTED, true, true));
        assertFalse(Menus.contractConfirmOffered(Contract.State.ACCEPTED, true, false));
        assertFalse(Menus.contractConfirmOffered(Contract.State.ACCEPTED, false, true));
        assertFalse(Menus.contractConfirmOffered(Contract.State.OPEN, true, true));
    }

    @Test
    void contractCancelOfferedOnlyToPosterWhileCancellable() {
        assertTrue(Menus.contractCancelOffered(Contract.State.OPEN, true));
        assertTrue(Menus.contractCancelOffered(Contract.State.ACCEPTED, true));
        assertFalse(Menus.contractCancelOffered(Contract.State.OPEN, false));
        assertFalse(Menus.contractCancelOffered(Contract.State.COMPLETED, true));
        assertFalse(Menus.contractCancelOffered(Contract.State.CANCELLED, true));
    }

    // ---------- S8: role-gated renders ----------

    @Test
    void industryActionOfferedToCeoOnly() {
        assertTrue(Menus.industryActionOffered(Role.CEO));
        assertFalse(Menus.industryActionOffered(Role.BOARD));
        assertFalse(Menus.industryActionOffered(Role.EMPLOYEE));
        assertFalse(Menus.industryActionOffered(null));
    }

    @Test
    void bankOfficerActionsOfferedToBoardAndUp() {
        assertTrue(Menus.bankOfficerActionsOffered(Role.CEO));
        assertTrue(Menus.bankOfficerActionsOffered(Role.BOARD));
        assertFalse(Menus.bankOfficerActionsOffered(Role.EMPLOYEE));
        assertFalse(Menus.bankOfficerActionsOffered(null));
    }

    // ---------- S9: wizard readiness + poster cycle ----------

    @Test
    void postReadinessTracksRewardAndCargo() {
        Menus.ContractWizard w = new Menus.ContractWizard();
        assertFalse(Menus.postReady(w));
        assertEquals(List.of("set a reward", "set the cargo (item and amount)"), Menus.postMissing(w));
        w.reward = 100;
        assertFalse(Menus.postReady(w));
        assertEquals(List.of("set the cargo (item and amount)"), Menus.postMissing(w));
        w.item = "IRON_ORE";
        w.amount = 5;
        assertTrue(Menus.postReady(w));
        assertTrue(Menus.postMissing(w).isEmpty());
        w.kind = Contract.Kind.SERVICE;
        w.item = null;
        w.amount = 0;
        assertTrue(Menus.postReady(w));
    }

    @Test
    void posterCycleSkipsTypesThePlayerDoesNotHave() {
        assertTrue(Menus.posterTypeAvailable(Contract.PosterType.PLAYER, false, false));
        assertFalse(Menus.posterTypeAvailable(Contract.PosterType.COMPANY, false, true));
        assertTrue(Menus.posterTypeAvailable(Contract.PosterType.COMPANY, true, false));
        assertFalse(Menus.posterTypeAvailable(Contract.PosterType.FACTION, true, false));
        assertEquals(Contract.PosterType.PLAYER,
                Menus.nextPosterType(Contract.PosterType.PLAYER, false, false));
        assertEquals(Contract.PosterType.COMPANY,
                Menus.nextPosterType(Contract.PosterType.PLAYER, true, false));
        assertEquals(Contract.PosterType.PLAYER,
                Menus.nextPosterType(Contract.PosterType.COMPANY, true, false));
        assertEquals(Contract.PosterType.FACTION,
                Menus.nextPosterType(Contract.PosterType.COMPANY, true, true));
        assertEquals(Contract.PosterType.PLAYER,
                Menus.nextPosterType(Contract.PosterType.FACTION, true, true));
    }

    // ---------- S7: market nominee picker purpose ----------

    @Test
    void marketNomineePurposeRoundTrips() {
        assertEquals("mk-control:company", Menus.marketNomineePurpose(true, "company"));
        assertEquals("mk-board:self", Menus.marketNomineePurpose(false, null));
        assertArrayEquals(new String[]{"control", "company"}, Menus.marketNominee("mk-control:company"));
        assertArrayEquals(new String[]{"board", "faction"}, Menus.marketNominee("mk-board:faction"));
        assertNull(Menus.marketNominee("invite"));
        assertNull(Menus.marketNominee(null));
    }
}
