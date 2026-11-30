package com.argutus.companies.gui;

import com.argutus.companies.model.Loan;
import com.argutus.companies.model.LoanApplication;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pre-deploy NEW-2 (1.3.7): the borrower screen's pending-confirmation
 * row used to run a bare counter from slot 27 over every matching
 * application — with 19+ pending it overwrote the screen's fixed
 * buttons, lost buttons under the footer, and wrote outside the
 * 54-slot inventory. The row now pages inside slots 27-44 on the pure
 * window pinned here: applications stay whole (a confirm and its
 * capital-waiver button never split across pages), and a page past
 * the end clamps to the last page. The text leg signs/waives any
 * application by short ID, uncapped — the row now reaches them all.
 */
class BorrowerConfirmRowTest {

    private static List<Integer> counts(int... sizes) {
        List<Integer> out = new ArrayList<>();
        for (int s : sizes) {
            out.add(s);
        }
        return out;
    }

    private static List<Integer> singles(int n) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(1);
        }
        return out;
    }

    @Test
    void emptyRowHasOneEmptyPage() {
        assertArrayEquals(new int[]{0, 0, 0}, Menus.confirmRowRange(List.of(), 0));
        assertArrayEquals(new int[]{0, 0, 0}, Menus.confirmRowRange(List.of(), 3));
    }

    @Test
    void exactlyFullRowIsOnePage() {
        assertArrayEquals(new int[]{0, 18, 0}, Menus.confirmRowRange(singles(18), 0));
    }

    @Test
    void nineteenthApplicationPagesInsteadOfOverwriting() {
        // The pre-fix failure: 19 pending confirmations reached the
        // fixed buttons at 45-47. Now 18 fill page 0 and the 19th
        // sits alone on page 1.
        assertArrayEquals(new int[]{0, 18, 0}, Menus.confirmRowRange(singles(19), 0));
        assertArrayEquals(new int[]{18, 19, 1}, Menus.confirmRowRange(singles(19), 1));
    }

    @Test
    void waiverPairsNeverSplitAcrossPages() {
        // Ten applications carrying a waiver button each = 20 buttons:
        // nine whole applications (18 buttons) on page 0, one on page 1.
        List<Integer> pairs = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            pairs.add(2);
        }
        assertArrayEquals(new int[]{0, 9, 0}, Menus.confirmRowRange(pairs, 0));
        assertArrayEquals(new int[]{9, 10, 1}, Menus.confirmRowRange(pairs, 1));
    }

    @Test
    void pagePastTheEndClampsToTheLastPage() {
        assertArrayEquals(new int[]{18, 19, 1}, Menus.confirmRowRange(singles(19), 99));
        assertArrayEquals(new int[]{0, 5, 0}, Menus.confirmRowRange(singles(5), -2));
    }

    @Test
    void everyWindowStaysInsideTheRow() {
        List<Integer> mixed = counts(2, 1, 2, 2, 1, 1, 2, 1, 2, 2, 1, 2, 1, 1, 2, 1, 2, 2, 1, 2, 1, 1);
        for (int page = 0; page < 6; page++) {
            int[] r = Menus.confirmRowRange(mixed, page);
            int used = 0;
            for (int i = r[0]; i < r[1]; i++) {
                used += mixed.get(i);
            }
            assertTrue(used <= Menus.CONFIRM_ROW_BUTTONS, "page " + page + " uses " + used + " buttons");
            assertTrue(r[1] > r[0], "page " + page + " is not empty");
        }
        // The windows tile the whole list: last page ends at the end.
        int[] last = Menus.confirmRowRange(mixed, 99);
        assertEquals(mixed.size(), last[1]);
    }

    private static LoanApplication app(Loan.PartyType type, Loan.CollateralType collateral,
                                       String ref, boolean waiverRecorded) {
        LoanApplication a = new LoanApplication(UUID.randomUUID(), UUID.randomUUID(), type,
                UUID.randomUUID(), "borrower", 100, 0.01, 10, collateral, ref, 0, "test", 0L);
        a.setCapitalWaiver(waiverRecorded);
        return a;
    }

    @Test
    void capitalWaiverOfferedOnlyForUnwaivedFactionCapitalClaims() {
        assertTrue(Menus.capitalWaiverOffered(
                app(Loan.PartyType.FACTION, Loan.CollateralType.CLAIM, "capital:HQ", false)));
        // Waiver already recorded — nothing left to offer.
        assertFalse(Menus.capitalWaiverOffered(
                app(Loan.PartyType.FACTION, Loan.CollateralType.CLAIM, "capital:HQ", true)));
        // Not a faction borrower.
        assertFalse(Menus.capitalWaiverOffered(
                app(Loan.PartyType.COMPANY, Loan.CollateralType.CLAIM, "capital:HQ", false)));
        // Not a claim pledge, or not the capital claim.
        assertFalse(Menus.capitalWaiverOffered(
                app(Loan.PartyType.FACTION, Loan.CollateralType.NONE, "capital:HQ", false)));
        assertFalse(Menus.capitalWaiverOffered(
                app(Loan.PartyType.FACTION, Loan.CollateralType.CLAIM, "plot:12", false)));
        assertFalse(Menus.capitalWaiverOffered(
                app(Loan.PartyType.FACTION, Loan.CollateralType.CLAIM, null, false)));
    }
}
