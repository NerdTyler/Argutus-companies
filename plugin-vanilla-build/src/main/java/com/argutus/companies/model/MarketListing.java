package com.argutus.companies.model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One company's stock-market state (SPEC section 19.2): the equity
 * registry entry. Persistence lives in MarketStore; rules live in
 * MarketManager and MarketMath.
 *
 * The holder ledger maps holder keys ("PLAYER:&lt;uuid&gt;",
 * "COMPANY:&lt;uuid&gt;", "FACTION:&lt;uuid&gt;") to FREE share
 * counts. Pledged shares are NOT in the ledger - they sit in the
 * escrow map keyed by loan id, untradable and counted for no one's
 * control position until a court-ordered execution transfers them
 * (section 19.8). Outstanding = free holdings + escrowed shares.
 */
public final class MarketListing {

    private final UUID companyId;
    private boolean listed;
    private long listedAt;
    private int authorized;
    /** holder key -> free shares. */
    private final Map<String, Integer> holdings = new HashMap<>();
    /** loan id -> shares locked as that loan's equity collateral. */
    private final Map<UUID, Integer> escrows = new HashMap<>();
    /** loan id -> holder key the escrow returns to on release / pays dividends to. */
    private final Map<UUID, String> escrowPledgors = new HashMap<>();
    /** Daily operating results, oldest to newest, capped at the earnings window. */
    private final List<Double> earningsRing = new ArrayList<>();
    /** Daily treasury closes, oldest to newest, capped at the earnings window. */
    private final List<Double> treasuryCloses = new ArrayList<>();
    private double lastPrice;
    private double prevPrice;
    private double payoutRatio;
    /** Set once the first close has established the treasury baseline (19.5). */
    private boolean hasBaseline;
    private double treasuryAtLastClose;
    /** Intraday accumulators, consumed and reset by the close (19.5). */
    private double capitalFlowToday;
    private double relatedPartyToday;
    /** holder key -> epoch ms since which the holder has held control at a close (19.8). */
    private final Map<String, Long> controlSince = new HashMap<>();
    /** holder key -> shares traded today, buys + sells together (19.6 circuit breaker). */
    private final Map<String, Integer> tradedToday = new HashMap<>();
    /** Machine-step flag (19.9): this company's treasury trades as an NPC investor. */
    private boolean npcTrader;

    public MarketListing(UUID companyId) {
        this.companyId = companyId;
    }

    public UUID companyId() { return companyId; }
    public boolean listed() { return listed; }
    public void setListed(boolean v) { this.listed = v; }
    public long listedAt() { return listedAt; }
    public void setListedAt(long v) { this.listedAt = v; }
    public int authorized() { return authorized; }
    public void setAuthorized(int v) { this.authorized = Math.max(0, v); }

    public Map<String, Integer> holdings() { return holdings; }
    public Map<UUID, Integer> escrows() { return escrows; }
    public Map<UUID, String> escrowPledgors() { return escrowPledgors; }

    public int sharesOf(String holderKey) {
        return Math.max(0, holdings.getOrDefault(holderKey, 0));
    }

    public void addShares(String holderKey, int delta) {
        int next = sharesOf(holderKey) + delta;
        if (next <= 0) {
            holdings.remove(holderKey);
        } else {
            holdings.put(holderKey, next);
        }
    }

    public int escrowedShares() {
        int total = 0;
        for (int n : escrows.values()) {
            total += Math.max(0, n);
        }
        return total;
    }

    /** Outstanding = every share that exists: free holdings + pledge escrows. */
    public int outstanding() {
        int total = escrowedShares();
        for (int n : holdings.values()) {
            total += Math.max(0, n);
        }
        return total;
    }

    /** Unissued shares still in the authorized pool (19.1). */
    public int poolShares() {
        return Math.max(0, authorized - outstanding());
    }

    public List<Double> earningsRing() { return earningsRing; }
    public List<Double> treasuryCloses() { return treasuryCloses; }
    public double lastPrice() { return lastPrice; }
    public void setLastPrice(double v) { this.lastPrice = Math.max(0, v); }
    public double prevPrice() { return prevPrice; }
    public void setPrevPrice(double v) { this.prevPrice = Math.max(0, v); }
    public double payoutRatio() { return payoutRatio; }
    public void setPayoutRatio(double v) { this.payoutRatio = Math.max(0, Math.min(1, v)); }

    public boolean hasBaseline() { return hasBaseline; }
    public void setHasBaseline(boolean v) { this.hasBaseline = v; }
    public double treasuryAtLastClose() { return treasuryAtLastClose; }
    public void setTreasuryAtLastClose(double v) { this.treasuryAtLastClose = v; }
    public double capitalFlowToday() { return capitalFlowToday; }
    public void addCapitalFlow(double v) { this.capitalFlowToday += v; }
    public void resetCapitalFlow() { this.capitalFlowToday = 0; }
    public double relatedPartyToday() { return relatedPartyToday; }
    public void addRelatedParty(double v) { this.relatedPartyToday += Math.max(0, v); }
    public void resetRelatedParty() { this.relatedPartyToday = 0; }

    public Map<String, Long> controlSince() { return controlSince; }
    public Map<String, Integer> tradedToday() { return tradedToday; }
    public boolean npcTrader() { return npcTrader; }
    public void setNpcTrader(boolean v) { this.npcTrader = v; }
}
