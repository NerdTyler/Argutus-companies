package com.argutus.companies.model;

import com.argutus.companies.logic.MarketMath;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Audit C-6 regression, refined by Tyler's realism directive
 * (2026-11-27: inheritance BEFORE escheat): a dead or departed
 * citizen's shares go FIRST to their heir (resolved through the
 * NPCs household/succession system); only a citizen with NO heir
 * escheats to the company pool (self-holding) at the close - the
 * 1.3.1 behaviour, kept green below. Orphan shares stop counting
 * for the dead holder and can never brick a delisting; living
 * citizens are untouched.
 */
class MarketListingAuditTest {

    private static String key(MarketMath.HolderType t, UUID id) {
        return new MarketMath.Holder(t, id).key();
    }

    @Test
    void orphanCitizenSharesReturnToTheCompanyPool() {
        UUID companyId = UUID.randomUUID();
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String deadCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        String liveCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 600);
        l.addShares(deadCitizen, 250);
        l.addShares(liveCitizen, 150);
        int before = l.outstanding();

        Map<String, Integer> moved = l.reclaimOrphanShares(self, Set.of(deadCitizen));

        assertEquals(Map.of(deadCitizen, 250), moved);
        assertEquals(0, l.sharesOf(deadCitizen));
        assertEquals(250, l.sharesOf(self));
        assertEquals(150, l.sharesOf(liveCitizen)); // the living keep theirs
        assertEquals(before, l.outstanding());     // shares move, never vanish

        // The squeeze quote never "buys out" the pool's own stock,
        // and the dead citizen no longer appears as a minority at
        // all: delisting cannot be blocked by an orphan any more.
        MarketMath.SqueezeQuote q = MarketMath.squeezeQuote(
                l.holdings(), ceo, 7.00, Set.of(self));
        assertFalse(q.payouts().containsKey(self));
        assertFalse(q.payouts().containsKey(deadCitizen));
        assertEquals(150, q.minorityShares()); // only the living citizen is bought out
        assertEquals(1050.00, q.totalCost(), 0.001);
    }

    @Test
    void reclaimWithNoOrphansMovesNothing() {
        MarketListing l = new MarketListing(UUID.randomUUID());
        String citizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        l.addShares(citizen, 10);
        Map<String, Integer> moved = l.reclaimOrphanShares(
                key(MarketMath.HolderType.COMPANY, l.companyId()), Set.of());
        assertTrue(moved.isEmpty());
        assertEquals(10, l.sharesOf(citizen));
    }

    @Test
    void deadCitizenWithHeirPassesSharesToTheHeir() {
        UUID companyId = UUID.randomUUID();
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String ceo = key(MarketMath.HolderType.PLAYER, UUID.randomUUID());
        String deadCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        String heirCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(ceo, 600);
        l.addShares(deadCitizen, 250);
        l.addShares(heirCitizen, 50);
        int before = l.outstanding();

        // The manager resolved an heir for the dead citizen: the
        // shares transfer to the heir's citizen holding, NOT the pool.
        Map<String, Integer> moved = l.settleOrphanShares(self, Map.of(deadCitizen, heirCitizen));

        assertEquals(Map.of(deadCitizen, 250), moved);
        assertEquals(0, l.sharesOf(deadCitizen));
        assertEquals(300, l.sharesOf(heirCitizen)); // 50 of their own + 250 inherited
        assertEquals(0, l.sharesOf(self));          // nothing escheated
        assertEquals(before, l.outstanding());      // shares move, never vanish

        // The heir's holding is an ordinary minority holding from
        // now on: the squeeze-out buys the HEIR out (delisting is
        // unblocked - the dead citizen is no longer a holder at all).
        MarketMath.SqueezeQuote q = MarketMath.squeezeQuote(
                l.holdings(), ceo, 7.00, Set.of(self));
        assertFalse(q.payouts().containsKey(deadCitizen));
        assertEquals(300, q.minorityShares());
        assertEquals(2100.00, q.payouts().get(heirCitizen), 0.001);
    }

    @Test
    void deadCitizenWithoutHeirEscheatsToThePool() {
        // The 1.3.1 behaviour, kept: no heir (null in the settlement
        // map) -> the company pool, exactly as reclaimOrphanShares did.
        UUID companyId = UUID.randomUUID();
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String deadCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(deadCitizen, 250);
        java.util.Map<String, String> settlement = new java.util.HashMap<>();
        settlement.put(deadCitizen, null);
        Map<String, Integer> moved = l.settleOrphanShares(self, settlement);
        assertEquals(Map.of(deadCitizen, 250), moved);
        assertEquals(0, l.sharesOf(deadCitizen));
        assertEquals(250, l.sharesOf(self));
        assertEquals(250, l.outstanding());
    }

    @Test
    void reclaimedSharesCarryNoControlStanding() {
        UUID companyId = UUID.randomUUID();
        String self = key(MarketMath.HolderType.COMPANY, companyId);
        String deadCitizen = key(MarketMath.HolderType.CITIZEN, UUID.randomUUID());
        MarketListing l = new MarketListing(companyId);
        l.addShares(deadCitizen, 900);
        l.controlSince().put(deadCitizen, 12345L);
        l.reclaimOrphanShares(self, Set.of(deadCitizen));
        assertFalse(l.controlSince().containsKey(deadCitizen));
        // The pool holding is dividend-exempt by the manager's split
        // base rule and can never be exercised (authorization refuses
        // a company acting on itself) - it is inert stock.
        assertEquals(900, l.sharesOf(self));
    }
}
