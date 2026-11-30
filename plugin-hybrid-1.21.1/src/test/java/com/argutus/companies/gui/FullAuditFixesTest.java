package com.argutus.companies.gui;

import com.argutus.companies.model.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full-audit fix wave (1.3.8): the pure seams behind the GUI fixes,
 * pinned the way BorrowerConfirmRowTest pins the confirm row. The
 * text-leg and completion fixes of the same wave (V-03, V-04, V-06,
 * V-07, V-10, V-11) live in CompanyCommand and are covered by the
 * re-audit; the two bounded-region renders and the member screen's
 * Fire render are pure decisions and are pinned here.
 */
class FullAuditFixesTest {

    // V-05: the borrower screen's loans page at 27 (slots 0-26) so
    // the pending-confirmation row (27-44) can never overwrite them.
    // The pre-fix failure: pageSlice's 45 rendered loans 28-45 under
    // the row, and page 2 started at 46 — those loans showed nowhere.
    @Test
    void borrowerLoansPageInsideTheirRegion() {
        assertArrayEquals(new int[]{0, 27, 0}, Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, 0));
        assertArrayEquals(new int[]{27, 45, 1}, Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, 1));
        // Every loan is reachable exactly once across the two pages.
        int[] p0 = Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, 0);
        int[] p1 = Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, 1);
        assertTrue(p0[1] == p1[0] && p1[1] == 45);
    }

    @Test
    void windowClampsPastTheEndAndBeforeTheStart() {
        assertArrayEquals(new int[]{27, 45, 1}, Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, 99));
        assertArrayEquals(new int[]{0, 27, 0}, Menus.windowRange(45, Menus.BORROWER_LOAN_PAGE, -3));
        assertArrayEquals(new int[]{0, 0, 0}, Menus.windowRange(0, Menus.BORROWER_LOAN_PAGE, 0));
        assertArrayEquals(new int[]{0, 5, 0}, Menus.windowRange(5, Menus.BORROWER_LOAN_PAGE, 0));
    }

    // V-09: the portfolio pages at 36 (slots 9-44); the 37th holding
    // used to vanish while the total line still summed it.
    @Test
    void portfolioPagesPastTheThirtySixth() {
        assertArrayEquals(new int[]{0, 36, 0}, Menus.windowRange(40, Menus.PORTFOLIO_PAGE, 0));
        assertArrayEquals(new int[]{36, 40, 1}, Menus.windowRange(40, Menus.PORTFOLIO_PAGE, 1));
        assertArrayEquals(new int[]{0, 36, 0}, Menus.windowRange(36, Menus.PORTFOLIO_PAGE, 0));
    }

    // V-02: Fire renders exactly where CompanyManager.fire would
    // accept it — board targets are CEO-only, the CEO never renders,
    // and neither do employees, outsiders, or oneself.
    @Test
    void fireOfferedMirrorsTheManagerRule() {
        // The pre-fix over-offer: a board viewer, a board target.
        assertFalse(Menus.fireOffered(Role.BOARD, Role.BOARD, false));
        // The CEO may fire a board member; anyone board+ an employee.
        assertTrue(Menus.fireOffered(Role.CEO, Role.BOARD, false));
        assertTrue(Menus.fireOffered(Role.BOARD, Role.EMPLOYEE, false));
        assertTrue(Menus.fireOffered(Role.CEO, Role.EMPLOYEE, false));
        // Never the CEO, never oneself, never for lesser viewers.
        assertFalse(Menus.fireOffered(Role.CEO, Role.CEO, false));
        assertFalse(Menus.fireOffered(Role.CEO, Role.EMPLOYEE, true));
        assertFalse(Menus.fireOffered(Role.EMPLOYEE, Role.EMPLOYEE, false));
        assertFalse(Menus.fireOffered(null, Role.EMPLOYEE, false));
        assertFalse(Menus.fireOffered(Role.BOARD, null, false));
    }
}
