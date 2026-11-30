package com.argutus.companies.command;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V-17 (SPEC 19.12/F1 parity): text market buy/sell is quote-and-confirm
 * like the GUI (and like the text delist already was). The grammar gains
 * a trailing "confirm"; the parse is pinned here so the quote run and
 * the confirm run resolve to the identical trade.
 */
class MarketTradeParseTest {

    @Test
    void plainTradeDefaultsToSelfNoConfirm() {
        CompanyCommand.TradeParse p = CompanyCommand.parseTradeArgs(
                new String[]{"market", "buy", "Acme", "10"});
        assertFalse(p.confirm());
        assertEquals("self", p.mode());
        assertEquals("10", p.sharesToken());
        assertEquals("Acme", p.companyName());
    }

    @Test
    void multiWordCompanyAndMode() {
        CompanyCommand.TradeParse p = CompanyCommand.parseTradeArgs(
                new String[]{"market", "sell", "Acme Corp", "25", "company"});
        assertFalse(p.confirm());
        assertEquals("company", p.mode());
        assertEquals("25", p.sharesToken());
        assertEquals("Acme Corp", p.companyName());
    }

    @Test
    void confirmSuffixWithAndWithoutMode() {
        CompanyCommand.TradeParse bare = CompanyCommand.parseTradeArgs(
                new String[]{"market", "buy", "Acme", "10", "confirm"});
        assertTrue(bare.confirm());
        assertEquals("self", bare.mode());
        assertEquals("Acme", bare.companyName());

        CompanyCommand.TradeParse moded = CompanyCommand.parseTradeArgs(
                new String[]{"market", "buy", "Acme", "10", "faction", "confirm"});
        assertTrue(moded.confirm());
        assertEquals("faction", moded.mode());
        assertEquals("10", moded.sharesToken());
        assertEquals("Acme", moded.companyName());
    }

    @Test
    void quoteAndConfirmRunsParseIdentically() {
        CompanyCommand.TradeParse quote = CompanyCommand.parseTradeArgs(
                new String[]{"market", "sell", "Acme Corp", "7", "company"});
        CompanyCommand.TradeParse confirm = CompanyCommand.parseTradeArgs(
                new String[]{"market", "sell", "Acme Corp", "7", "company", "confirm"});
        assertEquals(quote.mode(), confirm.mode());
        assertEquals(quote.sharesToken(), confirm.sharesToken());
        assertEquals(quote.companyName(), confirm.companyName());
    }

    @Test
    void tooShortIsRejected() {
        assertNull(CompanyCommand.parseTradeArgs(new String[]{"market", "buy", "Acme"}));
        assertNull(CompanyCommand.parseTradeArgs(new String[]{"market", "buy", "confirm"}));
        assertNull(CompanyCommand.parseTradeArgs(new String[]{"market", "buy"}));
    }
}
