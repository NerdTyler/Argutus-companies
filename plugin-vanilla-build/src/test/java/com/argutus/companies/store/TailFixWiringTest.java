package com.argutus.companies.store;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pre-migration tail (cross1 re-audit carry): the manager-level
 * wiring of S2 / N1 / N2, pinned at source level the way the repo
 * pins its Bukkit-bound surfaces - the behaviours themselves are
 * pinned in SharedRecordStoreTest / CrossServerMathTest, these
 * pins prove the managers actually route through them.
 */
class TailFixWiringTest {

    private static String source(String rel) throws IOException {
        return Files.readString(Path.of("src/main/java/com/argutus/companies", rel));
    }

    /** The slice of one method: from its signature to the next
     *  method declaration at the same indent. */
    private static String methodSlice(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "method not found: " + signature);
        int end = source.length();
        for (String kw : new String[]{"\n    public ", "\n    private ", "\n    protected "}) {
            int i = source.indexOf(kw, start + signature.length());
            if (i >= 0 && i < end) {
                end = i;
            }
        }
        return source.substring(start, end);
    }

    // N1: setHq refuses in degraded mode, before any mutation.
    @Test
    void setHqRefusesDegradedBeforeMutating() throws IOException {
        String slice = methodSlice(source("CompanyManager.java"), "public String setHq");
        int refusal = slice.indexOf("sharedRefusalOrNull()");
        int mutation = slice.indexOf("co.setHqKey(key)");
        assertTrue(refusal >= 0, "setHq carries no degraded refusal");
        assertTrue(mutation > refusal, "the refusal must precede the HQ mutation");
    }

    // N2: refreshCompany guards on companyDirty, mirroring the
    // listing side's guard (both refresh paths pinned as a pair).
    @Test
    void refreshPathsGuardOnDirty() throws IOException {
        String companies = methodSlice(source("CompanyManager.java"), "public void refreshCompany");
        assertTrue(companies.contains("companyDirty"),
                "refreshCompany absorbs without the dirty guard");
        String listings = methodSlice(source("MarketManager.java"), "public void refreshListing");
        assertTrue(listings.contains("listingDirty"),
                "refreshListing lost the guard refreshCompany mirrors");
    }

    // S2: the drain claims before paying and reconciles claims
    // first; dividend intents are funded (withdraw) before they
    // are written, with a refund leg when the write fails.
    @Test
    void drainClaimsBeforePayingAndIntentsAreFundedFirst() throws IOException {
        String market = source("MarketManager.java");
        String drain = methodSlice(market, "public void drainPayoutIntents");
        assertTrue(drain.contains("recoverPayoutClaims"), "drain does not reconcile claims first");
        assertTrue(drain.contains("claimPayoutIntent"), "drain pays without claiming");
        assertTrue(drain.contains("releasePayoutClaim"), "drain has no failed-pay release");
        String dividends = methodSlice(market, "private void payDividends");
        // Funded-first ordering: each intent write is preceded by
        // its treasury withdraw (the pre-fix shape wrote the intent
        // first and withdrew inside the same && condition).
        int citizenWrite = dividends.indexOf("writePayoutIntent(citizenHome, intent)");
        int citizenFund = dividends.indexOf("co.treasuryWithdraw(e.getValue())");
        assertTrue(citizenWrite > citizenFund && citizenFund >= 0,
                "citizen dividend intent is not funded before it is written");
        String flat = dividends.replaceAll("\\s+", " ");
        assertFalse(flat.contains("writePayoutIntent(other, intent) != null && co.treasuryWithdraw"),
                "faction dividend intent is written before its treasury withdraw");
        assertTrue(dividends.contains("co.treasuryDeposit(e.getValue())"),
                "a failed intent write does not refund the treasury");
    }
}
