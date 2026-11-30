package com.argutus.companies.command;

import com.argutus.companies.model.Loan;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-audit N-1 (1.3.9): bank admin's two enumerable-token
 * positions completed wrongly in 1.3.8 — setnpc offered company
 * names at EVERY depth ≥4, so its trailing on|off position (the
 * parser reads the last token as the flag) over-offered companies
 * and never offered on|off; forcestate offered nothing at its
 * state position, though the parser accepts Loan.State names
 * there. The completer's fixed-token decision is pure
 * (CompanyCommand.bankAdminFixedTokens) and pinned here; null
 * means the position is data-driven (company names / loan ids),
 * which the completer fills from the live stores.
 */
class BankAdminCompletionTest {

    // setnpc: at the company name's first word (full-command
    // args.length == 4) the position is data-driven — the
    // completer offers company names, no fixed tokens.
    @Test
    void setnpcCompanyPositionIsDataDriven() {
        assertNull(CompanyCommand.bankAdminFixedTokens("setnpc", 4));
    }

    // setnpc: past the name's first word the parser's remainder
    // is still the company, but the completer follows the market
    // npctrader discrimination — the trailing on|off completes.
    @Test
    void setnpcTrailingPositionOffersOnOff() {
        assertEquals(List.of("on", "off"), CompanyCommand.bankAdminFixedTokens("setnpc", 5));
        assertEquals(List.of("on", "off"), CompanyCommand.bankAdminFixedTokens("setnpc", 6));
    }

    // forcestate: at the loan-id position (args.length == 4) the
    // position is data-driven — loan ids, no fixed tokens.
    @Test
    void forcestateLoanPositionIsDataDriven() {
        assertNull(CompanyCommand.bankAdminFixedTokens("forcestate", 4));
    }

    // forcestate: at the state position (args.length == 5) the
    // completer offers exactly the names the parser accepts
    // through Loan.State.valueOf, in enum order.
    @Test
    void forcestateStatePositionOffersEveryLoanState() {
        List<String> states = CompanyCommand.bankAdminFixedTokens("forcestate", 5);
        assertEquals(Loan.State.values().length, states.size());
        for (Loan.State s : Loan.State.values()) {
            assertTrue(states.contains(s.name()), s.name());
            assertEquals(s, Loan.State.valueOf(states.get(s.ordinal())));
        }
    }

    // forcestate: beyond the state position there is nothing the
    // parser reads — no fixed tokens.
    @Test
    void forcestateBeyondTheStatePositionOffersNothing() {
        assertNull(CompanyCommand.bankAdminFixedTokens("forcestate", 6));
    }

    // The helper serves only the two named subcommands; every
    // other bank-admin verb falls through to its data-driven
    // positions untouched.
    @Test
    void unrelatedSubcommandsHaveNoFixedTokens() {
        assertNull(CompanyCommand.bankAdminFixedTokens("freeze", 5));
        assertNull(CompanyCommand.bankAdminFixedTokens("execute", 5));
        assertNull(CompanyCommand.bankAdminFixedTokens("ceiling", 4));
    }
}
