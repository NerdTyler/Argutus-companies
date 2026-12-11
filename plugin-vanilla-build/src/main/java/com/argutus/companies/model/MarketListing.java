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
 * "COMPANY:&lt;uuid&gt;", "FACTION:&lt;uuid&gt;",
 * "CITIZEN:&lt;uuid&gt;") to FREE share counts. Pledged shares are
 * NOT in the ledger - they sit in the escrow map keyed by loan id,
 * untradable and counted for no one's control position until a
 * court-ordered execution transfers them (section 19.8). Since
 * Tyler's realism directive (2026-11-27 23:37 EST, superseding
 * Rulings Pass 2's F2) the escrow draw is PLEDGOR-FIRST: shares
 * come from the pledgor side's free holding alone, and each
 * escrow records its per-holder SOURCE split so a release
 * restores every holder exactly what was drawn from them.
 * Outstanding = free holdings + escrowed shares.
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
    /** loan id -> (holder key -> shares drawn from that holder). The release
     *  split and the dividend base for escrowed shares (19.8, F2). */
    private final Map<UUID, Map<String, Integer>> escrowSources = new HashMap<>();
    /** Daily operating results, oldest to newest, capped at the earnings window. */
    private final List<Double> earningsRing = new ArrayList<>();
    /** Daily treasury closes, oldest to newest, capped at the earnings window. */
    private final List<Double> treasuryCloses = new ArrayList<>();
    /** Daily NET closes (treasury - outstanding debt, same instant), audit C-1. */
    private final List<Double> netCloses = new ArrayList<>();
    /** Published close prices, oldest to newest, capped at the window (audit C-1 squeeze MAX). */
    private final List<Double> priceHistory = new ArrayList<>();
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

    // SPEC 31 (1.3.29) market-sim wave A state. The maker reserve is
    // real money held for this listing, seeded only from a routed
    // share of the trade spread (never minted); makerShares is the
    // maker's inventory - shares it bought in a sell backstop, held
    // outside the holder ledger like the self-holding (no dividend,
    // no board seat, no control) but counted in outstanding.
    private double makerReserve;
    private int makerShares;
    /** Bounded news sentiment in [-cap, cap]; decays at every close. */
    private double sentiment;
    private String sentimentHeadline = "";
    /** Closes since the last published earnings report (SPEC 31). */
    private int closesSinceReport;

    // SPEC 32 (1.3.30) market-sim wave B state. Shorts live on the
    // listing they short; bond issues/holdings/offers live on the
    // ISSUER's record (a company listing, listed or not, or a
    // faction book record keyed by the faction id); the index
    // fund's cash/units live on the fund book record. All three
    // ride this record so local YAML + the shared codec carry them
    // with the existing spine discipline - no second book.
    /** holder key -> open short position on THIS listing. */
    private final Map<String, ShortPosition> shorts = new HashMap<>();
    /** Bonds this record's issuer has issued (company or faction). */
    private final List<BondIssue> bondIssues = new ArrayList<>();
    /** issue id -> (holder key -> face held). Offered face sits in bondOffers. */
    private final Map<UUID, Map<String, Double>> bondHoldings = new HashMap<>();
    /** Open secondary-market bond offers against this issuer's paper. */
    private final List<BondOffer> bondOffers = new ArrayList<>();
    /** Index fund only: cash reserve leg (real money, ledger-held). */
    private double fundCash;
    /** Index fund only: holder key -> units held. */
    private final Map<String, Double> fundUnits = new HashMap<>();

    /** One holder's short: borrowed shares sold, proceeds + margin in escrow. */
    public static final class ShortPosition {
        private int shares;
        private int lentFromMaker;
        private double proceeds;
        private double collateral;
        private double feesPaid;
        private long openedAt;

        public int shares() { return Math.max(0, shares); }
        public void setShares(int v) { this.shares = Math.max(0, v); }
        public int lentFromMaker() { return Math.max(0, Math.min(shares(), lentFromMaker)); }
        public void setLentFromMaker(int v) { this.lentFromMaker = Math.max(0, v); }
        public double proceeds() { return clean(proceeds); }
        public void setProceeds(double v) { this.proceeds = clean(v); }
        public double collateral() { return clean(collateral); }
        public void setCollateral(double v) { this.collateral = clean(v); }
        public double feesPaid() { return clean(feesPaid); }
        public void setFeesPaid(double v) { this.feesPaid = clean(v); }
        public long openedAt() { return openedAt; }
        public void setOpenedAt(long v) { this.openedAt = Math.max(0, v); }
        public double escrow() { return proceeds() + collateral(); }
        private static double clean(double v) {
            return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
        }
        public ShortPosition copy() {
            ShortPosition c = new ShortPosition();
            c.shares = shares; c.lentFromMaker = lentFromMaker;
            c.proceeds = proceeds; c.collateral = collateral;
            c.feesPaid = feesPaid; c.openedAt = openedAt;
            return c;
        }
    }

    /** One bond issue by this record's issuer. */
    public static final class BondIssue {
        public static final String ACTIVE = "ACTIVE";
        public static final String MISSED = "MISSED";
        public static final String DEFAULTED = "DEFAULTED";
        public static final String REDEEMED = "REDEEMED";
        private UUID id = UUID.randomUUID();
        private double faceOutstanding;
        private double inventoryFace;
        private double couponPercent;
        private int termDays;
        private long issuedAt;
        private int closesElapsed;
        private int closesSinceCoupon;
        private String status = ACTIVE;
        private int missedCloses;
        private double arrearsCoupon;
        private double arrearsPrincipal;
        private double recovered;

        public UUID id() { return id; }
        public void setId(UUID v) { if (v != null) this.id = v; }
        public double faceOutstanding() { return clean(faceOutstanding); }
        public void setFaceOutstanding(double v) { this.faceOutstanding = clean(v); }
        public double inventoryFace() { return clean(inventoryFace); }
        public void setInventoryFace(double v) { this.inventoryFace = clean(v); }
        /** Sold + unsold committed face: what the issuance cap judges. */
        public double committedFace() { return faceOutstanding() + inventoryFace(); }
        public double couponPercent() { return clean(couponPercent); }
        public void setCouponPercent(double v) { this.couponPercent = clean(v); }
        public int termDays() { return Math.max(0, termDays); }
        public void setTermDays(int v) { this.termDays = Math.max(0, v); }
        public long issuedAt() { return issuedAt; }
        public void setIssuedAt(long v) { this.issuedAt = Math.max(0, v); }
        public int closesElapsed() { return Math.max(0, closesElapsed); }
        public void setClosesElapsed(int v) { this.closesElapsed = Math.max(0, v); }
        public int closesSinceCoupon() { return Math.max(0, closesSinceCoupon); }
        public void setClosesSinceCoupon(int v) { this.closesSinceCoupon = Math.max(0, v); }
        public String status() { return status == null ? ACTIVE : status; }
        public void setStatus(String v) {
            this.status = (ACTIVE.equals(v) || MISSED.equals(v)
                    || DEFAULTED.equals(v) || REDEEMED.equals(v)) ? v : ACTIVE;
        }
        public boolean live() { return ACTIVE.equals(status()) || MISSED.equals(status()); }
        public int missedCloses() { return Math.max(0, missedCloses); }
        public void setMissedCloses(int v) { this.missedCloses = Math.max(0, v); }
        public double arrearsCoupon() { return clean(arrearsCoupon); }
        public void setArrearsCoupon(double v) { this.arrearsCoupon = clean(v); }
        public double arrearsPrincipal() { return clean(arrearsPrincipal); }
        public void setArrearsPrincipal(double v) { this.arrearsPrincipal = clean(v); }
        public double recovered() { return clean(recovered); }
        public void setRecovered(double v) { this.recovered = clean(v); }
        private static double clean(double v) {
            return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
        }
        public BondIssue copy() {
            BondIssue c = new BondIssue();
            c.id = id; c.faceOutstanding = faceOutstanding; c.inventoryFace = inventoryFace;
            c.couponPercent = couponPercent; c.termDays = termDays; c.issuedAt = issuedAt;
            c.closesElapsed = closesElapsed; c.closesSinceCoupon = closesSinceCoupon;
            c.status = status; c.missedCloses = missedCloses;
            c.arrearsCoupon = arrearsCoupon; c.arrearsPrincipal = arrearsPrincipal;
            c.recovered = recovered;
            return c;
        }
    }

    /** A secondary-market offer: seller's face escrowed at an asking price per face. */
    public static final class BondOffer {
        private UUID id = UUID.randomUUID();
        private UUID issueId;
        private String sellerKey = "";
        private double face;
        private double pricePerFace;

        public UUID id() { return id; }
        public void setId(UUID v) { if (v != null) this.id = v; }
        public UUID issueId() { return issueId; }
        public void setIssueId(UUID v) { this.issueId = v; }
        public String sellerKey() { return sellerKey == null ? "" : sellerKey; }
        public void setSellerKey(String v) { this.sellerKey = v == null ? "" : v; }
        public double face() { return clean(face); }
        public void setFace(double v) { this.face = clean(v); }
        public double pricePerFace() { return clean(pricePerFace); }
        public void setPricePerFace(double v) { this.pricePerFace = clean(v); }
        private static double clean(double v) {
            return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
        }
        public BondOffer copy() {
            BondOffer c = new BondOffer();
            c.id = id; c.issueId = issueId; c.sellerKey = sellerKey;
            c.face = face; c.pricePerFace = pricePerFace;
            return c;
        }
    }

    // Cross-server spine (SPEC section 20.3.2): stamps carried by the
    // SHARED listing record only; inert when cross-server is disabled.
    private long revision;
    private String writer;
    /** citizen uuid -> home server-id, learned at that citizen's first buy (20.6.4). */
    private final Map<UUID, String> citizenHome = new HashMap<>();
    /** Detroit date (yyyy-mm-dd) of the last unified close applied to this record (20.7). */
    private String lastCloseDate = "";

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
    public Map<UUID, Map<String, Integer>> escrowSources() { return escrowSources; }

    /**
     * Move a computed draw (holder key -> shares) out of the free
     * ledger into a loan's escrow, recording the source split.
     * Returns the total shares escrowed. Outstanding is conserved:
     * shares move between the ledger and the escrow, never appear
     * or vanish.
     */
    public int applyEscrowDraw(UUID loanId, Map<String, Integer> draw) {
        int total = 0;
        Map<String, Integer> sources = new HashMap<>();
        for (Map.Entry<String, Integer> e : draw.entrySet()) {
            int n = Math.min(Math.max(0, e.getValue()), sharesOf(e.getKey()));
            if (n <= 0) {
                continue;
            }
            addShares(e.getKey(), -n);
            sources.put(e.getKey(), n);
            total += n;
        }
        if (total > 0) {
            escrows.merge(loanId, total, Integer::sum);
            Map<String, Integer> existing = escrowSources.computeIfAbsent(loanId, k -> new HashMap<>());
            sources.forEach((k, v) -> existing.merge(k, v, Integer::sum));
        }
        return total;
    }

    /**
     * Cure/completion: the escrow dissolves and every source holder
     * gets back exactly the shares drawn from them (19.8, F2).
     * Returns the restored split (empty when the loan had no escrow).
     */
    public Map<String, Integer> releaseEscrowToSources(UUID loanId) {
        Integer total = escrows.remove(loanId);
        Map<String, Integer> sources = escrowSources.remove(loanId);
        if (total == null || sources == null) {
            return Map.of();
        }
        Map<String, Integer> restored = new HashMap<>();
        for (Map.Entry<String, Integer> e : sources.entrySet()) {
            if (e.getValue() > 0) {
                addShares(e.getKey(), e.getValue());
                restored.put(e.getKey(), e.getValue());
            }
        }
        return restored;
    }

    /**
     * Court-ordered execution: the escrow pool leaves the book
     * (the manager credits it to the creditor). Returns the shares
     * transferred; the source split is discarded - the shares are
     * the creditor's now, not a loan against their old holders.
     */
    public int transferEscrow(UUID loanId) {
        Integer total = escrows.remove(loanId);
        escrowSources.remove(loanId);
        return total == null ? 0 : Math.max(0, total);
    }

    /** Escrowed shares by source holder, summed over all loans: the
     *  dividend base for escrowed shares (they pay their sources
     *  while the loans perform, 19.7). */
    public Map<String, Integer> escrowDividendBase() {
        Map<String, Integer> out = new HashMap<>();
        for (Map<String, Integer> sources : escrowSources.values()) {
            sources.forEach((k, v) -> {
                if (v > 0) {
                    out.merge(k, v, Integer::sum);
                }
            });
        }
        return out;
    }

    /**
     * Squeeze-out (19.3, F1): every free share not held by the CEO
     * moves to the CEO. Escrows are untouched. Returns the moved
     * split (holder key -> shares) the manager pays out on.
     */
    public Map<String, Integer> applySqueezeOut(String ceoKey) {
        Map<String, Integer> moved = new HashMap<>();
        for (Map.Entry<String, Integer> e : new HashMap<>(holdings).entrySet()) {
            int n = Math.max(0, e.getValue());
            if (n == 0 || e.getKey().equals(ceoKey)) {
                continue;
            }
            addShares(e.getKey(), -n);
            addShares(ceoKey, n);
            moved.put(e.getKey(), n);
        }
        return moved;
    }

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

    /** Borrowed shares currently lent out against open shorts (SPEC 32). */
    public int lentShares() {
        int total = 0;
        for (ShortPosition p : shorts.values()) {
            total += p.shares();
        }
        return total;
    }

    /**
     * Outstanding = every share that exists: free holdings + pledge
     * escrows + maker inventory + lent shares. A short borrowed from
     * maker inventory moves maker -> lent (outstanding unchanged);
     * a short borrowed from the pool issues lent shares against
     * collateral (outstanding up until cover returns them). Lent
     * shares earn no dividend, board seat or control.
     */
    public int outstanding() {
        int total = escrowedShares() + Math.max(0, makerShares) + lentShares();
        for (int n : holdings.values()) {
            total += Math.max(0, n);
        }
        return total;
    }

    /** Unissued shares still in the authorized pool (19.1). */
    public int poolShares() {
        return Math.max(0, authorized - outstanding());
    }

    /**
     * Migration (realism directive, 2026-11-27): rewrite ONE loan's
     * escrow source split from the old pro-rata draw to pledgor-
     * first, using the recorded per-holder split: shares drawn from
     * non-pledgor holders return to their free holdings and the
     * same count is re-drawn from the pledgor side's free holdings
     * (in order). The escrow total never changes and outstanding is
     * conserved. Returns true when the book actually changed.
     */
    public boolean migrateEscrowToPledgor(UUID loanId, List<String> pledgorKeysInOrder) {
        Map<String, Integer> sources = escrowSources.get(loanId);
        Integer total = escrows.get(loanId);
        if (sources == null || total == null || total <= 0) {
            return false;
        }
        Map<String, Integer> migrated = com.argutus.companies.logic.MarketMath.migrateEscrowSources(
                sources, holdings, pledgorKeysInOrder);
        if (migrated.equals(sources)) {
            return false;
        }
        // Apply the delta: holdings move by (old source - new source)
        // per holder; the escrow keeps the shares either way.
        java.util.Set<String> keys = new java.util.HashSet<>();
        keys.addAll(sources.keySet());
        keys.addAll(migrated.keySet());
        for (String key : keys) {
            int delta = sources.getOrDefault(key, 0) - migrated.getOrDefault(key, 0);
            if (delta != 0) {
                addShares(key, delta);
            }
        }
        escrowSources.put(loanId, new HashMap<>(migrated));
        return true;
    }

    /**
     * Estate settlement (audit C-6, refined by Tyler's realism
     * directive, 2026-11-27: inheritance BEFORE escheat): the
     * shares of citizens who are dead or departed (keys supplied by
     * the manager after checking the NPCs citizen registry) go
     * FIRST to the citizen's heir (heir key supplied per orphan,
     * resolved through the NPCs household/succession system), where
     * they count normally for board/control/dividends; only shares
     * with NO heir return to the company's OWN pool - the
     * self-holding - where they count for no one's board seat,
     * control position or dividend. Orphan shares can therefore
     * never brick a delisting or dilute the registry forever.
     * Returns the settled split (citizen key -> shares).
     */
    public Map<String, Integer> settleOrphanShares(String selfKey, Map<String, String> heirByOrphanKey) {
        Map<String, Integer> moved = new HashMap<>();
        if (selfKey == null || heirByOrphanKey == null || heirByOrphanKey.isEmpty()) {
            return moved;
        }
        for (Map.Entry<String, String> e : heirByOrphanKey.entrySet()) {
            String orphan = e.getKey();
            int n = sharesOf(orphan);
            if (n <= 0 || orphan.equals(selfKey)) {
                continue;
            }
            String dest = e.getValue() != null && !e.getValue().equals(orphan) ? e.getValue() : selfKey;
            addShares(orphan, -n);
            addShares(dest, n);
            controlSince.remove(orphan);
            moved.put(orphan, n);
        }
        return moved;
    }

    /**
     * Estate settlement (audit C-6): the shares of citizens who are
     * dead or departed (keys supplied by the manager after checking
     * the NPCs citizen registry) return to the company's OWN pool -
     * the self-holding - where they count for no one's board seat,
     * control position or dividend. Orphan shares can therefore
     * never brick a delisting or dilute the registry forever.
     * Returns the reclaimed split (citizen key -> shares).
     */
    public Map<String, Integer> reclaimOrphanShares(String selfKey, java.util.Set<String> orphanKeys) {
        Map<String, Integer> moved = new HashMap<>();
        if (selfKey == null || orphanKeys == null || orphanKeys.isEmpty()) {
            return moved;
        }
        for (String key : orphanKeys) {
            int n = sharesOf(key);
            if (n <= 0 || key.equals(selfKey)) {
                continue;
            }
            addShares(key, -n);
            addShares(selfKey, n);
            controlSince.remove(key);
            moved.put(key, n);
        }
        return moved;
    }

    public List<Double> earningsRing() { return earningsRing; }
    public List<Double> treasuryCloses() { return treasuryCloses; }
    public List<Double> netCloses() { return netCloses; }
    public List<Double> priceHistory() { return priceHistory; }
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

    // ---------- SPEC 31 market-sim wave A ----------
    public double makerReserve() { return makerReserve; }
    public void setMakerReserve(double v) {
        this.makerReserve = Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
    }
    public void addMakerReserve(double delta) { setMakerReserve(makerReserve + delta); }
    public int makerShares() { return Math.max(0, makerShares); }
    public void setMakerShares(int v) { this.makerShares = Math.max(0, v); }
    public double sentiment() { return sentiment; }
    public void setSentiment(double v) {
        this.sentiment = Double.isNaN(v) || Double.isInfinite(v) ? 0
                : Math.max(-1, Math.min(1, v));
    }
    public String sentimentHeadline() { return sentimentHeadline == null ? "" : sentimentHeadline; }
    public void setSentimentHeadline(String v) { this.sentimentHeadline = v == null ? "" : v; }
    public int closesSinceReport() { return Math.max(0, closesSinceReport); }
    public void setClosesSinceReport(int v) { this.closesSinceReport = Math.max(0, v); }

    /**
     * Section 20 refresh (1.3.16 fix wave): copy every field of
     * {@code src} (a listing freshly decoded from the shared record)
     * into this live object, preserving identity for holders of this
     * reference. Listings carry no local physical slice (20.3.2), so
     * the copy is total.
     */
    public void absorbFrom(MarketListing src) {
        if (src == null || src == this) {
            return;
        }
        this.listed = src.listed;
        this.listedAt = src.listedAt;
        this.authorized = src.authorized;
        this.holdings.clear();
        this.holdings.putAll(src.holdings);
        this.escrows.clear();
        this.escrows.putAll(src.escrows);
        this.escrowSources.clear();
        for (Map.Entry<UUID, Map<String, Integer>> e : src.escrowSources.entrySet()) {
            this.escrowSources.put(e.getKey(), new java.util.HashMap<>(e.getValue()));
        }
        this.earningsRing.clear();
        this.earningsRing.addAll(src.earningsRing);
        this.treasuryCloses.clear();
        this.treasuryCloses.addAll(src.treasuryCloses);
        this.netCloses.clear();
        this.netCloses.addAll(src.netCloses);
        this.priceHistory.clear();
        this.priceHistory.addAll(src.priceHistory);
        this.lastPrice = src.lastPrice;
        this.prevPrice = src.prevPrice;
        this.payoutRatio = src.payoutRatio;
        this.hasBaseline = src.hasBaseline;
        this.treasuryAtLastClose = src.treasuryAtLastClose;
        this.capitalFlowToday = src.capitalFlowToday;
        this.relatedPartyToday = src.relatedPartyToday;
        this.controlSince.clear();
        this.controlSince.putAll(src.controlSince);
        this.tradedToday.clear();
        this.tradedToday.putAll(src.tradedToday);
        this.npcTrader = src.npcTrader;
        this.makerReserve = src.makerReserve;
        this.makerShares = src.makerShares;
        this.sentiment = src.sentiment;
        this.sentimentHeadline = src.sentimentHeadline;
        this.closesSinceReport = src.closesSinceReport;
        this.shorts.clear();
        src.shorts.forEach((k, v) -> this.shorts.put(k, v.copy()));
        this.bondIssues.clear();
        src.bondIssues.forEach(b -> this.bondIssues.add(b.copy()));
        this.bondHoldings.clear();
        src.bondHoldings.forEach((k, v) -> this.bondHoldings.put(k, new HashMap<>(v)));
        this.bondOffers.clear();
        src.bondOffers.forEach(o -> this.bondOffers.add(o.copy()));
        this.fundCash = src.fundCash;
        this.fundUnits.clear();
        this.fundUnits.putAll(src.fundUnits);
        this.revision = src.revision;
        this.writer = src.writer;
        this.citizenHome.clear();
        this.citizenHome.putAll(src.citizenHome);
        this.lastCloseDate = src.lastCloseDate;
    }

    // ---------- SPEC 32 market-sim wave B ----------

    public Map<String, ShortPosition> shorts() { return shorts; }
    public List<BondIssue> bondIssues() { return bondIssues; }
    public Map<UUID, Map<String, Double>> bondHoldings() { return bondHoldings; }
    public List<BondOffer> bondOffers() { return bondOffers; }

    public BondIssue bondIssue(UUID issueId) {
        if (issueId == null) {
            return null;
        }
        for (BondIssue b : bondIssues) {
            if (issueId.equals(b.id())) {
                return b;
            }
        }
        return null;
    }

    /** Face a holder holds in one issue (offered face excluded - it sits in bondOffers). */
    public double bondFaceOf(UUID issueId, String holderKey) {
        Map<String, Double> m = bondHoldings.get(issueId);
        if (m == null) {
            return 0;
        }
        double v = m.getOrDefault(holderKey, 0.0);
        return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
    }

    public void addBondFace(UUID issueId, String holderKey, double delta) {
        Map<String, Double> m = bondHoldings.computeIfAbsent(issueId, k -> new HashMap<>());
        double next = bondFaceOf(issueId, holderKey) + delta;
        if (next <= 0.004) {
            m.remove(holderKey);
            if (m.isEmpty()) {
                bondHoldings.remove(issueId);
            }
        } else {
            m.put(holderKey, Math.round(next * 100.0) / 100.0);
        }
    }

    public double fundCash() {
        return Double.isNaN(fundCash) || Double.isInfinite(fundCash) ? 0 : Math.max(0, fundCash);
    }
    public void setFundCash(double v) {
        this.fundCash = Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
    }
    public Map<String, Double> fundUnits() { return fundUnits; }
    public double fundUnitsOf(String holderKey) {
        double v = fundUnits.getOrDefault(holderKey, 0.0);
        return Double.isNaN(v) || Double.isInfinite(v) ? 0 : Math.max(0, v);
    }
    public double fundUnitsOutstanding() {
        double total = 0;
        for (String k : fundUnits.keySet()) {
            total += fundUnitsOf(k);
        }
        return total;
    }

    // ---------- cross-server spine stamps (section 20.3.2) ----------

    public long revision() { return revision; }
    public void setRevision(long v) { this.revision = Math.max(0, v); }
    public String writer() { return writer; }
    public void setWriter(String w) { this.writer = w; }
    public Map<UUID, String> citizenHome() { return citizenHome; }
    public String lastCloseDate() { return lastCloseDate; }
    public void setLastCloseDate(String v) { this.lastCloseDate = v == null ? "" : v; }
    public double capitalFlowTodayValue() { return capitalFlowToday; }
    public void setCapitalFlowToday(double v) { this.capitalFlowToday = v; }
    public double relatedPartyTodayValue() { return relatedPartyToday; }
    public void setRelatedPartyToday(double v) { this.relatedPartyToday = Math.max(0, v); }
}
