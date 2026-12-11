package com.argutus.companies;

import com.argutus.companies.hook.CompanyEvents;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.logic.GovernanceMath;
import com.argutus.companies.logic.MarketMath;
import com.argutus.companies.logic.MarketSimMath;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Loan;
import com.argutus.companies.model.MarketListing;
import com.argutus.companies.model.Role;
import com.argutus.companies.store.MarketStore;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The stock market (SPEC section 19): the equity registry, pool
 * trading at the published close price, dividends, control, the
 * section 18 pledge escrows, and the NPC/Director machine step.
 *
 * Money discipline (19.1/19.6): this class creates nothing. Buys
 * move buyer cash into the company treasury, sells move treasury
 * cash to the seller; the spread on both routes to the target's HQ
 * faction treasury, else its endowment fund (SPEC 26, never burned),
 * dividends move treasury cash to holders pro-rata. Every treasury
 * movement that is not an operating result is noted as a capital
 * flow the moment it happens, so the earnings ring (19.5) stays
 * honest without any second accounting universe.
 */
public final class MarketManager {

    private final ArgutusCompanies plugin;
    private final CompanyManager manager;
    private final MarketStore store;
    private final Map<UUID, MarketListing> listings = new HashMap<>();
    /** The citizen purse rail (19.15): set by the plugin on enable. */
    private NpcsHook npcs;
    // The 1.3.16 fix-wave write-through engine for listing records
    // (20.4 rule 3): created lazily from the manager's shared store.
    private com.argutus.companies.store.SharedBookSync listingSync;

    private com.argutus.companies.store.SharedBookSync listingSync() {
        if (listingSync == null && manager.shared() != null) {
            listingSync = new com.argutus.companies.store.SharedBookSync(
                    manager.shared(), plugin.getLogger());
        }
        return listingSync;
    }

    /**
     * Publish one listing's state to the shared book (20.4 rule 3,
     * L6): a three-way merge against the fresh record under the
     * store's lock + revision gate. Never creates a missing record
     * unless asked (listCompany passes true): a listing whose record
     * the peer deleted must not be resurrected by a stale save (L7).
     */
    public boolean syncSharedListing(MarketListing l) {
        return syncSharedListing(l, false);
    }

    public boolean syncSharedListing(MarketListing l, boolean createIfAbsent) {
        var shared = manager.shared();
        if (shared == null || l == null || listingSync() == null) {
            return false;
        }
        boolean ok = listingSync().syncListing(l.companyId(),
                com.argutus.companies.logic.RecordCodec.encodeListing(l), createIfAbsent);
        if (ok) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.LISTING, l.companyId());
            if (snap != null) {
                l.setRevision(snap.revision());
                l.setWriter(snap.writer());
            }
        }
        return ok;
    }

    /** Refresh the live listing from the shared book before judging it (spine rule 1). */
    public void refreshListing(MarketListing l) {
        var shared = manager.shared();
        if (shared == null || l == null || manager.crossServerDegraded() || listingSync() == null) {
            return;
        }
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.LISTING, l.companyId());
        if (snap == null) {
            return;
        }
        try {
            if (!listingSync().listingDirty(l.companyId(),
                    com.argutus.companies.logic.RecordCodec.encodeListing(l))) {
                l.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields()));
                listingSync().primeListing(l.companyId(), snap.fields());
            }
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** Degraded recovery convergence for listings (20.10): see CompanyManager.resyncAfterRecovery. */
    public void resyncListingsAfterRecovery() {
        var shared = manager.shared();
        if (shared == null || listingSync() == null) {
            return;
        }
        for (MarketListing l : new ArrayList<>(listings.values())) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.LISTING, l.companyId());
            if (snap == null) {
                continue;
            }
            try {
                l.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields()));
                listingSync().primeListing(l.companyId(), snap.fields());
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    /**
     * Reconciliation for listings (20.10, L7), run on the minute tick
     * after the company pass: listings founded/listed on the peer
     * appear, changed listings absorb the fresh record, and a LISTED
     * local listing with no shared record - the pre-fix wave's
     * unmirrored ghost - is dropped: on the unified book it does not
     * exist, so it must not read listed or tradeable here. Unlisted
     * per-server stubs (admin flags) are untouched.
     */
    public void refreshSharedListings() {
        var shared = manager.shared();
        if (shared == null || manager.crossServerDegraded() || listingSync() == null) {
            return;
        }
        Set<UUID> bookIds = listingSync().sharedListingIds();
        for (UUID id : bookIds) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.LISTING, id);
            if (snap == null) {
                continue;
            }
            try {
                MarketListing local = listings.get(id);
                if (local == null) {
                    listings.put(id, com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields()));
                    listingSync().primeListing(id, snap.fields());
                } else if (!listingSync().listingDirty(id,
                        com.argutus.companies.logic.RecordCodec.encodeListing(local))) {
                    local.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields()));
                    listingSync().primeListing(id, snap.fields());
                }
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed shared listing " + id);
            }
        }
        for (UUID id : new ArrayList<>(listings.keySet())) {
            MarketListing local = listings.get(id);
            if (local != null && local.listed() && !bookIds.contains(id)
                    && manager.byId(id) != null) {
                listings.remove(id);
                listingSync().forgetListing(id);
                plugin.getLogger().info("ArgutusCompanies cross-server: local listing for company " + id
                        + " has no shared record (unmirrored ghost) - dropped; the shared book is the one book.");
            }
        }
    }

    public MarketManager(ArgutusCompanies plugin, CompanyManager manager, MarketStore store) {
        this.plugin = plugin;
        this.manager = manager;
        this.store = store;
    }

    public void setNpcsHook(NpcsHook npcs) {
        this.npcs = npcs;
    }

    /** True when citizen purses can actually be reached (ArgutusNPCs present). */
    public boolean citizenRailAvailable() {
        return npcs != null && npcs.available();
    }

    public MarketMath.Config cfg() {
        var c = plugin.getConfig();
        MarketMath.Config d = MarketMath.Config.defaults();
        return new MarketMath.Config(
                c.getInt("stock-market.shares-authorized", d.sharesAuthorized()),
                c.getInt("stock-market.founder-shares", d.founderShares()),
                c.getDouble("stock-market.spread-percent", d.spreadPercent()),
                Math.max(1, c.getInt("stock-market.earnings-window-days", d.earningsWindowDays())),
                c.getDouble("stock-market.earnings-multiple", d.earningsMultiple()),
                c.getDouble("stock-market.min-price", d.minPrice()),
                c.getDouble("stock-market.claim-book-hq", d.claimBookHq()),
                c.getDouble("stock-market.claim-book-ops", d.claimBookOps()),
                c.getDouble("stock-market.tier-standing-per-tier", d.tierStandingPerTier()),
                c.getDouble("stock-market.dividend.default-payout-ratio", d.defaultPayoutRatio()),
                c.getDouble("stock-market.dividend.reserve", d.dividendReserve()),
                c.getDouble("stock-market.redemption-floor", d.redemptionFloor()),
                c.getDouble("stock-market.max-trade-percent-per-day", d.maxTradePercentPerDay()),
                c.getDouble("stock-market.board-seat-percent", d.boardSeatPercent()),
                c.getDouble("stock-market.control-percent", d.controlPercent()),
                c.getInt("stock-market.control-holding-days", d.controlHoldingDays()),
                c.getBoolean("stock-market.npc.enabled", d.npcEnabled()),
                c.getDouble("stock-market.npc.cycle-budget-percent", d.npcCycleBudgetPercent()),
                c.getDouble("stock-market.npc.max-stake-percent", d.npcMaxStakePercent()),
                c.getDouble("stock-market.director.cycle-budget-percent", d.directorCycleBudgetPercent()),
                c.getDouble("stock-market.director.max-stake-percent", d.directorMaxStakePercent()),
                c.getDouble("stock-market.citizen.max-price-multiple", d.citizenMaxPriceMultiple()),
                c.getDouble("stock-market.redemption.max-price-multiple", d.redemptionMaxPriceMultiple()));
    }

    // ---------- SPEC 31 market-sim wave A tuning (DESIGN DEFAULTS) ----------

    private double simCfg(String key, double dflt) {
        return plugin.getConfig().getDouble("stock-market.market-sim." + key, dflt);
    }

    /** Share of every trade spread routed to the maker reserve (rest: SPEC 26 HQ/endowment). */
    private double makerReserveSharePercent() { return simCfg("maker-reserve-spread-share-percent", 50); }
    private double makerHalfSpreadPercent() { return simCfg("maker-half-spread-percent", 5); }
    private double makerInventoryCapPercent() { return simCfg("maker-inventory-cap-percent", 10); }
    private double sentimentCap() { return Math.max(0, Math.min(1, simCfg("sentiment-cap", 0.25))); }
    private double sentimentDecayPercent() { return simCfg("sentiment-decay-percent", 50); }
    private int earningsReportPeriodDays() {
        return plugin.getConfig().getInt("stock-market.market-sim.earnings-report-period-days", 7);
    }

    private int makerCapShares(MarketListing l) {
        return MarketSimMath.inventoryCapShares(l.outstanding(), makerInventoryCapPercent());
    }

    private double makerBidOf(MarketListing l) {
        return MarketSimMath.makerBid(l.lastPrice(), makerHalfSpreadPercent(),
                l.makerReserve(), l.makerShares(), makerCapShares(l));
    }

    private double makerAskOf(MarketListing l) {
        return MarketSimMath.makerAsk(l.lastPrice(), makerHalfSpreadPercent(),
                l.makerReserve(), l.makerShares(), makerCapShares(l));
    }

    /** Spread recipient label naming the reserve leg when it took a share (SPEC 31). */
    private static String spreadLabel(String routedRecipient, double toReserve) {
        if (toReserve <= 0) {
            return routedRecipient;
        }
        return routedRecipient + " + market-maker reserve (" + CompanyManager.money(toReserve) + ")";
    }

    public void load() {
        listings.clear();
        for (MarketListing l : store.loadAll()) {
            listings.put(l.companyId(), l);
        }
        if (manager.shared() != null && manager.shared().available()) {
            // Section 20 boot: the shared registry is the ONE book -
            // shared listing records replace the local copies whole,
            // and a local listing with no shared record is dropped
            // (a delisted/dissolved ghost must not resurrect, L7).
            // In a degraded boot the local registry stays as the
            // read view only; nothing here writes it anywhere.
            Set<UUID> bookIds = Set.copyOf(manager.shared().recordIds(
                    com.argutus.companies.store.SharedRecordStore.Kind.LISTING));
            listings.keySet().retainAll(bookIds);
            int loaded = 0;
            for (UUID id : bookIds) {
                var snap = manager.shared().readFresh(
                        com.argutus.companies.store.SharedRecordStore.Kind.LISTING, id);
                if (snap == null) {
                    continue;
                }
                try {
                    listings.put(id, com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields()));
                    if (listingSync() != null) {
                        listingSync().primeListing(id, snap.fields());
                    }
                    loaded++;
                } catch (IllegalArgumentException e) {
                    plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed shared listing " + id);
                }
            }
            plugin.getLogger().info("ArgutusCompanies cross-server: loaded " + loaded
                    + " shared listing record(s) - the unified exchange book.");
        }
        migrateProRataEscrows();
    }

    /**
     * Migration (Tyler's realism directive, 2026-11-27 23:37 EST):
     * escrows recorded under the old F2 PRO-RATA draw are rewritten
     * pledgor-first on load, from the recorded per-holder source
     * split - minorities get their drawn shares back and the same
     * count is re-drawn from the pledgor side (the borrowing
     * company's CEO, then its self-holding). Listings whose company
     * record is gone keep their recorded split untouched.
     */
    private void migrateProRataEscrows() {
        boolean changed = false;
        for (MarketListing l : listings.values()) {
            if (l.escrows().isEmpty()) {
                continue;
            }
            Company co = manager.byId(l.companyId());
            if (co == null) {
                continue;
            }
            List<String> pledgor = pledgorKeys(co);
            for (UUID loanId : new ArrayList<>(l.escrows().keySet())) {
                if (l.migrateEscrowToPledgor(loanId, pledgor)) {
                    changed = true;
                    plugin.getLogger().info("ArgutusCompanies: migrated a pro-rata pledge escrow on "
                            + co.name() + " to pledgor-first (realism directive 2026-11-27).");
                }
            }
        }
        if (changed) {
            save();
        }
    }

    /**
     * The pledgor side of a company equity pledge, in draw order:
     * the CEO personally (the controller who pledges on the
     * company's behalf - the 1.2.0 single source), then the
     * company's own self-holding. No other holder is ever on it.
     */
    private List<String> pledgorKeys(Company co) {
        return List.of(
                new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key(),
                selfKey(co));
    }

    /**
     * Court-ordered garnishment at the moment investment income
     * LANDS (section 18.6, scope resolved by Tyler's realism
     * directive, 2026-11-27): dividends, share-sale proceeds and
     * squeeze-out payouts paid to a PLAYER holder are garnished
     * through the SAME BankManager.applyGarnishment machinery as
     * wages - same proportion, same server-wide floor, same
     * Republic carve-out (the carve-out lives in the share recorded
     * on the loan at court order, so a Republic holder's zero share
     * means nothing is drawn). Citizens, companies and factions are
     * not wage-garnishment subjects and are never routed here.
     */
    private void garnishPlayerLanding(MarketMath.Holder h, double amount) {
        if (h == null || h.type() != MarketMath.HolderType.PLAYER || amount <= 0) {
            return;
        }
        if (plugin.bank() != null) {
            plugin.bank().applyGarnishment(h.id(), amount);
        }
    }

    public void save() {
        store.saveAll(listings);
        if (manager.shared() != null && !manager.crossServerDegraded()) {
            // 1.3.16 fix wave (L6): every registry write publishes to
            // the shared book through the merge - escrows, board/control
            // changes, close stamps and capital notes included.
            for (MarketListing l : new ArrayList<>(listings.values())) {
                syncSharedListing(l);
            }
        }
    }

    public MarketStore store() { return store; }
    public Map<UUID, MarketListing> listings() { return listings; }

    public MarketListing listing(Company co) {
        return co == null ? null : listings.get(co.id());
    }

    public MarketListing listing(UUID companyId) {
        return listings.get(companyId);
    }

    public List<Company> listedCompanies() {
        List<Company> out = new ArrayList<>();
        for (Company co : manager.companies().values()) {
            MarketListing l = listings.get(co.id());
            if (l != null && l.listed()) {
                out.add(co);
            }
        }
        out.sort(Comparator.comparing(Company::name, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    // ---------- earnings bookkeeping hooks (19.5) ----------

    /** Capital flows are not earnings: noted at the choke point, consumed by the close. */
    public void noteCapitalFlow(UUID companyId, double signedAmount) {
        MarketListing l = listings.get(companyId);
        if (l != null && l.listed() && signedAmount != 0) {
            l.addCapitalFlow(signedAmount);
            syncSharedListing(l); // the note is book state: publish it (L6)
        }
    }

    /** A commonly-controlled inflow that must never count as earnings (19.5). */
    public void noteRelatedPartyInflow(UUID companyId, double amount) {
        MarketListing l = listings.get(companyId);
        if (l != null && l.listed() && amount > 0) {
            l.addRelatedParty(amount);
            syncSharedListing(l);
        }
    }

    /**
     * The controlling holder key of a company: registry majority if
     * listed, else the CEO. Audit C-5: a CITIZEN majority is never
     * the controller - citizens are autonomous purse-holders, not a
     * directing mind, so the key falls back to the CEO rather than
     * letting a citizen namespace key become the company's identity.
     */
    public String controllerKey(Company co) {
        MarketListing l = listings.get(co.id());
        if (l != null && l.listed()) {
            String majority = MarketMath.majorityHolder(l.holdings());
            if (majority != null && !MarketMath.isCitizenKey(majority)) {
                return majority;
            }
        }
        return new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key();
    }

    private Set<String> partyKeys(Loan.PartyType type, UUID id) {
        Set<String> keys = new HashSet<>();
        if (type == null || id == null) {
            return keys;
        }
        switch (type) {
            case PLAYER, CITIZEN -> keys.add(new MarketMath.Holder(MarketMath.HolderType.PLAYER, id).key());
            case FACTION -> keys.add(new MarketMath.Holder(MarketMath.HolderType.FACTION, id).key());
            case COMPANY -> {
                Company co = manager.byId(id);
                if (co != null) {
                    // Audit C-5: the related-party controller SET always
                    // contains the CEO and any non-citizen majority
                    // holder - a citizen majority can never switch the
                    // section 19.5 exclusion off by displacing them.
                    MarketListing l = listings.get(co.id());
                    String ceoKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key();
                    keys.addAll(MarketMath.controllerKeys(
                            l == null ? Map.of() : l.holdings(), ceoKey));
                    keys.add(new MarketMath.Holder(MarketMath.HolderType.COMPANY, id).key());
                    if (co.ownerFaction() != null) {
                        keys.add(new MarketMath.Holder(MarketMath.HolderType.FACTION, co.ownerFaction()).key());
                    }
                }
            }
        }
        return keys;
    }

    /** Related-party test (19.5): poster and acceptor share any controller key. */
    public boolean relatedParties(Loan.PartyType posterType, UUID posterId, Company acceptor) {
        if (acceptor == null) {
            return false;
        }
        Set<String> poster = partyKeys(posterType, posterId);
        Set<String> acceptorKeys = partyKeys(Loan.PartyType.COMPANY, acceptor.id());
        for (String k : poster) {
            if (acceptorKeys.contains(k)) {
                return true;
            }
        }
        return false;
    }

    /** Get-or-create the registry record for a company (admin flags predate listing). */
    public MarketListing record(Company co) {
        return listings.computeIfAbsent(co.id(), MarketListing::new);
    }

    /** Admin flag (19.9): this company's treasury trades as an NPC investor. */
    public void setNpcTrader(Company co, boolean on) {
        MarketListing l = record(co);
        l.setNpcTrader(on);
        save();
        syncSharedListing(l, true); // the flag lives on the book: create the record if this is its first write
    }

    /** Resolve an actor-mode word ("self" / "company" / "faction") to the holder it names for this actor. */
    public MarketMath.Holder resolveHolder(Player actor, String mode) {
        if (mode == null) {
            mode = "self";
        }
        return switch (mode.toLowerCase()) {
            case "company" -> {
                Company co = manager.companyOf(actor.getUniqueId());
                yield co == null ? null : new MarketMath.Holder(MarketMath.HolderType.COMPANY, co.id());
            }
            case "faction" -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null
                        : manager.factions().factionOf(actor.getUniqueId());
                yield f == null ? null : new MarketMath.Holder(MarketMath.HolderType.FACTION, f.id());
            }
            default -> new MarketMath.Holder(MarketMath.HolderType.PLAYER, actor.getUniqueId());
        };
    }

    // ---------- holder authorization & money rails ----------

    /** Who may act for a holder: the player themself, company CEO/board, faction leadership (Officer+). */
    public String authorizeHolder(Player actor, MarketMath.Holder holder) {
        return switch (holder.type()) {
            case PLAYER -> actor.getUniqueId().equals(holder.id())
                    ? null : "You can only trade your own shares.";
            case COMPANY -> {
                Company co = manager.byId(holder.id());
                if (co == null) {
                    yield "That company no longer exists.";
                }
                manager.refreshCompany(co); // the role judgment reads the fresh record (spine rule 1)
                Role role = co.roleOf(actor.getUniqueId());
                yield role != null && role.atLeast(Role.BOARD)
                        ? null : "Only the holder company's CEO/board trade its shares.";
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null
                        : manager.factions().factionOf(actor.getUniqueId());
                if (f == null || !f.id().equals(holder.id())) {
                    yield "You are not in that faction.";
                }
                yield f.rankLevelOfCaller() >= 2
                        ? null : "Only faction leadership (Officer+) trade the faction's shares.";
            }
            // Citizens act only through ArgutusNPCs (19.15): no player
            // may trade, claim or exercise for a citizen, ever.
            case CITIZEN -> "Citizens trade only through ArgutusNPCs - no player can act for a citizen.";
        };
    }

    private double balanceOf(MarketMath.Holder h) {
        return switch (h.type()) {
            case PLAYER -> manager.balance(h.id());
            case COMPANY -> {
                // With the spine on, a company holder's balance is the
                // SHARED record's treasury, read fresh (20.6.2).
                Company co = manager.shared() != null ? manager.freshCompany(h.id()) : manager.byId(h.id());
                yield co == null ? 0 : co.treasury();
            }
            case FACTION -> manager.factions() == null ? 0 : manager.factions().treasuryBalance(h.id());
            case CITIZEN -> npcs == null ? 0 : npcs.citizenPurseBalance(h.id());
        };
    }

    private boolean draw(MarketMath.Holder h, double amount) {
        if (amount <= 0) {
            return true;
        }
        return switch (h.type()) {
            case PLAYER -> manager.withdraw(h.id(), amount);
            case COMPANY -> {
                // With the spine on, the draw is a rule-3 delta on the
                // shared record through the treasury seam (L2).
                if (manager.shared() != null) {
                    yield manager.companyTreasuryWithdraw(h.id(), amount);
                }
                Company co = manager.byId(h.id());
                yield co != null && co.treasuryWithdraw(amount);
            }
            case FACTION -> manager.factions() != null && manager.factions().treasuryWithdraw(h.id(), amount);
            case CITIZEN -> npcs != null && npcs.citizenPurseWithdraw(h.id(), amount);
        };
    }

    private void pay(MarketMath.Holder h, double amount) {
        if (amount <= 0) {
            return;
        }
        switch (h.type()) {
            case PLAYER -> manager.deposit(h.id(), amount);
            case COMPANY -> {
                if (manager.shared() != null) {
                    manager.companyTreasuryDeposit(h.id(), amount);
                } else {
                    Company co = manager.byId(h.id());
                    if (co != null) {
                        co.treasuryDeposit(amount);
                    }
                }
            }
            case FACTION -> {
                if (manager.factions() != null) {
                    manager.factions().treasuryDeposit(h.id(), amount);
                }
            }
            case CITIZEN -> {
                if (npcs != null) {
                    npcs.citizenPurseDeposit(h.id(), amount);
                }
            }
        }
    }

    public String holderName(MarketMath.Holder h) {
        return switch (h.type()) {
            case PLAYER -> manager.playerName(h.id());
            case COMPANY -> {
                Company co = manager.byId(h.id());
                yield co == null ? h.id().toString().substring(0, 8) : co.name();
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null : manager.factions().byId(h.id(), null);
                yield f == null ? h.id().toString().substring(0, 8) : f.name();
            }
            case CITIZEN -> {
                String n = npcs == null ? null : npcs.citizenName(h.id());
                yield n == null ? "Citizen " + h.id().toString().substring(0, 8) : n;
            }
        };
    }

    // ---------- listing (19.3) ----------

    public String listCompany(Player actor, Company co) {
        manager.refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO lists the company.";
        }
        // Listing is structural (20.4): on a non-owner server it files.
        String gate = manager.structuralGate(actor, co, "list");
        if (gate != null) {
            return gate;
        }
        MarketListing l = listings.get(co.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l != null && l.listed()) {
            return co.name() + " is already listed.";
        }
        MarketMath.Config cfg = cfg();
        if (l == null) {
            l = new MarketListing(co.id());
            listings.put(co.id(), l);
        }
        l.setAuthorized(cfg.sharesAuthorized());
        l.setPayoutRatio(cfg.defaultPayoutRatio());
        // Founder allocation: the pre-listing company was the CEO's whole
        // property in governance terms; the registry starts honest (19.3).
        MarketMath.Holder founder = new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo());
        if (l.outstanding() == 0) {
            l.addShares(founder.key(), cfg.founderShares());
        }
        l.setListed(true);
        l.setListedAt(System.currentTimeMillis());
        // Pledge conversion (19.3): outstanding section 18 equity pledges
        // against this company become real escrowed shares. No pledge is
        // ever silently dropped by a listing.
        if (plugin.bank() != null) {
            for (Loan loan : plugin.bank().loans().values()) {
                if (loan.borrowerType() == Loan.PartyType.COMPANY && loan.borrowerId().equals(co.id())
                        && loan.collateralType() == Loan.CollateralType.EQUITY && loan.open()) {
                    escrowForLoan(loan);
                }
            }
        }
        double cap = MarketMath.marketCap(co.treasury(), co.hqKey() != null, co.claims().size(),
                manager.tierOf(co), 0, debtOf(co), cfg);
        double p = MarketMath.price(cap, Math.max(1, l.outstanding()), cfg);
        l.setLastPrice(p);
        l.setPrevPrice(p);
        l.priceHistory().clear();
        l.priceHistory().add(p);
        manager.announce(co, co.name() + " is now LISTED on the stock market at "
                + CompanyManager.money(p) + " per share.");
        CompanyEvents.emit(plugin, "market_listed", co, actor.getName(),
                co.name() + " listed on the stock market at " + CompanyManager.money(p) + "/share");
        save();
        manager.save();
        // L6: the listing lands in the shared book NOW - a company
        // listed here reads listed on the peer immediately, not as a
        // side effect of its first trade.
        syncSharedListing(l, true);
        return null;
    }

    /** The company's own registry key (its self-holding / treasury stock). */
    private static String selfKey(Company co) {
        return new MarketMath.Holder(MarketMath.HolderType.COMPANY, co.id()).key();
    }

    /**
     * The squeeze-out quote for the delist flow (19.3, F1): what a
     * delist would force-buy. Audit C-1: the squeeze executes at the
     * MAXIMUM close price over the recorded window, not the latest
     * close - depressing the close first no longer cheapens the
     * buyout. The company's self-holding is exempt (it is already
     * the company's own stock). Null when unlisted.
     */
    public MarketMath.SqueezeQuote squeezeQuote(Company co) {
        MarketListing l = listings.get(co.id());
        if (l == null || !l.listed()) {
            return null;
        }
        String ceoKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key();
        double squeezePrice = MarketMath.squeezePrice(l.priceHistory(), l.lastPrice());
        return MarketMath.squeezeQuote(l.holdings(), ceoKey, squeezePrice, Set.of(selfKey(co)));
    }

    /**
     * Delist (19.3, F1): a plain act when the CEO already holds every
     * non-escrow share; otherwise a SQUEEZE-OUT - the CEO force-buys
     * every minority share at the close price out of his PERSONAL
     * balance (never the treasury). If he cannot fund the full
     * buyback the delist fails and nothing moves. Forced sellers get
     * the full close price (no spread - they did not choose to
     * trade); bought shares transfer to the CEO; escrowed pledge
     * shares are not bought out and survive delisting per section 18.
     */
    public String delistCompany(Player actor, Company co) {
        manager.refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO delists the company.";
        }
        // Delisting (incl. squeeze-out) is structural (20.4).
        String gate = manager.structuralGate(actor, co, "delist");
        if (gate != null) {
            return gate;
        }
        MarketListing l = listings.get(co.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return co.name() + " is not listed.";
        }
        String ceoKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key();
        MarketMath.SqueezeQuote q = squeezeQuote(co);
        if (q.minorityShares() > 0) {
            // A citizen minority is paid on the NPCs purse rail; if that
            // rail cannot pay them (NPCs down, or the citizen is dead or
            // departed) the payout would have nowhere to land, so the
            // squeeze waits rather than destroying a citizen's money.
            for (String key : q.payouts().keySet()) {
                MarketMath.Holder h = MarketMath.Holder.parse(key);
                boolean citizenUnpayable = h != null
                        && h.type() == MarketMath.HolderType.CITIZEN
                        && (!citizenRailAvailable() || !npcs.citizenReceivable(h.id()));
                if (citizenUnpayable) {
                    return "A citizen holds minority shares in " + co.name()
                            + " and the citizen purse rail (ArgutusNPCs) cannot pay them right now - "
                            + "the squeeze-out waits until it can.";
                }
            }
            double balance = manager.balance(co.ceo());
            if (balance < q.totalCost() - 1e-9) {
                return "Delisting " + co.name() + " means a squeeze-out: force-buying "
                        + q.minorityShares() + " minority shares from " + q.holderCount()
                        + " holder(s) at the close price costs " + CompanyManager.money(q.totalCost())
                        + " of YOUR OWN money - you have " + CompanyManager.money(balance) + ".";
            }
            if (!manager.withdraw(co.ceo(), q.totalCost())) {
                return "The squeeze-out payment could not be drawn - delist aborted, nothing moved.";
            }
            for (Map.Entry<String, Double> e : q.payouts().entrySet()) {
                MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
                if (h != null) {
                    pay(h, e.getValue());
                    // Squeeze-out payouts are garnishable investment
                    // income (18.6, realism directive 2026-11-27).
                    garnishPlayerLanding(h, e.getValue());
                }
            }
            l.applySqueezeOut(ceoKey);
            manager.announce(co, "SQUEEZE-OUT: " + actor.getName() + " force-bought "
                    + q.minorityShares() + " minority shares for " + CompanyManager.money(q.totalCost())
                    + " of personal funds at the close price.");
            CompanyEvents.emit(plugin, "market_squeezeout", co, actor.getName(),
                    co.name() + " squeeze-out: " + q.minorityShares() + " shares bought out for "
                            + CompanyManager.money(q.totalCost()));
        }
        // Consolidate any self-holding (treasury stock, reclaimed
        // estates) to the CEO with the rest of the registry.
        l.applySqueezeOut(ceoKey);
        // SPEC 31: maker inventory consolidates to the CEO like the
        // self-holding; the reserve routes to the HQ jurisdiction /
        // endowment - delisting strands no money (SPEC 26).
        if (l.makerShares() > 0) {
            l.addShares(ceoKey, l.makerShares());
            l.setMakerShares(0);
        }
        if (l.makerReserve() > 0) {
            String recipient = manager.creditJurisdictionOrEndowment(co, l.makerReserve(),
                    "market-maker reserve on delist");
            manager.announce(co, "Market-maker reserve " + CompanyManager.money(l.makerReserve())
                    + " routed to " + recipient + " on delist.");
            l.setMakerReserve(0);
        }
        l.setSentiment(0);
        l.setSentimentHeadline("");
        l.setListed(false);
        manager.announce(co, co.name() + " has delisted from the stock market. Pledge escrows are unaffected.");
        CompanyEvents.emit(plugin, "market_delisted", co, actor.getName(), co.name() + " delisted");
        save();
        manager.save(); // audit LOW-8: the squeeze-out legs moved Vault money and company treasuries (companies.yml ledgers)
        return null;
    }

    /** Aggregate citizen stake line for the info surfaces (19.15), or null when no citizen holds shares. */
    public String citizenStakeLine(MarketListing l) {
        int holders = 0;
        int shares = 0;
        for (Map.Entry<String, Integer> e : l.holdings().entrySet()) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h != null && h.type() == MarketMath.HolderType.CITIZEN && e.getValue() > 0) {
                holders++;
                shares += e.getValue();
            }
        }
        if (holders == 0) {
            return null;
        }
        return "Citizen investors: " + holders + " citizen(s) hold " + shares + " shares";
    }

    // ---------- citizen investor API (19.15: consumed by ArgutusNPCs) ----------

    public boolean isListed(UUID companyId) {
        // Section 20.6.1: with cross-server on, the seam reads the ONE
        // book fresh - a citizen on either server sees every listing.
        MarketListing l = freshListing(companyId);
        return l != null && l.listed();
    }

    /** The published close price of a listed company, 0 when unlisted/unknown. */
    public double marketPrice(UUID companyId) {
        MarketListing l = freshListing(companyId);
        return l == null || !l.listed() ? 0 : l.lastPrice();
    }

    public List<UUID> listedCompanyIds() {
        var shared = manager.shared();
        if (shared != null) {
            List<UUID> out = new ArrayList<>();
            for (UUID id : shared.recordIds(com.argutus.companies.store.SharedRecordStore.Kind.LISTING)) {
                MarketListing l = freshListing(id);
                if (l != null && l.listed()) {
                    out.add(id);
                }
            }
            return out;
        }
        List<UUID> out = new ArrayList<>();
        for (Company co : listedCompanies()) {
            out.add(co.id());
        }
        return out;
    }

    public int citizenShares(UUID citizenId, UUID companyId) {
        MarketListing l = freshListing(companyId);
        if (l == null) {
            return 0;
        }
        return l.sharesOf(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId).key());
    }

    /**
     * A citizen buys through the SAME core trade path as every holder
     * (19.15): same close price, same spread routed (SPEC 26), same daily cap.
     * The citizen's purse is drawn on the NPCs rail. Returns an error
     * string, or null on success (house style). No Player actor exists
     * for this call - ArgutusNPCs is the actor, and authorization for
     * citizens lives there; players can never reach this path.
     */
    public String citizenBuy(UUID citizenId, UUID companyId, int shares) {
        Company co = manager.byId(companyId);
        if (co == null) {
            return "No such company.";
        }
        MarketListing l = listings.get(companyId);
        if (manager.shared() != null) {
            // Spine rule 1 (S9): the value check judges the FRESH
            // records, so a citizen can buy a company founded and
            // listed on the other server after this server booted.
            Company freshCo = manager.freshCompany(companyId);
            if (freshCo != null) {
                co = freshCo;
            }
            MarketListing freshL = freshListing(companyId);
            if (freshL != null) {
                l = freshL;
            }
        }
        if (l == null || !l.listed()) {
            return co.name() + " is not listed.";
        }
        // Audit C-4: citizens get a VALUE CHECK like every other
        // systematic buyer - no citizen buys a listing priced above
        // the configured multiple of its settled BOOK value, so a
        // pumped or empty shell cannot drain citizen purses (and,
        // through wages, every citizen-employing treasury).
        MarketMath.Config cfg = cfg();
        double reference = settledBookReference(co, l, cfg);
        if (!MarketMath.citizenValueOk(l.lastPrice(), reference, cfg.citizenMaxPriceMultiple())) {
            return "Citizen investors will not buy " + co.name() + " at "
                    + CompanyManager.money(l.lastPrice()) + " - above "
                    + cfg.citizenMaxPriceMultiple() + "x its settled book value ("
                    + CompanyManager.money(reference) + ").";
        }
        TradeResult r = coreBuy(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId),
                co, shares, false);
        if (r.error() == null && manager.shared() != null) {
            // Section 20.6.4: the listing learns the citizen's home
            // server from the server whose NPCs instance is calling -
            // which is this server - so future dividends can route.
            // The write lands on the LIVE listing (the trade already
            // committed to the book) and publishes through the merge.
            MarketListing live = listings.get(companyId);
            if (live != null) {
                live.citizenHome().put(citizenId, manager.shared().serverId());
                syncSharedListing(live);
            }
        }
        return r.error();
    }

    /**
     * The settled BOOK value per share a citizen buy is checked
     * against: settled net closes when a settled history exists,
     * else the live book value (a young listing has no settled past).
     */
    private double settledBookReference(Company co, MarketListing l, MarketMath.Config cfg) {
        int n = Math.max(1, l.outstanding());
        double settled = MarketMath.settledBookPrice(l.netCloses(), co.hqKey() != null,
                co.claims().size(), manager.tierOf(co), n, cfg);
        if (settled > 0) {
            return settled;
        }
        double liveBook = MarketMath.bookCap(co.treasury() - debtOf(co), co.hqKey() != null,
                co.claims().size(), manager.tierOf(co), cfg);
        return MarketMath.price(liveBook, n, cfg);
    }

    /** A citizen sells through the same core path (redemption floor and all). */
    public String citizenSell(UUID citizenId, UUID companyId, int shares) {
        Company co = manager.byId(companyId);
        if (co == null) {
            return "No such company.";
        }
        TradeResult r = coreSell(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId),
                co, shares);
        return r.error();
    }

    public double debtOf(Company co) {
        if (plugin.bank() == null) {
            return co.debt();
        }
        return plugin.bank().outstandingDebtOf(Loan.PartyType.COMPANY, co.id(), co.debt());
    }

    /** A company's live indicative value at the current close inputs (display only). */
    public double indicativePrice(Company co, MarketListing l) {
        MarketMath.Config cfg = cfg();
        int n = Math.max(1, l.outstanding());
        double avgNet = l.netCloses().isEmpty() ? co.treasury() - debtOf(co)
                : MarketMath.average(l.netCloses());
        double avgE = MarketMath.average(l.earningsRing());
        double cap = MarketMath.marketCapNet(avgNet, co.hqKey() != null, co.claims().size(),
                manager.tierOf(co), avgE, cfg);
        double formula = MarketMath.price(cap, n, cfg);
        double fundamental = MarketMath.fundamentalPrice(co.treasury() - debtOf(co),
                co.hqKey() != null, co.claims().size(), manager.tierOf(co), avgE, n, cfg);
        // SPEC 31: sentiment nudges the indicative price inside its
        // hard cap; the C-7 redemption sanity cap still bounds it.
        double nudged = MarketSimMath.sentimentPrice(formula, l.sentiment(), sentimentCap());
        return MarketMath.cappedPrice(nudged, fundamental, cfg);
    }

    // ---------- trading (19.6) ----------

    /** spreadRecipient names where the SPEC 26 spread landed (announced to the trader). */
    public record TradeResult(String error, int filled, double value, double spread, double moved,
                              String spreadRecipient) {
        static TradeResult fail(String error) {
            return new TradeResult(error, 0, 0, 0, 0, null);
        }

        static TradeResult ok(int filled, double value, double spread, double moved, String spreadRecipient) {
            return new TradeResult(null, filled, value, spread, moved, spreadRecipient);
        }
    }

    /**
     * SPEC 26 shared-book spread routing: with an HQ jurisdiction the
     * spread deposits to that faction treasury after the pair commit
     * (a failed deposit queues into the shared endowment-fund field);
     * with no jurisdiction the caller credits endowment-fund inside
     * the pair mutation itself and this only labels it.
     */
    private String routeSpreadShared(Company target, FactionsHook.FactionInfo jurisdiction, double spread) {
        if (spread <= 0) {
            return "no recipient (zero spread)";
        }
        if (jurisdiction == null) {
            return target.name() + "'s endowment fund";
        }
        if (manager.factions() != null && manager.factions().treasuryDeposit(jurisdiction.id(), spread)) {
            return jurisdiction.name() + " treasury";
        }
        var shared = manager.shared();
        boolean queued = shared != null && shared.mutate(
                com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, target.id(), fields -> {
                    double e = Double.parseDouble(fields.getOrDefault("endowment-fund", "0"));
                    fields.put("endowment-fund", Double.toString(e + spread));
                    return fields;
                }) == com.argutus.companies.store.SharedRecordStore.MutateResult.OK;
        plugin.getLogger().warning("SPEC 26: share-spread deposit of " + CompanyManager.money(spread)
                + " to " + jurisdiction.name() + " failed - " + (queued
                ? "queued in " + target.name() + "'s shared endowment fund."
                : "shared queue also refused; credited to the local endowment fund for write-through merge."));
        if (!queued) {
            target.creditEndowment(spread);
        }
        return target.name() + "'s endowment fund";
    }

    /** Player-facing buy: authorization is checked here; the core is shared with the machine step. */
    public TradeResult buy(Player actor, MarketMath.Holder buyer, Company target, int shares) {
        String auth = authorizeHolder(actor, buyer);
        if (auth != null) {
            return TradeResult.fail(auth);
        }
        return coreBuy(buyer, target, shares, false);
    }

    /** Player-facing sell: authorization checked here. */
    public TradeResult sell(Player actor, MarketMath.Holder seller, Company target, int shares) {
        String auth = authorizeHolder(actor, seller);
        if (auth != null) {
            return TradeResult.fail(auth);
        }
        return coreSell(seller, target, shares);
    }

    // ---------- cross-server unified exchange (SPEC section 20.6) ----------

    /**
     * A listing read FRESH from the shared book (spine rule 1), or the
     * local registry copy when cross-server is disabled / no shared
     * record exists. Signatures of the 19.15 seam are unchanged (J16).
     */
    public MarketListing freshListing(UUID companyId) {
        var shared = manager.shared();
        if (shared == null || companyId == null) {
            return listings.get(companyId);
        }
        var snap = shared.readFresh(com.argutus.companies.store.SharedRecordStore.Kind.LISTING, companyId);
        if (snap == null) {
            return listings.get(companyId);
        }
        try {
            return com.argutus.companies.logic.RecordCodec.decodeListing(snap.fields());
        } catch (IllegalArgumentException e) {
            return listings.get(companyId);
        }
    }

    /**
     * Publish the company+listing pair to the shared book (20.6.2):
     * both records go through the three-way merge write-through
     * (create-if-absent, as the close's catch-up sync and the citizen
     * home-learning write rely on). Trades do NOT come through here
     * any more - they run the journal protocol inside coreBuy /
     * coreSell against fresh records (L2). No-op when disabled.
     */
    public void syncSharedPair(Company co, MarketListing l) {
        var shared = manager.shared();
        if (shared == null || co == null || l == null) {
            return;
        }
        manager.syncSharedCompany(co, true);
        syncSharedListing(l, true);
    }

    /**
     * After a trade's pair write commits, mirror the committed book
     * state back into the live local objects (identity preserved for
     * every holder of the references) and re-prime both baselines.
     */
    private void absorbPair(UUID companyId) {
        var shared = manager.shared();
        if (shared == null) {
            return;
        }
        var coSnap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, companyId);
        if (coSnap != null) {
            try {
                Company live = manager.byId(companyId);
                if (live != null) {
                    live.absorbEntityFrom(
                            com.argutus.companies.logic.RecordCodec.decodeCompany(coSnap.fields()));
                    if (manager.bookSync() != null) {
                        manager.bookSync().primeCompany(companyId, coSnap.fields());
                    }
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        var liSnap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.LISTING, companyId);
        if (liSnap != null && listingSync() != null) {
            try {
                MarketListing live = listings.get(companyId);
                if (live != null) {
                    live.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeListing(liSnap.fields()));
                    listingSync().primeListing(companyId, liSnap.fields());
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
    }

    /**
     * Drain this server's payout inbox (20.6.4): citizen intents pay
     * the purse through the NPCs rail, faction intents pay the
     * faction treasury. S2 crash discipline: claims left by a
     * crashed drain are reconciled FIRST (recoverPayoutClaims),
     * then every intent is CLAIMED before it is paid - the claim
     * journals the obligation (with the payer-side balance read in
     * the same breath), the intent delete is the commit, the
     * payment follows, and the claim clears. A failed payment
     * releases the claim and restores the intent under its original
     * UUID: money waits, it never evaporates, and it never pays
     * twice.
     */
    public void drainPayoutIntents() {
        var shared = manager.shared();
        if (shared == null) {
            return;
        }
        String me = shared.serverId();
        recoverPayoutClaims(shared, me);
        int perTick = plugin.getConfig().getInt("cross-server.payout-drain-per-tick", 50);
        int done = 0;
        for (UUID intentId : shared.payoutIntentIds(me)) {
            if (done >= perTick) {
                break;
            }
            Map<String, String> intent = shared.readPayoutIntent(me, intentId);
            if (intent == null) {
                continue;
            }
            Double balanceBefore = payoutBalance(intent);
            if (balanceBefore == null) {
                continue; // rail down / target unresolvable: the intent waits, unclaimed
            }
            Map<String, String> claim = new java.util.TreeMap<>(intent);
            claim.put("balance-before", Double.toString(balanceBefore));
            if (!shared.claimPayoutIntent(me, intentId, claim)) {
                continue; // gone, or a crashed drain's claim already owns it
            }
            if (payPayoutIntent(intent)) {
                shared.deletePayoutClaim(me, intentId);
                done++;
            } else {
                shared.releasePayoutClaim(me, intentId);
            }
        }
    }

    /**
     * Reconcile claims left by a crashed drain (20.6.4, S2) before
     * any new payment: a claim whose intent still exists is STALE
     * (the crash preceded the delete-commit, so the pay was never
     * attempted) and is dropped - the intent drains normally. A
     * claim whose intent is gone is settled against the balance the
     * drainer recorded: already carrying the payment means it
     * landed (clear the claim, pay nothing); anything else pays
     * now, and a failed recovery pay restores the intent.
     */
    private void recoverPayoutClaims(com.argutus.companies.store.SharedRecordStore shared, String me) {
        for (UUID id : shared.payoutClaimIds(me)) {
            Map<String, String> claim = shared.readPayoutClaim(me, id);
            if (claim == null) {
                shared.deletePayoutClaim(me, id);
                continue;
            }
            boolean intentExists = shared.readPayoutIntent(me, id) != null;
            Double now = intentExists ? null : payoutBalance(claim);
            if (!intentExists && now == null) {
                continue; // rail down: the claim waits for a later tick
            }
            double amount = parseClaimAmount(claim.get("amount"));
            double before = parseClaimAmount(claim.get("balance-before"));
            var verdict = com.argutus.companies.logic.CrossServerMath.payoutClaimVerdict(
                    intentExists, before, amount, now == null ? Double.NaN : now);
            switch (verdict) {
                case STALE_CLAIM -> shared.deletePayoutClaim(me, id);
                case ALREADY_PAID -> {
                    plugin.getLogger().info("ArgutusCompanies cross-server: payout claim " + id
                            + " already landed before the crash - settled without repaying.");
                    shared.deletePayoutClaim(me, id);
                }
                case PAY_NOW -> {
                    plugin.getLogger().info("ArgutusCompanies cross-server: recovering payout claim " + id
                            + " (" + claim.getOrDefault("kind", "?") + ", "
                            + CompanyManager.money(amount) + ") - paying now.");
                    if (payPayoutIntent(claim)) {
                        shared.deletePayoutClaim(me, id);
                    } else {
                        shared.releasePayoutClaim(me, id);
                    }
                }
            }
        }
    }

    /**
     * The payer-side balance for an intent (citizen purse / faction
     * treasury), or null when its rail cannot pay right now - rail
     * down, or the target does not resolve on this server (the seam
     * refuses the dead and the departed). A null read leaves the
     * intent waiting UNCLAIMED, exactly as an unpaid intent waited
     * before S2.
     */
    private Double payoutBalance(Map<String, String> intent) {
        try {
            if ("citizen-dividend".equals(intent.get("kind"))) {
                if (!citizenRailAvailable()) {
                    return null;
                }
                UUID target = UUID.fromString(intent.get("target"));
                return npcs.citizenReceivable(target) ? npcs.citizenPurseBalance(target) : null;
            }
            if ("faction".equals(intent.get("kind"))) {
                if (manager.factions() == null) {
                    return null;
                }
                UUID target = UUID.fromString(intent.get("target"));
                return manager.factions().byId(target, null) != null
                        ? manager.factions().treasuryBalance(target) : null;
            }
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
        return null;
    }

    /** The pay leg of a claimed intent (20.6.4): citizen -> purse
     *  seam, faction -> treasury seam. False = nothing landed; the
     *  caller releases the claim and the money waits. */
    private boolean payPayoutIntent(Map<String, String> intent) {
        try {
            double amount = Double.parseDouble(intent.getOrDefault("amount", "0"));
            if ("citizen-dividend".equals(intent.get("kind")) && citizenRailAvailable()) {
                return npcs.citizenPurseDeposit(UUID.fromString(intent.get("target")), amount);
            }
            if ("faction".equals(intent.get("kind")) && manager.factions() != null) {
                return manager.factions().treasuryDeposit(UUID.fromString(intent.get("target")), amount);
            }
        } catch (IllegalArgumentException | NullPointerException e) {
            return false;
        }
        return false;
    }

    private static double parseClaimAmount(String s) {
        try {
            return s == null ? Double.NaN : Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private TradeResult coreBuy(MarketMath.Holder buyer, Company target, int shares, boolean machine) {
        // Section 23 (1.3.21): the Collective private-stake cap binds
        // every private buyer on the one trade path, player or machine.
        {
            MarketListing lf = freshListing(target.id());
            if (lf != null && lf.listed() && GovernanceMath.collectiveCapRefuses(
                    homeGovernment(target), buyer.key(), lf.sharesOf(buyer.key()), shares,
                    lf.outstanding(),
                    plugin.getConfig().getDouble("stock-market.governance.collective-private-cap-percent", 25))) {
                return TradeResult.fail("Collective law caps private stakes in " + target.name()
                        + " at " + plugin.getConfig().getDouble(
                                "stock-market.governance.collective-private-cap-percent", 25)
                        + "% of outstanding - the collective holds the rest.");
            }
        }
        if (manager.crossServerDegraded()) {
            return TradeResult.fail(com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL);
        }
        if (manager.shared() != null) {
            return coreBuyShared(buyer, target, shares);
        }
        MarketListing l = listings.get(target.id());
        if (l == null || !l.listed()) {
            return TradeResult.fail(target.name() + " is not listed.");
        }
        if (shares <= 0) {
            return TradeResult.fail("Share count must be positive.");
        }
        MarketMath.Config cfg = cfg();
        int cap = MarketMath.dailyTradeCapShares(l.outstanding(), cfg);
        int already = l.tradedToday().getOrDefault(buyer.key(), 0);
        if (already + shares > cap) {
            return TradeResult.fail("Daily trade cap reached for this holder ("
                    + cap + " shares/day in " + target.name() + ").");
        }
        // SPEC 31: maker inventory fills first (ask-side liquidity
        // that does not consume the pool); the rest issues from the pool.
        int makerFill = Math.min(shares, l.makerShares());
        if (shares - makerFill > l.poolShares()) {
            return TradeResult.fail("Only " + (l.poolShares() + l.makerShares())
                    + " shares remain available (pool + market-maker inventory).");
        }
        double price = l.lastPrice();
        if (price <= 0) {
            return TradeResult.fail(target.name() + " has no close price yet.");
        }
        MarketMath.BuyQuote q = MarketMath.buyQuote(price, shares, cfg);
        if (balanceOf(buyer) < q.totalCost() - 1e-9) {
            return TradeResult.fail(holderName(buyer) + " cannot afford " + CompanyManager.money(q.totalCost()) + ".");
        }
        if (!draw(buyer, q.totalCost())) {
            return TradeResult.fail("The payment could not be drawn.");
        }
        // Pool value enters the treasury; maker-inventory value
        // returns to the maker reserve (principal + bid margin);
        // the spread splits exact: reserve share to the reserve,
        // remainder to the HQ jurisdiction / endowment (SPEC 26/31).
        double makerValue = Math.round(price * makerFill * 100.0) / 100.0;
        double treasuryValue = Math.round((q.value() - makerValue) * 100.0) / 100.0;
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(q.spread(), makerReserveSharePercent());
        target.treasuryDeposit(treasuryValue);
        l.setMakerShares(l.makerShares() - makerFill);
        l.addMakerReserve(makerValue + split.toReserve());
        String spreadRecipient = spreadLabel(
                manager.creditJurisdictionOrEndowment(target, split.routed(), "share spread"),
                split.toReserve());
        noteCapitalFlow(target.id(), treasuryValue);
        if (buyer.type() == MarketMath.HolderType.COMPANY) {
            // Investing is not an operating expense. For a buyback (buyer ==
            // target) both legs land on the same listing; the spread still routes out (SPEC 26).
            noteCapitalFlow(buyer.id(), -q.totalCost());
        }
        l.addShares(buyer.key(), shares);
        l.tradedToday().merge(buyer.key(), shares, Integer::sum);
        save();
        manager.save(); // audit LOW-8: the draw/value legs moved Vault money and company treasuries (companies.yml ledgers)
        syncSharedPair(target, l); // section 20.6.2: the pair lands in the one book
        return TradeResult.ok(shares, q.value(), q.spread(), q.totalCost(), spreadRecipient);
    }

    private TradeResult coreSell(MarketMath.Holder seller, Company target, int shares) {
        if (manager.crossServerDegraded()) {
            return TradeResult.fail(com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL);
        }
        if (manager.shared() != null) {
            return coreSellShared(seller, target, shares);
        }
        MarketListing l = listings.get(target.id());
        if (l == null || !l.listed()) {
            return TradeResult.fail(target.name() + " is not listed.");
        }
        if (shares <= 0) {
            return TradeResult.fail("Share count must be positive.");
        }
        MarketMath.Config cfg = cfg();
        int held = l.sharesOf(seller.key());
        if (held < shares) {
            return TradeResult.fail(holderName(seller) + " holds only " + held + " free shares in "
                    + target.name() + " (pledged shares sit in escrow and cannot be sold).");
        }
        int cap = MarketMath.dailyTradeCapShares(l.outstanding(), cfg);
        int already = l.tradedToday().getOrDefault(seller.key(), 0);
        if (already + shares > cap) {
            return TradeResult.fail("Daily trade cap reached for this holder ("
                    + cap + " shares/day in " + target.name() + ").");
        }
        double price = l.lastPrice();
        if (price <= 0) {
            return TradeResult.fail(target.name() + " has no close price yet.");
        }
        // SPEC 31 liquidity backstop: the treasury redeems what it
        // can above the redemption floor; the reserve-backed maker
        // buys the remainder at its bid, bounded by reserve and the
        // inventory cap. Neither leg can drain the other.
        int treasuryFill = MarketMath.redemptionFill(price, shares, target.treasury(), cfg);
        double bid = makerBidOf(l);
        int makerFill = MarketSimMath.makerSellFill(shares - treasuryFill, l.makerShares(),
                makerCapShares(l), l.makerReserve(), bid);
        int fill = treasuryFill + makerFill;
        if (fill <= 0) {
            return TradeResult.fail(target.name() + "'s treasury cannot redeem shares right now "
                    + "(redemption floor " + CompanyManager.money(cfg.redemptionFloor())
                    + ") and the market maker cannot fund a bid (reserve "
                    + CompanyManager.money(l.makerReserve()) + ").");
        }
        MarketMath.SellQuote q = MarketMath.sellQuote(price, treasuryFill, cfg);
        double makerPayout = Math.round(bid * makerFill * 100.0) / 100.0;
        if (!target.treasuryWithdraw(q.value())) {
            return TradeResult.fail(target.name() + "'s treasury could not cover the redemption.");
        }
        // The treasury pays out the full value on its portion; the
        // seller receives value minus the spread, and the spread
        // splits exact: reserve share to the maker reserve, remainder
        // to the HQ jurisdiction / endowment (SPEC 26/31). The maker
        // portion pays the bid out of the reserve; the bid margin
        // stays in the reserve as the maker's profit (routed, not burned).
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(q.spread(), makerReserveSharePercent());
        String spreadRecipient = spreadLabel(
                manager.creditJurisdictionOrEndowment(target, split.routed(), "share spread"),
                split.toReserve());
        l.addMakerReserve(split.toReserve() - makerPayout);
        l.setMakerShares(l.makerShares() + makerFill);
        double sellerReceives = Math.round((q.sellerReceives() + makerPayout) * 100.0) / 100.0;
        pay(seller, sellerReceives);
        // Share-sale proceeds are garnishable investment income
        // (18.6, realism directive 2026-11-27): the court's share is
        // drawn the moment the proceeds land.
        garnishPlayerLanding(seller, sellerReceives);
        noteCapitalFlow(target.id(), -q.value());
        if (seller.type() == MarketMath.HolderType.COMPANY) {
            // Divesting is not operating revenue. For a self-redemption both
            // legs land on the same listing and net to the burn.
            noteCapitalFlow(seller.id(), sellerReceives);
        }
        l.addShares(seller.key(), -fill);
        l.tradedToday().merge(seller.key(), fill, Integer::sum);
        save();
        manager.save(); // audit LOW-8: the proceeds leg moved Vault money / a company treasury (companies.yml ledger)
        syncSharedPair(target, l); // section 20.6.2: the pair lands in the one book
        return TradeResult.ok(fill, Math.round(price * fill * 100.0) / 100.0, q.spread(),
                sellerReceives, spreadRecipient);
    }

    /**
     * The unified-book buy (20.6.2, L2 fix): every judgment - the
     * daily cap against the holder's trades on BOTH servers, the
     * pool, the price, the redemption-side treasury - reads the
     * FRESH shared records, and the write runs the journal protocol
     * (20.6.3): both records are re-read under the canonical locks,
     * the listing delta is re-applied onto the LOCKED listing (cap
     * and pool re-checked there), the treasury leg is a delta on the
     * LOCKED company record, the journal covers the gap, and the
     * journal is deleted on commit. If the pair write refuses, the
     * trade never happened: the external leg - always the refundable
     * leg - is refunded whole and the refusal is the section 20.11.1
     * voice. There is no committed-local-diverged state any more.
     */
    private TradeResult coreBuyShared(MarketMath.Holder buyer, Company target, int shares) {
        var shared = manager.shared();
        Company coF = manager.freshCompany(target.id());
        MarketListing lF = freshListing(target.id());
        if (coF == null) {
            return TradeResult.fail("No such company.");
        }
        if (lF == null || !lF.listed()) {
            return TradeResult.fail(target.name() + " is not listed.");
        }
        if (shares <= 0) {
            return TradeResult.fail("Share count must be positive.");
        }
        MarketMath.Config cfg = cfg();
        int cap = MarketMath.dailyTradeCapShares(lF.outstanding(), cfg);
        int already = lF.tradedToday().getOrDefault(buyer.key(), 0);
        if (already + shares > cap) {
            return TradeResult.fail("Daily trade cap reached for this holder ("
                    + cap + " shares/day in " + target.name() + ").");
        }
        // SPEC 31: maker inventory fills first, pool issues the rest.
        int makerFill = Math.min(shares, lF.makerShares());
        if (shares - makerFill > lF.poolShares()) {
            return TradeResult.fail("Only " + (lF.poolShares() + lF.makerShares())
                    + " shares remain available (pool + market-maker inventory).");
        }
        double price = lF.lastPrice();
        if (price <= 0) {
            return TradeResult.fail(target.name() + " has no close price yet.");
        }
        MarketMath.BuyQuote q = MarketMath.buyQuote(price, shares, cfg);
        if (balanceOf(buyer) < q.totalCost() - 1e-9) {
            return TradeResult.fail(holderName(buyer) + " cannot afford " + CompanyManager.money(q.totalCost()) + ".");
        }
        if (!draw(buyer, q.totalCost())) {
            return TradeResult.fail("The payment could not be drawn.");
        }
        // SPEC 26/31: spread recipient judged on the FRESH record (HQ
        // jurisdiction anchor travels with it); no jurisdiction =
        // endowment-fund credited inside the same pair mutation. The
        // reserve share and maker-inventory value land in the listing
        // leg of the SAME pair mutation - atomic with the trade.
        double makerValue = Math.round(price * makerFill * 100.0) / 100.0;
        double treasuryValue = Math.round((q.value() - makerValue) * 100.0) / 100.0;
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(q.spread(), makerReserveSharePercent());
        FactionsHook.FactionInfo spreadJurisdiction = manager.jurisdictionOf(coF);
        var result = shared.transactPair(target.id(),
                fields -> {
                    double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
                    fields.put("treasury", Double.toString(t + treasuryValue));
                    if (spreadJurisdiction == null && split.routed() > 0) {
                        double e = Double.parseDouble(fields.getOrDefault("endowment-fund", "0"));
                        fields.put("endowment-fund", Double.toString(e + split.routed()));
                    }
                    return fields;
                },
                fields -> {
                    MarketListing tmp = com.argutus.companies.logic.RecordCodec.decodeListing(fields);
                    if (!tmp.listed()
                            || tmp.tradedToday().getOrDefault(buyer.key(), 0) + shares > cap
                            || tmp.makerShares() < makerFill
                            || shares - makerFill > tmp.poolShares()) {
                        return null; // the locked record no longer supports this trade: refuse, write nothing
                    }
                    tmp.addShares(buyer.key(), shares);
                    tmp.tradedToday().merge(buyer.key(), shares, Integer::sum);
                    tmp.setMakerShares(tmp.makerShares() - makerFill);
                    tmp.addMakerReserve(makerValue + split.toReserve());
                    // Value entering the treasury is capital, not earnings (19.5).
                    tmp.addCapitalFlow(treasuryValue);
                    return com.argutus.companies.logic.RecordCodec.encodeListing(tmp);
                },
                treasuryValue);
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            pay(buyer, q.totalCost()); // the external leg is always the refundable leg (20.6.2)
            return TradeResult.fail(com.argutus.companies.logic.CrossServerMath.CONFLICT_REFUSAL);
        }
        String spreadRecipient = spreadLabel(
                routeSpreadShared(target, spreadJurisdiction, split.routed()), split.toReserve());
        absorbPair(target.id());
        if (buyer.type() == MarketMath.HolderType.COMPANY) {
            // Investing is not an operating expense (19.5); for a
            // buyback both legs land on the same listing; the spread still routes out (SPEC 26).
            noteCapitalFlow(buyer.id(), -q.totalCost());
        }
        save();
        manager.save();
        return TradeResult.ok(shares, q.value(), q.spread(), q.totalCost(), spreadRecipient);
    }

    /**
     * The unified-book sell (20.6.2, L2 fix): judged on the fresh
     * records like the buy, and ordered so the external leg is LAST -
     * the pair write (treasury redemption inside it, re-checked
     * against the LOCKED treasury) commits before the seller is
     * paid, so a refused write leaves every coin where it was.
     */
    private TradeResult coreSellShared(MarketMath.Holder seller, Company target, int shares) {
        var shared = manager.shared();
        Company coF = manager.freshCompany(target.id());
        MarketListing lF = freshListing(target.id());
        if (coF == null) {
            return TradeResult.fail("No such company.");
        }
        if (lF == null || !lF.listed()) {
            return TradeResult.fail(target.name() + " is not listed.");
        }
        if (shares <= 0) {
            return TradeResult.fail("Share count must be positive.");
        }
        MarketMath.Config cfg = cfg();
        int held = lF.sharesOf(seller.key());
        if (held < shares) {
            return TradeResult.fail(holderName(seller) + " holds only " + held + " free shares in "
                    + target.name() + " (pledged shares sit in escrow and cannot be sold).");
        }
        int cap = MarketMath.dailyTradeCapShares(lF.outstanding(), cfg);
        int already = lF.tradedToday().getOrDefault(seller.key(), 0);
        if (already + shares > cap) {
            return TradeResult.fail("Daily trade cap reached for this holder ("
                    + cap + " shares/day in " + target.name() + ").");
        }
        double price = lF.lastPrice();
        if (price <= 0) {
            return TradeResult.fail(target.name() + " has no close price yet.");
        }
        // SPEC 31 liquidity backstop, judged on the FRESH records:
        // treasury redemption above the floor, maker bid for the rest.
        int treasuryFill = MarketMath.redemptionFill(price, shares, coF.treasury(), cfg);
        double bid = makerBidOf(lF);
        int makerCap = makerCapShares(lF);
        int makerFill = MarketSimMath.makerSellFill(shares - treasuryFill, lF.makerShares(),
                makerCap, lF.makerReserve(), bid);
        int fill = treasuryFill + makerFill;
        if (fill <= 0) {
            return TradeResult.fail(target.name() + "'s treasury cannot redeem shares right now "
                    + "(redemption floor " + CompanyManager.money(cfg.redemptionFloor())
                    + ") and the market maker cannot fund a bid (reserve "
                    + CompanyManager.money(lF.makerReserve()) + ").");
        }
        MarketMath.SellQuote q = MarketMath.sellQuote(price, treasuryFill, cfg);
        double makerPayout = Math.round(bid * makerFill * 100.0) / 100.0;
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(q.spread(), makerReserveSharePercent());
        // SPEC 26/31: spread recipient judged on the FRESH record; no
        // jurisdiction = endowment-fund credited in the pair mutation.
        FactionsHook.FactionInfo spreadJurisdiction = manager.jurisdictionOf(coF);
        var result = shared.transactPair(target.id(),
                fields -> {
                    double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
                    if (t < q.value()) {
                        return null; // the locked treasury cannot redeem: refuse, write nothing
                    }
                    fields.put("treasury", Double.toString(t - q.value()));
                    if (spreadJurisdiction == null && split.routed() > 0) {
                        double e = Double.parseDouble(fields.getOrDefault("endowment-fund", "0"));
                        fields.put("endowment-fund", Double.toString(e + split.routed()));
                    }
                    return fields;
                },
                fields -> {
                    MarketListing tmp = com.argutus.companies.logic.RecordCodec.decodeListing(fields);
                    if (!tmp.listed()
                            || tmp.sharesOf(seller.key()) < fill
                            || tmp.tradedToday().getOrDefault(seller.key(), 0) + fill > cap
                            || tmp.makerShares() + makerFill > makerCap
                            || tmp.makerReserve() + split.toReserve() < makerPayout - 1e-9) {
                        return null; // locked reserve/inventory no longer funds the maker leg
                    }
                    tmp.addShares(seller.key(), -fill);
                    tmp.tradedToday().merge(seller.key(), fill, Integer::sum);
                    tmp.setMakerShares(tmp.makerShares() + makerFill);
                    tmp.addMakerReserve(split.toReserve() - makerPayout);
                    // A redemption is a capital flow out, never an operating loss (19.5).
                    tmp.addCapitalFlow(-q.value());
                    return com.argutus.companies.logic.RecordCodec.encodeListing(tmp);
                },
                -q.value());
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            return TradeResult.fail(com.argutus.companies.logic.CrossServerMath.CONFLICT_REFUSAL);
        }
        // The treasury paid out the full value inside the pair write;
        // the seller receives value minus the spread plus the maker
        // bid payout, and the spread splits reserve/HQ/endowment
        // (SPEC 26/31). Proceeds are garnishable (18.6).
        String spreadRecipient = spreadLabel(
                routeSpreadShared(target, spreadJurisdiction, split.routed()), split.toReserve());
        double sellerReceives = Math.round((q.sellerReceives() + makerPayout) * 100.0) / 100.0;
        pay(seller, sellerReceives);
        garnishPlayerLanding(seller, sellerReceives);
        absorbPair(target.id());
        if (seller.type() == MarketMath.HolderType.COMPANY) {
            // Divesting is not operating revenue (19.5).
            noteCapitalFlow(seller.id(), sellerReceives);
        }
        save();
        manager.save();
        return TradeResult.ok(fill, Math.round(price * fill * 100.0) / 100.0, q.spread(),
                sellerReceives, spreadRecipient);
    }

    // ---------- control & board (19.8) ----------

    public String claimBoardSeat(Player actor, MarketMath.Holder holder, Company target, Player nominee) {
        String auth = authorizeHolder(actor, holder);
        if (auth != null) {
            return auth;
        }
        String refusal = manager.sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        manager.refreshCompany(target);
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (holder.type() == MarketMath.HolderType.COMPANY && holder.id().equals(target.id())) {
            return "A company cannot seat itself on its own board.";
        }
        if (!MarketMath.isBoardSeat(l.sharesOf(holder.key()), l.outstanding(), cfg())) {
            return holderName(holder) + " holds under the board-seat threshold ("
                    + cfg().boardSeatPercent() + "% of outstanding).";
        }
        int boardCap = plugin.getConfig().getInt("company.board-cap", 5);
        if (target.board().size() >= boardCap) {
            return "The board is full (" + boardCap + ").";
        }
        if (target.board().contains(nominee.getUniqueId()) || target.ceo().equals(nominee.getUniqueId())) {
            return nominee.getName() + " is already on the board or is the CEO.";
        }
        Company other = manager.companyOf(nominee.getUniqueId());
        if (other != null && other != target) {
            return nominee.getName() + " already belongs to another company.";
        }
        target.employees().remove(nominee.getUniqueId());
        target.board().add(nominee.getUniqueId());
        manager.announce(target, nominee.getName() + " takes a board seat on the strength of "
                + holderName(holder) + "'s shareholding (" + l.sharesOf(holder.key()) + " shares).");
        save();
        manager.save();
        return null;
    }

    public String exerciseControl(Player actor, MarketMath.Holder holder, Company target, Player appointee) {
        String auth = authorizeHolder(actor, holder);
        if (auth != null) {
            return auth;
        }
        String refusal = manager.sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        manager.refreshCompany(target);
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (holder.type() == MarketMath.HolderType.COMPANY && holder.id().equals(target.id())) {
            return "A company cannot exercise control over itself.";
        }
        MarketMath.Config cfg = cfg();
        int shares = l.sharesOf(holder.key());
        if (!MarketMath.isControl(shares, l.outstanding(), cfg)) {
            return holderName(holder) + " holds " + shares + " of " + l.outstanding()
                    + " shares - control needs strictly more than " + cfg.controlPercent() + "%.";
        }
        // Section 23 (1.3.21): the Fascist golden share vetoes a
        // private control exercise in a strategic firm.
        if (GovernanceMath.goldenShareVetoes(homeGovernment(target), target.industry(),
                strategicIndustries(), stateShares(l), holder.key(), false)) {
            return "The state golden share in " + target.name()
                    + " vetoes this control exercise - strategic firms answer to the state.";
        }
        Long since = l.controlSince().get(holder.key());
        long holdMs = cfg.controlHoldingDays() * 86_400_000L;
        if (since == null || System.currentTimeMillis() - since < holdMs) {
            return "Control must be HELD through " + cfg.controlHoldingDays()
                    + " daily close(s) before it can be exercised - the position is too new.";
        }
        long cooldownMs = plugin.getConfig().getLong("pushout.cooldown-days", 7) * 86_400_000L;
        if (System.currentTimeMillis() - target.lastPushoutAt() < cooldownMs) {
            return "Leadership changes are on cooldown for this company (the section 4 pushout cooldown).";
        }
        Company other = manager.companyOf(appointee.getUniqueId());
        if (other != null && other != target) {
            return appointee.getName() + " already belongs to another company.";
        }
        UUID oldCeo = target.ceo();
        target.employees().remove(appointee.getUniqueId());
        target.board().remove(appointee.getUniqueId());
        target.setCeo(appointee.getUniqueId());
        if (!oldCeo.equals(appointee.getUniqueId())) {
            target.employees().put(oldCeo, System.currentTimeMillis());
        }
        target.setLastPushoutAt(System.currentTimeMillis());
        manager.announce(target, "CONTROL EXERCISED: " + holderName(holder) + " ("
                + shares + " shares) installs " + appointee.getName() + " as CEO.");
        CompanyEvents.pushout(plugin, target, appointee.getName());
        save();
        manager.save();
        return null;
    }

    // ---------- shareholder governance seam (SPEC section 23, 1.3.21) ----------

    /** Home government for governance law: HQ territory first, home faction second. */
    private String homeGovernment(Company co) {
        String gov = manager.hqGovernment(co);
        return gov != null ? gov : manager.homeGovernmentOf(co);
    }

    private java.util.Set<String> strategicIndustries() {
        java.util.Set<String> out = new HashSet<>();
        for (String x : plugin.getConfig().getString(
                "stock-market.governance.golden-share-strategic-industries", "miner,banking,hunter").split(","))
            if (!x.isBlank()) out.add(x.trim().toLowerCase());
        return out;
    }

    /** Shares held by any FACTION (state) holder — the golden share's weight. */
    private int stateShares(MarketListing l) {
        int n = 0;
        for (var e : l.holdings().entrySet())
            if (e.getKey().startsWith("FACTION:")) n += Math.max(0, e.getValue());
        return n;
    }

    /**
     * Section 23 system buy: a COMPANY holder accumulates through the
     * SAME core trade path as every holder (close price, spread routed per SPEC 26,
     * daily cap, Collective cap). No Player actor exists — ArgutusNPCs
     * is the actor (the citizenBuy 19.15 posture); players can never
     * reach this path. Returns an error string, or null on success.
     */
    public String companyBuy(UUID buyerCompanyId, UUID targetId, int shares) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        if (manager.byId(buyerCompanyId) == null) return "No such acquiring company.";
        if (buyerCompanyId.equals(targetId)) return "A company cannot raid itself.";
        return coreBuy(new MarketMath.Holder(MarketMath.HolderType.COMPANY, buyerCompanyId),
                target, shares, false).error();
    }

    // ---------- SPEC 31 public API (NPCs reflective-optional) ----------

    /** Shares a company holder holds in a target listing (fresh book read). */
    public int companyShares(UUID holderCompanyId, UUID targetId) {
        MarketListing l = freshListing(targetId);
        if (l == null || holderCompanyId == null) {
            return 0;
        }
        return l.sharesOf(new MarketMath.Holder(MarketMath.HolderType.COMPANY, holderCompanyId).key());
    }

    /**
     * SPEC 31: a COMPANY holder sells through the SAME core trade
     * path as every holder (close price, spread split reserve/HQ/
     * endowment, daily cap, treasury redemption floor + maker
     * backstop). Own-share guard consistent with companyBuy: a
     * company cannot sell its own shares through this seam (the
     * self-holding is treasury stock, not a market position).
     * Returns an error string, or null on success.
     */
    public String companySell(UUID sellerCompanyId, UUID targetId, int shares) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        if (manager.byId(sellerCompanyId) == null) return "No such selling company.";
        if (sellerCompanyId.equals(targetId)) return "A company cannot sell its own shares.";
        return coreSell(new MarketMath.Holder(MarketMath.HolderType.COMPANY, sellerCompanyId),
                target, shares).error();
    }

    /**
     * Settled BOOK value per share (the citizen/machine reference,
     * audit C-4/C-8): settled net closes when a settled history
     * exists, else live book. 0 when unlisted/unknown. Sentiment
     * never enters this number - machines price settled value.
     */
    public double referenceValue(UUID targetId) {
        Company co = manager.shared() != null ? manager.freshCompany(targetId) : manager.byId(targetId);
        MarketListing l = freshListing(targetId);
        if (co == null || l == null || !l.listed()) {
            return 0;
        }
        return settledBookReference(co, l, cfg());
    }

    /** Current bounded news sentiment in [-cap, cap]; 0 when unlisted/unknown. */
    public double sentiment(UUID targetId) {
        MarketListing l = freshListing(targetId);
        return l == null || !l.listed() ? 0
                : MarketSimMath.clampSentiment(l.sentiment(), sentimentCap());
    }

    /**
     * Apply a news/sentiment delta (SPEC 31): bounded clamp, the
     * headline is recorded and announced, sentiment decays at every
     * close. Persisted on the listing (local + shared sync through
     * the existing field pattern). Returns error or null.
     */
    public String applyMarketSentiment(UUID targetId, double delta, String headline) {
        Company co = manager.byId(targetId);
        if (co == null) return "No such company.";
        if (Double.isNaN(delta) || Double.isInfinite(delta)) return "Sentiment delta must be a number.";
        if (manager.crossServerDegraded()) {
            return com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL;
        }
        MarketListing l = listings.get(targetId);
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) return co.name() + " is not listed.";
        String clean = headline == null ? "" : headline.replaceAll("[\\u0000-\\u001f§]", " ").trim();
        if (clean.length() > 120) {
            clean = clean.substring(0, 120).trim();
        }
        l.setSentiment(MarketSimMath.applySentiment(l.sentiment(), delta, sentimentCap()));
        if (!clean.isEmpty()) {
            l.setSentimentHeadline(clean);
        }
        manager.announce(co, "Market news: " + (clean.isEmpty() ? co.name() : "\"" + clean + "\"")
                + " - sentiment now " + String.format(java.util.Locale.ROOT, "%+.1f%%", l.sentiment() * 100.0)
                + " (bounded, decays at the close).");
        save();
        syncSharedListing(l);
        return null;
    }

    /** One-line earnings report from measured ring/treasury/policy/price/sentiment. */
    public String earningsReportLine(UUID targetId) {
        Company co = manager.shared() != null ? manager.freshCompany(targetId) : manager.byId(targetId);
        if (co == null) return "No such company.";
        MarketListing l = freshListing(targetId);
        if (l == null || !l.listed()) return co.name() + " is not listed on the stock market.";
        return earningsLineFor(co, l);
    }

    /** Earnings line from a known listing (the close reads its just-closed local state). */
    private String earningsLineFor(Company co, MarketListing l) {
        StringBuilder sb = new StringBuilder(MarketSimMath.earningsLine(co.name(),
                MarketMath.average(l.earningsRing()), l.earningsRing().size(), co.treasury(),
                l.payoutRatio(), l.lastPrice(),
                MarketSimMath.clampSentiment(l.sentiment(), sentimentCap()), l.sentimentHeadline()));
        String citizens = citizenStakeLine(l);
        if (citizens != null) {
            sb.append(" ").append(citizens).append(".");
        }
        String companies = companyHoldersLine(l);
        if (companies != null) {
            sb.append(" ").append(companies).append(".");
        }
        return sb.toString();
    }

    /** Maker bid per share; 0 = no honest bid (empty reserve / inventory cap). */
    public double makerBid(UUID targetId) {
        MarketListing l = freshListing(targetId);
        return l == null || !l.listed() ? 0 : makerBidOf(l);
    }

    /** Maker ask per share; 0 = no inventory to sell. */
    public double makerAsk(UUID targetId) {
        MarketListing l = freshListing(targetId);
        return l == null || !l.listed() ? 0 : makerAskOf(l);
    }

    /** One-line market-maker readout (quotes, reserve, inventory). */
    public String marketMakerLine(UUID targetId) {
        Company co = manager.byId(targetId);
        if (co == null) return "No such company.";
        MarketListing l = freshListing(targetId);
        if (l == null || !l.listed()) return co.name() + " is not listed on the stock market.";
        return makerLineFor(co, l);
    }

    private String makerLineFor(Company co, MarketListing l) {
        return MarketSimMath.makerLine(co.name(), makerBidOf(l), makerAskOf(l),
                l.makerReserve(), l.makerShares(), makerCapShares(l));
    }

    /**
     * Top company holders line for the info surfaces (SPEC 31):
     * names NPC companies as such; the self-holding is excluded.
     * Null when no other company holds shares.
     */
    public String companyHoldersLine(MarketListing l) {
        String self = new MarketMath.Holder(MarketMath.HolderType.COMPANY, l.companyId()).key();
        List<Map.Entry<String, Integer>> holders = new ArrayList<>();
        for (Map.Entry<String, Integer> e : l.holdings().entrySet()) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h != null && h.type() == MarketMath.HolderType.COMPANY
                    && e.getValue() > 0 && !e.getKey().equals(self)) {
                holders.add(e);
            }
        }
        if (holders.isEmpty()) {
            return null;
        }
        holders.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : holders.subList(0, Math.min(3, holders.size()))) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            Company holderCo = manager.byId(h.id());
            MarketListing holderListing = listings.get(h.id());
            boolean npc = holderCo != null && (holderCo.npcBank()
                    || (holderListing != null && holderListing.npcTrader()));
            parts.add(holderName(h) + (npc ? " (NPC company)" : "") + " " + e.getValue());
        }
        return "Company holders: " + String.join(", ", parts) + " shares";
    }

    /** Section 23: the state takes its golden share through the same core path. */
    public String factionBuy(UUID factionId, UUID targetId, int shares) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        return coreBuy(new MarketMath.Holder(MarketMath.HolderType.FACTION, factionId),
                target, shares, false).error();
    }

    /**
     * Section 23: a shareholder vote installs a CEO. The vote (NPCs
     * section 92) is the authority; this seam executes it through the
     * registry's own bookkeeping — refresh first, old CEO to the
     * employee roster, pushout cooldown stamped, announced, saved —
     * exactly the exerciseControl write shape. The golden share vetoes
     * unless the state approved. Returns error or null.
     */
    public String governanceInstallCeo(UUID targetId, UUID appointee, boolean stateApproved,
                                       String reason) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        if (appointee == null) return "No appointee named.";
        String refusal = manager.sharedRefusalOrNull();
        if (refusal != null) return refusal;
        manager.refreshCompany(target);
        MarketListing l = listings.get(target.id());
        if (l != null) refreshListing(l);
        if (l != null && GovernanceMath.goldenShareVetoes(homeGovernment(target), target.industry(),
                strategicIndustries(), stateShares(l),
                new MarketMath.Holder(MarketMath.HolderType.PLAYER, appointee).key(), stateApproved)) {
            return "The state golden share in " + target.name() + " vetoes this CEO installation.";
        }
        Company other = manager.companyOf(appointee);
        if (other != null && other != target) {
            return "The appointee already belongs to another company.";
        }
        UUID oldCeo = target.ceo();
        target.employees().remove(appointee);
        target.board().remove(appointee);
        target.setCeo(appointee);
        if (!oldCeo.equals(appointee)) target.employees().put(oldCeo, System.currentTimeMillis());
        target.setLastPushoutAt(System.currentTimeMillis());
        manager.announce(target, "SHAREHOLDER VOTE: " + manager.playerName(appointee)
                + " is installed as CEO of " + target.name()
                + (reason == null || reason.isBlank() ? "." : " (" + reason + ")."));
        CompanyEvents.pushout(plugin, target, manager.playerName(appointee));
        save();
        manager.save();
        return null;
    }

    /**
     * Section 23 poison pill: issue pool shares pro-rata to every
     * holder except the raider (GovernanceMath.poisonPillSplit),
     * diluting the raider's stake. Returns shares issued (0 = the
     * pill could not fire: unlisted, empty pool, no eligible holders).
     */
    public int poisonPillDilute(UUID targetId, String raiderKey, double dilutionFraction) {
        Company target = manager.byId(targetId);
        if (target == null || raiderKey == null) return 0;
        if (manager.crossServerDegraded()) return 0;
        MarketListing l = listings.get(target.id());
        if (l != null) refreshListing(l);
        if (l == null || !l.listed()) return 0;
        String selfKey = new MarketMath.Holder(MarketMath.HolderType.COMPANY, target.id()).key();
        var split = GovernanceMath.poisonPillSplit(l.holdings(), raiderKey, selfKey,
                l.poolShares(), dilutionFraction,
                plugin.getConfig().getDouble("stock-market.governance.poison-pill-max-dilution-percent", 50));
        int issued = 0;
        for (var e : split.entrySet()) { l.addShares(e.getKey(), e.getValue()); issued += e.getValue(); }
        if (issued > 0) {
            manager.announce(target, "POISON PILL: " + target.name() + " issues " + issued
                    + " shares to existing holders - the raider is diluted.");
            save();
            syncSharedListing(l);
            manager.save();
        }
        return issued;
    }

    /** Section 23: shareholder dividend pressure sets the payout ratio through the registry. */
    public String setPayoutRatioSystem(UUID targetId, double ratio) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        MarketListing l = listings.get(target.id());
        if (l != null) refreshListing(l);
        if (l == null || !l.listed()) return target.name() + " is not listed.";
        l.setPayoutRatio(ratio);
        save();
        syncSharedListing(l);
        return null;
    }

    /** Section 23 merger: the acquirer becomes the parent; the subsidiary keeps its claims and crew. */
    public String setParentCompanySystem(UUID targetId, UUID parentId) {
        Company target = manager.byId(targetId);
        if (target == null) return "No such company.";
        if (parentId != null && manager.byId(parentId) == null) return "No such acquiring company.";
        String refusal = manager.sharedRefusalOrNull();
        if (refusal != null) return refusal;
        manager.refreshCompany(target);
        target.setParentCompany(parentId);
        save();
        manager.save();
        return null;
    }

    // ---------- section 18 pledge escrows (19.8: ONE ownership model) ----------

    /**
     * Escrow a listed borrower company's equity pledge as real shares.
     * Drawn PLEDGOR-FIRST (19.8, as RESOLVED by Tyler's realism
     * directive, 2026-11-27 23:37 EST - superseding the F2 pro-rata
     * draw): the shares come from the pledgor's free holding first
     * (the borrowing company's CEO, then the company's own
     * self-holding - the 1.2.0 single-source behaviour); minorities'
     * shares are NEVER drawn. The listing records the per-holder
     * source split, and a release restores each holder exactly. If
     * the pledgor's holding is short of the pledge, the escrow is
     * partial and the section 18 percent record remains the
     * backstop for the shortfall. Returns the shares escrowed.
     */
    public int escrowForLoan(Loan loan) {
        if (loan == null || loan.collateralType() != Loan.CollateralType.EQUITY
                || loan.borrowerType() != Loan.PartyType.COMPANY) {
            return 0;
        }
        if (manager.crossServerDegraded()) {
            return 0; // escrow is shared-book state: refused degraded (20.10); the percent record stands
        }
        MarketListing l = listings.get(loan.borrowerId());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return 0;
        }
        if (l.escrows().containsKey(loan.id())) {
            return l.escrows().get(loan.id());
        }
        Company co = manager.byId(loan.borrowerId());
        if (co == null) {
            return 0;
        }
        // Audit C-2: the percent is clamped to [0,100] (kept from
        // 1.3.1) and the wanted count to the available free float.
        // The DRAW is pledgor-first (realism directive): only the
        // pledgor side's shares can ever be taken.
        int freeFloat = 0;
        for (int n : l.holdings().values()) {
            freeFloat += Math.max(0, n);
        }
        int wanted = MarketMath.escrowWanted(loan.equityPercent(), l.outstanding(), freeFloat);
        if (wanted <= 0) {
            return 0;
        }
        Map<String, Integer> draw = MarketMath.pledgorFirstDraw(l.holdings(), wanted, pledgorKeys(co));
        int take = l.applyEscrowDraw(loan.id(), draw);
        if (take <= 0) {
            plugin.getLogger().warning("ArgutusCompanies: equity pledge on listed " + co.name()
                    + " could not escrow shares (the pledgor holds no free shares); the percent record stands.");
            return 0;
        }
        if (take < wanted) {
            plugin.getLogger().warning("ArgutusCompanies: equity pledge on listed " + co.name()
                    + " escrowed " + take + " of " + wanted + " shares (the pledgor's whole free holding); "
                    + "percent record stands for the rest.");
        }
        save();
        return take;
    }

    /** Cure/completion: the escrow dissolves back to its source holders, exactly (19.8). */
    public void releaseEscrow(Loan loan) {
        if (loan == null || manager.crossServerDegraded()) {
            return; // book state: waits out degraded mode (20.10)
        }
        MarketListing l = listings.get(loan.borrowerId());
        if (l == null) {
            return;
        }
        refreshListing(l);
        if (!l.releaseEscrowToSources(loan.id()).isEmpty()) {
            save();
        }
    }

    /** Court-ordered execution: the escrow pool TRANSFERS to the creditor in this registry (19.8). */
    public int transferEscrowToCreditor(Loan loan) {
        if (loan == null || manager.crossServerDegraded()) {
            return 0;
        }
        MarketListing l = listings.get(loan.borrowerId());
        if (l == null) {
            return 0;
        }
        refreshListing(l);
        int shares = l.transferEscrow(loan.id());
        if (shares <= 0) {
            return 0;
        }
        MarketMath.HolderType type = switch (loan.creditorType()) {
            case COMPANY -> MarketMath.HolderType.COMPANY;
            case FACTION -> MarketMath.HolderType.FACTION;
            default -> MarketMath.HolderType.PLAYER;
        };
        l.addShares(new MarketMath.Holder(type, loan.creditorId()).key(), shares);
        save();
        return shares;
    }

    /** A disbanded company's registry entry dies with it (the company, its treasury and its shares are gone). */
    public void handleDisband(Company co) {
        MarketListing gone = listings.get(co.id());
        if (gone != null && gone.makerReserve() > 0) {
            // SPEC 31/26: the reserve routes out before the registry
            // entry dies - disbanding burns no maker money.
            String recipient = manager.creditJurisdictionOrEndowment(co, gone.makerReserve(),
                    "market-maker reserve on disband");
            plugin.getLogger().info("ArgutusCompanies: market-maker reserve "
                    + CompanyManager.money(gone.makerReserve()) + " of disbanded " + co.name()
                    + " routed to " + recipient + ".");
            gone.setMakerReserve(0);
        }
        if (listings.remove(co.id()) != null) {
            if (listingSync() != null) {
                listingSync().forgetListing(co.id());
            }
            save();
        }
    }

    // ---------- the close (19.10) ----------

    /** Called every minute; fires once per Detroit date after the upkeep time, after banking servicing. */
    public void dailyTick() {
        ZonedDateTime now = ZonedDateTime.now(manager.zone());
        LocalTime upkeepTime = LocalTime.parse(plugin.getConfig().getString("upkeep-time", "04:00"));
        String today = LocalDate.now(manager.zone()).toString();
        if (now.toLocalTime().isAfter(upkeepTime) && !today.equals(store.lastCloseDate())) {
            if (manager.shared() != null && !arbitrateUnifiedClose(today, now, upkeepTime)) {
                return; // the other server runs (or is running) the one close
            }
            store.setLastCloseDate(today);
            runClose();
            if (manager.shared() != null) {
                // Stamp + sync every closed listing, then stamp the claim DONE.
                for (Company co : listedCompanies()) {
                    MarketListing l = listings.get(co.id());
                    if (l != null) {
                        l.setLastCloseDate(today);
                        syncSharedPair(co, l);
                    }
                }
                manager.shared().completeClose(today, "listings=" + listedCompanies().size());
            }
            save();
            manager.save();
        }
    }

    /**
     * The one close (20.7, J5): hybrid primary, vanilla standby after
     * the grace, claim-file arbitration, first-up catch-up (this
     * method only runs after the beat on a server whose local stamp
     * says the close has not landed). Returns true when THIS server
     * must run the close now. A DONE claim means the unified close
     * already ran - the local stamp is healed and no close re-runs.
     */
    private boolean arbitrateUnifiedClose(String today, ZonedDateTime now, LocalTime upkeepTime) {
        var shared = manager.shared();
        String me = shared.serverId();
        String primary = plugin.getConfig().getString("cross-server.close-primary-server", "hybrid");
        long grace = plugin.getConfig().getLong("cross-server.close-standby-grace-minutes", 15);
        boolean isPrimary = me.equalsIgnoreCase(primary);
        String state = shared.closeState(today);
        if ("DONE".equals(state)) {
            store.setLastCloseDate(today);
            return false;
        }
        if (!isPrimary) {
            ZonedDateTime beat = now.toLocalDate().atTime(upkeepTime).atZone(manager.zone());
            if (now.isBefore(beat.plusMinutes(grace)) && "NONE".equals(state)) {
                return false; // still inside the primary's grace window
            }
        }
        var result = shared.claimClose(today, System.currentTimeMillis(), grace);
        return switch (result) {
            case CLAIMED, STOLEN, ALREADY_MINE -> true;
            case DONE -> {
                store.setLastCloseDate(today);
                yield false;
            }
            case CLAIMED_BY_OTHER -> false;
        };
    }

    public void runClose() {
        MarketMath.Config cfg = cfg();
        int window = cfg.earningsWindowDays();
        if (manager.shared() != null) {
            // The one close judges the unified book: converge the
            // local copies on the fresh records before sampling (the
            // minute tick's reconciliation already ran; this is the
            // belt-and-braces pass for the runner's own beat).
            for (Company co : listedCompanies()) {
                manager.refreshCompany(co);
                MarketListing l = listings.get(co.id());
                if (l != null) {
                    refreshListing(l);
                }
            }
        }
        // 1.3.13 (quality pass): the listed set is computed ONCE for the
        // whole close. Each step below used to call listedCompanies()
        // afresh — a full scan of every company plus a name sort per
        // step (4x per close). No step changes a company's listed
        // status (estate settlement moves shares, closes/dividends/
        // repricing mutate listing FIELDS only), so every step would
        // have iterated the identical list.
        List<Company> listed = listedCompanies();
        if (manager.shared() != null) {
            // Section 20.7: a listing already stamped with today's
            // close date is skipped - a second runner never re-closes it.
            String today = LocalDate.now(manager.zone()).toString();
            listed.removeIf(co -> {
                MarketListing l = listings.get(co.id());
                return l != null && com.argutus.companies.logic.CrossServerMath
                        .closeAlreadyApplied(l.lastCloseDate(), today);
            });
        }
        // (0) Estate settlement (audit C-6, refined by Tyler's
        // realism directive, 2026-11-27: inheritance BEFORE
        // escheat): shares of citizens the NPCs registry reports
        // dead or departed go FIRST to the citizen's heir, resolved
        // through the NPCs household/succession system (the
        // citizenHeir probe - NPCs' own first-heir rule: a living
        // child of the deceased), where they count normally from
        // then on; only shares with NO heir return to the company's
        // own pool (self-holding). This is a periodic
        // RECONCILIATION against the citizen registry (the
        // citizenReceivable seam), not an event hook: NPCs owns the
        // death/departure state, Companies polls it once per close.
        // When the rail is down, nothing is settled - death cannot
        // be verified, so no citizen's shares move on a guess; an
        // unreadable heir probe reads as "no heir" (pool), never
        // as a confiscation beyond the verified death itself.
        if (citizenRailAvailable()) {
            for (Company co : listed) {
                MarketListing l = listings.get(co.id());
                Map<String, String> settlement = new HashMap<>();
                for (String key : l.holdings().keySet()) {
                    MarketMath.Holder h = MarketMath.Holder.parse(key);
                    if (h != null && h.type() == MarketMath.HolderType.CITIZEN
                            && !npcs.citizenReceivable(h.id())) {
                        UUID heir = npcs.citizenHeir(h.id());
                        String heirKey = heir == null ? null
                                : new MarketMath.Holder(MarketMath.HolderType.CITIZEN, heir).key();
                        settlement.put(key, heirKey);
                    }
                }
                Map<String, Integer> moved = l.settleOrphanShares(selfKey(co), settlement);
                if (!moved.isEmpty()) {
                    int inherited = 0;
                    int pooled = 0;
                    for (Map.Entry<String, Integer> e : moved.entrySet()) {
                        if (settlement.get(e.getKey()) != null) {
                            inherited += e.getValue();
                        } else {
                            pooled += e.getValue();
                        }
                    }
                    StringBuilder note = new StringBuilder("Estate settlement: ");
                    if (inherited > 0) {
                        note.append(inherited).append(" share(s) of departed citizens passed to their heirs");
                    }
                    if (pooled > 0) {
                        if (inherited > 0) {
                            note.append("; ");
                        }
                        note.append(pooled).append(" share(s) with no heir returned to the company pool");
                    }
                    note.append(".");
                    manager.announce(co, note.toString());
                }
            }
        }
        // (1) Sample closes + operating results. Audit C-1: alongside
        // the gross close, sample the NET close (treasury - debt at
        // the same instant) - principal and debt cancel in the same
        // sample, so a loan around the close cannot depress the price.
        for (Company co : listed) {
            MarketListing l = listings.get(co.id());
            double close = co.treasury();
            if (l.hasBaseline()) {
                double result = MarketMath.operatingResult(close, l.treasuryAtLastClose(),
                        l.capitalFlowToday(), l.relatedPartyToday());
                l.earningsRing().add(result);
            } else {
                l.setHasBaseline(true); // first close establishes the baseline; no result is invented
            }
            l.treasuryCloses().add(close);
            l.netCloses().add(close - debtOf(co));
            while (l.earningsRing().size() > window) {
                l.earningsRing().remove(0);
            }
            while (l.treasuryCloses().size() > window) {
                l.treasuryCloses().remove(0);
            }
            while (l.netCloses().size() > window) {
                l.netCloses().remove(0);
            }
            l.setTreasuryAtLastClose(close);
            l.resetCapitalFlow();
            l.resetRelatedParty();
        }
        // (2) Dividends - from measured profits, before repricing (19.7).
        for (Company co : listed) {
            payDividends(co, listings.get(co.id()), cfg);
        }
        // (3) Reprice + control bookkeeping. The price reads the NET
        // close average (audit C-1) and is clamped to the redemption
        // sanity bound against LIVE fundamentals (audit C-7), then
        // recorded in the price history the squeeze-out MAX reads.
        long now = System.currentTimeMillis();
        for (Company co : listed) {
            MarketListing l = listings.get(co.id());
            int n = Math.max(1, l.outstanding());
            double avgNet = MarketMath.average(l.netCloses());
            double avgE = MarketMath.average(l.earningsRing());
            double cap = MarketMath.marketCapNet(avgNet, co.hqKey() != null, co.claims().size(),
                    manager.tierOf(co), avgE, cfg);
            double formula = MarketMath.price(cap, n, cfg);
            double fundamental = MarketMath.fundamentalPrice(co.treasury() - debtOf(co),
                    co.hqKey() != null, co.claims().size(), manager.tierOf(co), avgE, n, cfg);
            l.setPrevPrice(l.lastPrice());
            // SPEC 31: bounded sentiment nudges the close inside its
            // hard cap; fundamentals + the C-7 cap still anchor it,
            // and machines keep pricing settled book (19.9/19.11).
            double nudged = MarketSimMath.sentimentPrice(formula, l.sentiment(), sentimentCap());
            l.setLastPrice(MarketMath.cappedPrice(nudged, fundamental, cfg));
            l.priceHistory().add(l.lastPrice());
            while (l.priceHistory().size() > window) {
                l.priceHistory().remove(0);
            }
            for (String key : new ArrayList<>(l.holdings().keySet())) {
                // The self-holding and citizen holdings never accrue
                // control standing (audit C-5/C-6).
                if (key.equals(selfKey(co)) || MarketMath.isCitizenKey(key)) {
                    l.controlSince().remove(key);
                    continue;
                }
                if (MarketMath.isControl(l.sharesOf(key), l.outstanding(), cfg)) {
                    l.controlSince().putIfAbsent(key, now);
                } else {
                    l.controlSince().remove(key);
                }
            }
            l.tradedToday().clear();
        }
        // (3b) SPEC 31 earnings reports + sentiment decay. Reports
        // publish through the announce seam at the close on the
        // configured cadence (period <= 0 disables); sentiment then
        // decays toward zero so news is a nudge, never a new anchor.
        int reportPeriod = earningsReportPeriodDays();
        for (Company co : listed) {
            MarketListing l = listings.get(co.id());
            l.setClosesSinceReport(l.closesSinceReport() + 1);
            if (reportPeriod > 0 && l.closesSinceReport() >= reportPeriod) {
                l.setClosesSinceReport(0);
                manager.announce(co, earningsLineFor(co, l));
                manager.announce(co, makerLineFor(co, l));
            }
            double decayed = MarketSimMath.decaySentiment(l.sentiment(),
                    sentimentDecayPercent(), sentimentCap());
            l.setSentiment(decayed);
            if (Math.abs(decayed) < 0.001) {
                l.setSentiment(0);
                l.setSentimentHeadline("");
            }
        }
        // (4) The machine step (19.9).
        if (cfg.npcEnabled()) {
            machineStep(cfg);
        }
        save();
    }

    private void payDividends(Company co, MarketListing l, MarketMath.Config cfg) {
        if (co.inDebt()) {
            return; // creditors before shareholders (19.7)
        }
        double avgE = MarketMath.average(l.earningsRing());
        double pool = MarketMath.dividendPool(l.payoutRatio(), avgE, co.treasury(), cfg);
        if (pool <= 0) {
            return;
        }
        Map<String, Integer> splitBase = new HashMap<>(l.holdings());
        // Escrowed shares pay the holders they were drawn FROM, in the
        // same split, while the loans perform (18.4/19.7).
        for (Map.Entry<String, Integer> e : l.escrowDividendBase().entrySet()) {
            splitBase.merge(e.getKey(), e.getValue(), Integer::sum);
        }
        // The company's own holding earns nothing from itself.
        splitBase.remove(new MarketMath.Holder(MarketMath.HolderType.COMPANY, co.id()).key());
        Map<String, Double> split = MarketMath.dividendSplit(pool, splitBase, l.outstanding());
        // SPEC 31 uniform dividend withholding: the climate taxRate
        // of the listing's HQ government (fascist .10, most .05,
        // oligarchy .01, anarchist/warband/wilderness 0), the SAME
        // rate for every holder - player, company, faction, citizen.
        // The treasury withdraws the GROSS; the holder lands the NET;
        // withheld sums route to the HQ faction treasury, else the
        // endowment fund (failed deposit queues there, SPEC 26).
        // Order: withholding first, garnishment (18.6) reads the net
        // that actually landed. A refused/unwritten leg withdraws
        // nothing and withholds nothing - exact, never burned.
        double taxRate = manager.climateOf(manager.hqGovernment(co)).taxRate();
        double paid = 0;
        double paidNet = 0;
        double withheldTotal = 0;
        for (Map.Entry<String, Double> e : split.entrySet()) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h == null || e.getValue() <= 0) {
                continue;
            }
            MarketSimMath.DividendTax tax = MarketSimMath.dividendTax(e.getValue(), taxRate);
            if (h.type() == MarketMath.HolderType.CITIZEN) {
                // Section 20.6.4: a citizen homed on the OTHER server is
                // paid through a payout intent in their home server's
                // inbox - the purse lives there, and money waits in the
                // intent rather than evaporating.
                var shared = manager.shared();
                String citizenHome = l.citizenHome().get(h.id());
                if (shared != null && citizenHome != null && !citizenHome.equals(shared.serverId())) {
                    Map<String, String> intent = new java.util.TreeMap<>();
                    intent.put("kind", "citizen-dividend");
                    intent.put("target", h.id().toString());
                    intent.put("company", co.id().toString());
                    intent.put("amount", Double.toString(tax.net()));
                    intent.put("reason", "dividend");
                    intent.put("close-date", LocalDate.now(manager.zone()).toString());
                    // Withdraw FIRST (the gross), then write the intent (S2's
                    // related half): an intent the treasury never
                    // funded would pay out of thin air at the drain.
                    // A failed write refunds the treasury in full.
                    if (co.treasuryWithdraw(e.getValue())) {
                        if (shared.writePayoutIntent(citizenHome, intent) != null) {
                            paid += e.getValue();
                            paidNet += tax.net();
                            withheldTotal += tax.withheld();
                        } else {
                            co.treasuryDeposit(e.getValue());
                        }
                    }
                    continue;
                }
                // Deposit-FIRST: the purse seam refuses the dead and the
                // departed, and a refused dividend must stay in the
                // treasury, never burn (19.15). The withdraw that follows
                // cannot fail - the pool was clamped against this treasury
                // and the split sums to at most the pool.
                if (citizenRailAvailable() && npcs.citizenPurseDeposit(h.id(), tax.net())
                        && co.treasuryWithdraw(e.getValue())) {
                    paid += e.getValue();
                    paidNet += tax.net();
                    withheldTotal += tax.withheld();
                }
                continue;
            }
            // Section 20.6.4: a FACTION holder whose faction record does
            // not live on this server is paid through a payout intent
            // in its home server's inbox (in a two-server world, the
            // other server), never through a local treasury fiction.
            var sharedF = manager.shared();
            if (h.type() == MarketMath.HolderType.FACTION && sharedF != null
                    && (manager.factions() == null || manager.factions().byId(h.id(), null) == null)) {
                String other = "hybrid".equals(sharedF.serverId()) ? "vanilla" : "hybrid";
                Map<String, String> intent = new java.util.TreeMap<>();
                intent.put("kind", "faction");
                intent.put("target", h.id().toString());
                intent.put("company", co.id().toString());
                intent.put("amount", Double.toString(tax.net()));
                intent.put("reason", "dividend");
                intent.put("close-date", LocalDate.now(manager.zone()).toString());
                // Withdraw first, then write - same S2 ordering as
                // the citizen leg; a failed write refunds in full.
                if (co.treasuryWithdraw(e.getValue())) {
                    if (sharedF.writePayoutIntent(other, intent) != null) {
                        paid += e.getValue();
                        paidNet += tax.net();
                        withheldTotal += tax.withheld();
                    } else {
                        co.treasuryDeposit(e.getValue());
                    }
                }
                continue;
            }
            if (co.treasuryWithdraw(e.getValue())) {
                pay(h, tax.net());
                // Dividends are garnishable investment income (18.6,
                // realism directive 2026-11-27): the court's share is
                // drawn the moment the dividend lands - on the NET,
                // after SPEC 31 withholding.
                garnishPlayerLanding(h, tax.net());
                // No capital note for the receiver: dividend income IS
                // operating for a holding company (19.7), so it flows into
                // the receiver's next operating result un-noted.
                paid += e.getValue();
                paidNet += tax.net();
                withheldTotal += tax.withheld();
            }
        }
        if (paid > 0) {
            // A distribution is a capital flow for the payer, never an operating loss (19.5/19.7).
            l.addCapitalFlow(-paid);
            double withheld = Math.round(withheldTotal * 100.0) / 100.0;
            String taxNote = "";
            if (withheld > 0) {
                String recipient = manager.creditJurisdictionOrEndowment(co, withheld,
                        "dividend withholding tax");
                taxNote = " (" + CompanyManager.money(withheld) + " withheld at "
                        + String.format(java.util.Locale.ROOT, "%.0f%%", taxRate * 100.0)
                        + " for " + recipient + ")";
            }
            manager.announce(co, "Dividend paid: " + CompanyManager.money(paidNet) + " net across "
                    + split.size() + " holder(s) from measured profits" + taxNote + ".");
        }
    }

    // ---------- the machine step (19.9) ----------

    private void machineStep(MarketMath.Config cfg) {
        // NPC companies: flagged listings' treasuries, plus section 18.11 NPC banks automatically.
        for (Company actor : manager.companies().values()) {
            MarketListing actorListing = listings.get(actor.id());
            boolean npc = actor.npcBank() || (actorListing != null && actorListing.npcTrader());
            if (!npc || actor.inDebt()) {
                continue;
            }
            double budget = actor.treasury() * cfg.npcCycleBudgetPercent() / 100.0;
            MarketMath.Holder holder = new MarketMath.Holder(MarketMath.HolderType.COMPANY, actor.id());
            machineTrade(actor, holder, budget, cfg.npcMaxStakePercent(), cfg);
        }
        // Faction Directors: faction treasuries under the 18.9 mandate discipline.
        if (manager.factions() == null) {
            return;
        }
        Set<UUID> factionIds = new HashSet<>();
        for (Company co : manager.companies().values()) {
            if (co.ownerFaction() != null) {
                factionIds.add(co.ownerFaction());
            }
        }
        for (MarketListing l : listings.values()) {
            for (String key : l.holdings().keySet()) {
                MarketMath.Holder h = MarketMath.Holder.parse(key);
                if (h != null && h.type() == MarketMath.HolderType.FACTION) {
                    factionIds.add(h.id());
                }
            }
        }
        for (UUID factionId : factionIds) {
            double balance = manager.factions().treasuryBalance(factionId);
            if (balance <= 0) {
                continue;
            }
            double budget = balance * cfg.directorCycleBudgetPercent() / 100.0;
            Double ceiling = store.directorCeilings().get(factionId);
            if (ceiling != null) {
                if (ceiling <= 0) {
                    continue; // ceiling zero = the Director does not trade for this faction
                }
                double position = 0;
                for (Company co : listedCompanies()) {
                    MarketListing l = listings.get(co.id());
                    MarketMath.Holder fh = new MarketMath.Holder(MarketMath.HolderType.FACTION, factionId);
                    position += l.sharesOf(fh.key()) * l.lastPrice();
                }
                budget = Math.min(budget, Math.max(0, ceiling - position));
            }
            if (budget <= 0) {
                continue;
            }
            MarketMath.Holder holder = new MarketMath.Holder(MarketMath.HolderType.FACTION, factionId);
            machineTrade(null, holder, budget, cfg.directorMaxStakePercent(), cfg);
        }
    }

    /**
     * One machine actor's step: sell positions above the stake cap,
     * then buy toward it - but only at or below SETTLED value (19.9),
     * so a fresh pump cannot be sold into machine liquidity.
     */
    private void machineTrade(Company actorCompany, MarketMath.Holder holder, double budget,
                              double maxStakePercent, MarketMath.Config cfg) {
        double remaining = budget;
        for (Company target : listedCompanies()) {
            if (actorCompany != null && actorCompany.id().equals(target.id())) {
                continue; // no self-dealing by machines
            }
            MarketListing l = listings.get(target.id());
            int held = l.sharesOf(holder.key());
            int capShares = (int) Math.floor(l.outstanding() * maxStakePercent / 100.0);
            if (held > capShares) {
                coreSell(holder, target, held - capShares);
                continue;
            }
            if (remaining <= 0) {
                continue;
            }
            // Audit C-8: machines price on BOOK ONLY (settled net
            // closes, no earnings term) - a pumped earnings ring is
            // simply invisible to machine buy/sell decisions.
            double settled = MarketMath.settledBookPrice(l.netCloses(),
                    target.hqKey() != null, target.claims().size(), manager.tierOf(target),
                    Math.max(1, l.outstanding()), cfg);
            if (settled <= 0 || l.lastPrice() > settled + 1e-9) {
                continue; // priced above settled book: machines do not chase
            }
            int room = MarketMath.stakeRoom(l.outstanding(), held, maxStakePercent);
            int capLeft = MarketMath.dailyTradeCapShares(l.outstanding(), cfg)
                    - l.tradedToday().getOrDefault(holder.key(), 0);
            int want = Math.min(room, Math.min(capLeft, l.poolShares() + l.makerShares())); // SPEC 31: maker inventory is buyable too
            if (want <= 0) {
                continue;
            }
            double perShare = l.lastPrice() * (1 + cfg.spreadPercent() / 100.0);
            int affordable = perShare > 0 ? (int) Math.floor(remaining / perShare + 1e-9) : 0;
            int n = Math.min(want, affordable);
            if (n <= 0) {
                continue;
            }
            TradeResult r = coreBuy(holder, target, n, true);
            if (r.error() == null) {
                remaining -= r.moved();
            }
        }
    }
}
