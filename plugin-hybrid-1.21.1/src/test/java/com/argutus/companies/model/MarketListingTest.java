package com.argutus.companies.model;

import com.argutus.companies.logic.MarketMath;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 19.8 / 19.3 bookkeeping on the registry model itself (Rulings
 * Pass 2): the pro-rata escrow draw conserves shares, a release
 * restores every source holder EXACTLY, an execution transfers the
 * whole pool, and a squeeze-out moves every minority share to the
 * CEO while escrows sit untouched. Pure model - no Bukkit.
 */
class MarketListingTest {

    private static String key(MarketMath.HolderType t) {
        return new MarketMath.Holder(t, UUID.randomUUID()).key();
    }

    private MarketListing listingWith(Map<String, Integer> holdings) {
        MarketListing l = new MarketListing(UUID.randomUUID());
        holdings.forEach(l::addShares);
        return l;
    }

    @Test
    void escrowDrawConservesOutstandingAndRecordsSources() {
        Map<String, Integer> holdings = new LinkedHashMap<>();
        String a = key(MarketMath.HolderType.PLAYER);
        String b = key(MarketMath.HolderType.COMPANY);
        String c = key(MarketMath.HolderType.CITIZEN);
        holdings.put(a, 500);
        holdings.put(b, 300);
        holdings.put(c, 200);
        MarketListing l = listingWith(holdings);
        int before = l.outstanding();

        UUID loan = UUID.randomUUID();
        Map<String, Integer> draw = MarketMath.proRataDraw(l.holdings(), 250);
        int escrowed = l.applyEscrowDraw(loan, draw);

        assertEquals(250, escrowed);
        assertEquals(250, l.escrowedShares());
        // Shares moved ledger -> escrow; none appeared or vanished.
        assertEquals(before, l.outstanding());
        // The source split sums to the escrow and matches the draw.
        Map<String, Integer> sources = l.escrowSources().get(loan);
        assertEquals(250, sources.values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(draw, sources);
        // Free balances fell by exactly their drawn shares.
        draw.forEach((k, v) -> assertEquals(holdings.get(k) - v, l.sharesOf(k)));
    }

    @Test
    void releaseRestoresEveryHolderExactly() {
        Map<String, Integer> holdings = new LinkedHashMap<>();
        String a = key(MarketMath.HolderType.PLAYER);
        String b = key(MarketMath.HolderType.FACTION);
        String c = key(MarketMath.HolderType.CITIZEN);
        holdings.put(a, 333);
        holdings.put(b, 333);
        holdings.put(c, 334);
        MarketListing l = listingWith(holdings);

        UUID loan1 = UUID.randomUUID();
        UUID loan2 = UUID.randomUUID();
        l.applyEscrowDraw(loan1, MarketMath.proRataDraw(l.holdings(), 100));
        l.applyEscrowDraw(loan2, MarketMath.proRataDraw(l.holdings(), 50));
        assertEquals(150, l.escrowedShares());

        Map<String, Integer> restored1 = l.releaseEscrowToSources(loan1);
        assertEquals(100, restored1.values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(50, l.escrowedShares());
        l.releaseEscrowToSources(loan2);
        // After both releases the ledger is byte-for-byte the original:
        // no holder gained or lost a single share to the escrow cycle.
        assertEquals(0, l.escrowedShares());
        holdings.forEach((k, v) -> assertEquals(v.intValue(), l.sharesOf(k)));
        assertEquals(1000, l.outstanding());
        // Releasing a loan with no escrow is a no-op.
        assertTrue(l.releaseEscrowToSources(UUID.randomUUID()).isEmpty());
    }

    @Test
    void transferTakesTheWholePoolAndDividendBaseFollowsSources() {
        Map<String, Integer> holdings = new LinkedHashMap<>();
        String a = key(MarketMath.HolderType.PLAYER);
        String b = key(MarketMath.HolderType.PLAYER);
        holdings.put(a, 600);
        holdings.put(b, 400);
        MarketListing l = listingWith(holdings);

        UUID loan = UUID.randomUUID();
        Map<String, Integer> draw = MarketMath.proRataDraw(l.holdings(), 200);
        l.applyEscrowDraw(loan, draw);
        // While the loan performs, escrowed shares pay their SOURCES.
        assertEquals(draw, l.escrowDividendBase());

        int moved = l.transferEscrow(loan);
        assertEquals(200, moved);
        assertEquals(0, l.escrowedShares());
        assertTrue(l.escrowDividendBase().isEmpty());
        assertEquals(800, l.outstanding()); // 200 left the book with the transfer
        assertEquals(0, l.transferEscrow(loan)); // already gone
    }

    @Test
    void squeezeOutMovesMinoritiesToCeoAndLeavesEscrowsAlone() {
        String ceo = key(MarketMath.HolderType.PLAYER);
        String minority = key(MarketMath.HolderType.PLAYER);
        String citizen = key(MarketMath.HolderType.CITIZEN);
        Map<String, Integer> holdings = new LinkedHashMap<>();
        holdings.put(ceo, 550);
        holdings.put(minority, 300);
        holdings.put(citizen, 150);
        MarketListing l = listingWith(holdings);
        UUID loan = UUID.randomUUID();
        Map<String, Integer> draw = MarketMath.proRataDraw(l.holdings(), 100);
        l.applyEscrowDraw(loan, draw);
        int outstandingBefore = l.outstanding();
        int escrowedBefore = l.escrowedShares();
        int ceoFreeBefore = l.sharesOf(ceo);
        int minorityFreeBefore = (outstandingBefore - escrowedBefore) - ceoFreeBefore;

        Map<String, Integer> moved = l.applySqueezeOut(ceo);

        // Every free minority share moved; the CEO is the sole free holder.
        assertEquals(1, l.holdings().size());
        assertTrue(l.holdings().containsKey(ceo));
        assertEquals(minorityFreeBefore, moved.values().stream().mapToInt(Integer::intValue).sum());
        assertEquals(ceoFreeBefore + minorityFreeBefore, l.sharesOf(ceo));
        assertTrue(!moved.containsKey(ceo));
        // Conservation: outstanding and escrows unchanged by the squeeze -
        // pledged shares are NOT bought out (19.3/F1).
        assertEquals(outstandingBefore, l.outstanding());
        assertEquals(escrowedBefore, l.escrowedShares());
        assertEquals(draw, l.escrowSources().get(loan));
    }
}
