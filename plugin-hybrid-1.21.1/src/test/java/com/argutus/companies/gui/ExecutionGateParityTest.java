package com.argutus.companies.gui;

import com.argutus.companies.model.Role;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-audit N-01/N-02 (1.3.6) and pre-deploy NEW-1 (1.3.7): wage and
 * dividend policy are bare-field mutations with no manager method —
 * both legs set the field directly — so the gate each text case
 * enforces at execution is pinned here as the predicate the GUI
 * handlers consult at the act (dispatch and prompt callback), not
 * only at render. Disband's gate lives in the manager
 * (CompanyManager.disbandByCeo); its predicate mirrors it for the
 * dispatch-time check. Each test names the text leg it matches.
 */
class ExecutionGateParityTest {

    // N-01: text `wage set` refuses anyone below BOARD with "Only the
    // CEO and board set wages." (CompanyCommand, case "wage") — the
    // GUI wage handler applies the identical rule at execution.
    @Test
    void wageGateMatchesTextRule() {
        assertFalse(Menus.wageAllowed(null));
        assertFalse(Menus.wageAllowed(Role.EMPLOYEE));
        assertTrue(Menus.wageAllowed(Role.BOARD));
        assertTrue(Menus.wageAllowed(Role.CEO));
    }

    // N-02: text `market dividend` refuses anyone but the CEO with
    // "Only the CEO sets the dividend policy." (CompanyCommand, case
    // "dividend") — the GUI mk-dividend handler applies the identical
    // rule at execution.
    @Test
    void dividendGateMatchesTextRule() {
        assertFalse(Menus.dividendAllowed(null));
        assertFalse(Menus.dividendAllowed(Role.EMPLOYEE));
        assertFalse(Menus.dividendAllowed(Role.BOARD));
        assertTrue(Menus.dividendAllowed(Role.CEO));
    }

    // NEW-1: text `disband` refuses anyone but the CEO with "Only the
    // CEO can disband the company." (CompanyCommand, case "disband") —
    // the GUI disband handler applies the identical rule at dispatch,
    // and its confirm callback runs the manager gate
    // (CompanyManager.disbandByCeo) itself.
    @Test
    void disbandGateMatchesTextRule() {
        assertFalse(Menus.disbandAllowed(null));
        assertFalse(Menus.disbandAllowed(Role.EMPLOYEE));
        assertFalse(Menus.disbandAllowed(Role.BOARD));
        assertTrue(Menus.disbandAllowed(Role.CEO));
    }
}
