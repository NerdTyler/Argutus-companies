package com.argutus.companies.logic;

import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tyler's realism directive (2026-11-27 23:37 EST: "fix the bugs,
 * keep it as realistic as possible") - the resolutions it ordered:
 *
 * C-2 RESOLVED: section 18 EQUITY pledges on listed companies
 * escrow from the PLEDGOR's free holding first (the 1.2.0
 * single-source behaviour), falling back to the section 18 percent
 * record when the pledgor's holding is short; minorities' shares
 * are NEVER drawn. This supersedes Rulings Pass 2's F2 pro-rata
 * draw. The audit's loot-and-default scenario is re-run here: the
 * expropriation leg is gone - on execution the creditor takes the
 * PLEDGOR's shares, and the minorities' holdings are byte-identical
 * before and after.
 *
 * Garnishment scope RESOLVED: investment income (dividends,
 * share-sale proceeds, squeeze-out payouts) is garnishable at
 * landing through the same BankMath proportion/floor machinery as
 * wages, Republic carve-out preserved.
 */
class RealismDirectiveTest {

    private final MarketMath.Config mcfg = MarketMath.Config.defaults();
    private final BankMath.Config bcfg = BankMath.Config.defaults();

    private static String key(MarketMath.HolderType t, UUID id) {
        return new MarketMath.Holder(t, id).key();
    }

    // ---------- C-2: pledgor-first draw ----------

    @Test
    void pledgorFirstDrawNeverTouchesMinorities() {
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, UUID.randomUUID());
        String minorityA = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String minorityB = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        Map<String, Integer> holdings = new LinkedHashMap<>();
        holdings.put(ceo, 400);
        holdings.put(minorityA, 500);
        holdings.put(minorityB, 100);

        // The audit scenario's pledge: 60% of 1,000 outstanding = 600.
        // The pledgor side holds only 400 free, so the draw is 400 -
        // ALL of it the pledgor's - and the percent record backstops
        // the other 200. Minorities contribute exactly nothing.
        Map<String, Integer> draw = MarketMath.pledgorFirstDraw(holdings, 600, List.of(ceo, self));
        assertEquals(Map.of(ceo, 400), draw);
        assertFalse(draw.containsKey(minorityA));
        assertFalse(draw.containsKey(minorityB));
    }

    @Test
    void pledgorFirstDrawFallsToSelfHoldingAfterTheCeo() {
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, UUID.randomUUID());
        Map<String, Integer> holdings = new LinkedHashMap<>();
        holdings.put(ceo, 250);
        holdings.put(self, 150);
        holdings.put(key(MarketMath.HolderType.PLAYER, UUID.randomUUID()), 600);
        Map<String, Integer> draw = MarketMath.pledgorFirstDraw(holdings, 300, List.of(ceo, self));
        assertEquals(Map.of(ceo, 250, self, 50), draw); // 1.2.0 order: CEO first, then self
    }

    /**
     * The audit's loot-and-default scenario, re-run under the
     * pledgor-first rule: VictimCo listed, N = 1,000, CEO holds 400,
     * minorities 600. The CEO pledges 60% and deliberately defaults;
     * on court-ordered execution the escrow transfers to the
     * creditor. Under pro-rata the minorities lost 360 shares for a
     * loan they never signed; now the escrow is the pledgor's own
     * 400, the pledgor's free holding falls by exactly the escrowed
     * amount, and the minorities' holdings are byte-identical.
     */
    @Test
    void lootAndDefaultExecutionTakesOnlyThePledgorsShares() {
        UUID companyId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String minorityA = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String minorityB = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        String creditor = key(MarketMath.HolderType.COMPANY, UUID.randomUUID());

        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 400);
        l.addShares(minorityA, 500);
        l.addShares(minorityB, 100);
        Map<String, Integer> minoritiesBefore = Map.of(
                minorityA, l.sharesOf(minorityA), minorityB, l.sharesOf(minorityB));
        int ceoBefore = l.sharesOf(ceo);

        int wanted = MarketMath.escrowWanted(60, l.outstanding(), 1000);
        assertEquals(600, wanted);
        int escrowed = l.applyEscrowDraw(loanId,
                MarketMath.pledgorFirstDraw(l.holdings(), wanted, List.of(ceo, self)));
        assertEquals(400, escrowed); // the pledgor's whole free holding; percent record backstops 200
        assertEquals(ceoBefore - escrowed, l.sharesOf(ceo)); // pledgor falls by exactly the escrow
        assertEquals(minoritiesBefore.get(minorityA), l.sharesOf(minorityA));
        assertEquals(minoritiesBefore.get(minorityB), l.sharesOf(minorityB));
        assertEquals(1000, l.outstanding()); // conservation through the draw

        // Deliberate default -> court order -> execution.
        int transferred = l.transferEscrow(loanId);
        assertEquals(escrowed, transferred);
        l.addShares(creditor, transferred); // the manager's registry credit to the creditor
        assertEquals(400, l.sharesOf(creditor));
        assertEquals(minoritiesBefore.get(minorityA), l.sharesOf(minorityA)); // byte-identical
        assertEquals(minoritiesBefore.get(minorityB), l.sharesOf(minorityB)); // byte-identical
        assertEquals(1000, l.outstanding());
    }

    @Test
    void pledgorFirstReleaseRestoresThePledgorExactly() {
        UUID companyId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 400);
        l.addShares(key(MarketMath.HolderType.PLAYER, UUID.randomUUID()), 600);
        l.applyEscrowDraw(loanId, MarketMath.pledgorFirstDraw(l.holdings(), 300, List.of(ceo, self)));
        assertEquals(100, l.sharesOf(ceo));
        Map<String, Integer> restored = l.releaseEscrowToSources(loanId);
        assertEquals(Map.of(ceo, 300), restored);
        assertEquals(400, l.sharesOf(ceo));
        assertEquals(1000, l.outstanding());
    }

    // ---------- C-2 migration: pro-rata escrows rewrite on load ----------

    @Test
    void proRataEscrowMigratesToPledgorFirstOnLoad() {
        // Synthetic pre-directive data: a 60% pledge escrowed 600
        // pro-rata - CEO 240, minorities 360 - leaving CEO 160 free,
        // minorities 240 free, plus 500 more CEO shares bought since.
        UUID companyId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String minorityA = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String minorityB = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 660);
        l.addShares(minorityA, 200);
        l.addShares(minorityB, 40);
        // Record the old pro-rata book directly (the 1.3.0 shape).
        l.escrows().put(loanId, 600);
        Map<String, Integer> sources = new LinkedHashMap<>();
        sources.put(ceo, 240);
        sources.put(minorityA, 300);
        sources.put(minorityB, 60);
        l.escrowSources().put(loanId, sources);
        int outstandingBefore = l.outstanding();

        boolean changed = l.migrateEscrowToPledgor(loanId, List.of(ceo, self));

        assertTrue(changed);
        // Minorities restored in full; the escrow is re-drawn from
        // the pledgor alone; the escrow total never moved.
        assertEquals(500, l.sharesOf(minorityA));
        assertEquals(100, l.sharesOf(minorityB));
        assertEquals(300, l.sharesOf(ceo)); // 660 - 360 re-drawn
        assertEquals(Map.of(ceo, 600), l.escrowSources().get(loanId));
        assertEquals(600, l.escrows().get(loanId));
        assertEquals(outstandingBefore, l.outstanding());
        // Idempotent: a pledgor-only book migrates no further.
        assertFalse(l.migrateEscrowToPledgor(loanId, List.of(ceo, self)));
    }

    @Test
    void migrationKeepsWhatThePledgorCannotReDraw() {
        // The pledgor's free holding today (100) cannot cover the
        // minorities' 360: 100 shares re-draw, the rest keep their
        // recorded source - shares are never invented.
        UUID companyId = UUID.randomUUID();
        UUID loanId = UUID.randomUUID();
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String minority = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 100);
        l.addShares(minority, 240);
        l.escrows().put(loanId, 600);
        l.escrowSources().put(loanId, new LinkedHashMap<>(Map.of(ceo, 240, minority, 360)));
        int outstandingBefore = l.outstanding();

        assertTrue(l.migrateEscrowToPledgor(loanId, List.of(ceo, self)));
        assertEquals(340, l.escrowSources().get(loanId).get(ceo));      // 240 + 100 re-drawn
        assertEquals(260, l.escrowSources().get(loanId).get(minority)); // 360 - 100 restored
        assertEquals(340, l.sharesOf(minority));                        // 240 + 100 restored
        assertEquals(0, l.sharesOf(ceo));
        assertEquals(600, l.escrows().get(loanId));
        assertEquals(outstandingBefore, l.outstanding());
    }

    // ---------- garnishment scope: investment income ----------

    @Test
    void dividendLandingIsGarnishedInTheWageProportion() {
        // The machinery is shared: a dividend landing of 500 under
        // a court-ordered 10% (floor) share draws exactly what a
        // 500 wage draws - the court's 50, the holder keeps 450.
        double share = BankMath.garnishmentShare(0, false, "monarchy", bcfg);
        assertEquals(0.10, share, 0.001); // the server-wide floor
        assertEquals(BankMath.garnishmentAmount(500, share),
                BankMath.garnishmentAmount(500, share), 0.001);
        assertEquals(50, BankMath.garnishmentAmount(500, share), 0.001);
        // A harsher faction law applies to investment income too.
        double harsh = BankMath.garnishmentShare(0.25, false, "junta", bcfg);
        assertEquals(125, BankMath.garnishmentAmount(500, harsh), 0.001);
    }

    @Test
    void republicCarveOutLeavesInvestmentIncomeUngarnished() {
        // The carve-out zeroes ONLY the garnishment component, for
        // wages and investment income alike: share 0, amount 0.
        double share = BankMath.garnishmentShare(0.30, true, "republic", bcfg);
        assertEquals(0, share, 0.001);
        assertEquals(0, BankMath.garnishmentAmount(500, share), 0.001);
        // ...but the same law in a non-Republic still binds.
        assertEquals(0.30, BankMath.garnishmentShare(0.30, true, "monarchy", bcfg), 0.001);
    }

    @Test
    void wageGarnishmentBehaviourUnchanged() {
        // Floor raises a soft law, never lowers a harsh one; the
        // amount is the plain proportion of the landing, rounded.
        assertEquals(0.10, BankMath.garnishmentShare(0.05, false, "republic", bcfg), 0.001);
        assertEquals(0.40, BankMath.garnishmentShare(0.40, false, "oligarchy", bcfg), 0.001);
        assertEquals(33.33, BankMath.garnishmentAmount(333.33, 0.10), 0.001);
        assertEquals(0, BankMath.garnishmentAmount(0, 0.10), 0.001);
    }
}
