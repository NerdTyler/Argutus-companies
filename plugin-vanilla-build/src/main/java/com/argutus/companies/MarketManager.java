package com.argutus.companies;

import com.argutus.companies.hook.CompanyEvents;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.logic.GovernanceMath;
import com.argutus.companies.logic.MarketMath;
import com.argutus.companies.logic.MarketSimMath;
import com.argutus.companies.logic.MarketWaveBMath;
import com.argutus.companies.logic.MarketWaveCMath;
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
            if (majority != null && !MarketMath.isCitizenKey(majority) && !MarketMath.isFundKey(majority)) {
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
            // SPEC 32: the index fund trades only through its own
            // unit buy/redeem path - no player acts for the fund.
            case FUND -> "The index fund trades only through index unit buys and redemptions.";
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
            case FUND -> {
                MarketListing book = indexBook(false);
                yield book == null ? 0 : book.fundCash();
            }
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
            case FUND -> {
                MarketListing book = indexBook(true);
                if (book.fundCash() < amount - 1e-9) {
                    yield false;
                }
                book.setFundCash(MarketWaveBMath.round2(book.fundCash() - amount));
                yield true;
            }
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
            case FUND -> {
                MarketListing book = indexBook(true);
                book.setFundCash(MarketWaveBMath.round2(book.fundCash() + amount));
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
            case FUND -> "Argutus Index Fund";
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
        if (l.lentShares() > 0) {
            return co.name() + " cannot delist with " + l.lentShares()
                    + " shares lent out against open short positions - they must cover first.";
        }
        long openOptions = l.options().stream()
                .filter(o -> MarketListing.OptionContract.OPEN.equals(o.status())).count();
        if (openOptions > 0) {
            return co.name() + " cannot delist with " + openOptions
                    + " open option contract(s) - they must expire or settle first.";
        }
        if (l.proxyFight() != null) {
            return co.name() + " cannot delist during a live proxy fight.";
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
        // SPEC 33 press interlock: bad news hits a bank's
        // confidence immediately, before the close re-measures it.
        if (co.isBank() && delta < 0) {
            l.setBankConfidence(MarketWaveCMath.confidenceAfterNews(
                    bankConfidenceOf(co), delta));
        }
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
        // Cross-server ghost: the owner server already settled this
        // book and deleted the shared records - settling the stale
        // local copy again would pay escrow/bond money twice. Drop
        // the ghost unsettled; the owner's settlement stands.
        boolean peerSettledGhost = manager.shared() != null && manager.shared().available()
                && manager.shared().readFresh(
                        com.argutus.companies.store.SharedRecordStore.Kind.LISTING, co.id()) == null
                && manager.byId(co.id()) == null;
        double treasuryBefore = co.treasury();
        double endowmentBefore = co.endowmentFund();
        if (gone != null && !peerSettledGhost) {
            // SPEC 32: wave B books settle before the registry entry
            // dies - shorts force-cover out of escrow (payouts land
            // or route, never burn), the company's own bonds default
            // with a treasury sweep, and paper the company held as an
            // investor (bonds, index units, shorts elsewhere) passes
            // to its CEO rather than stranding under a dead key.
            // SPEC 33: a disbanding bank's depositors share the
            // remaining assets pro-rata (collapse distribution)
            // before any other settlement leg touches the treasury.
            if (co.isBank() && plugin.bank() != null
                    && plugin.bank().totalDeposits(co.id()) > 0) {
                collapseBank(co, "the bank disbands with deposits outstanding");
            }
            // SPEC 33: options on the dying listing cash-settle at
            // the last close (buyer intrinsic, writer remainder);
            // a live proxy fight dies with the registry entry.
            for (MarketListing.OptionContract o : new ArrayList<>(gone.options())) {
                settleOption(co, gone, o, "disband settlement");
            }
            gone.setProxyFight(null);
            if (gone.listed()) {
                for (String key : new ArrayList<>(gone.shorts().keySet())) {
                    MarketMath.Holder holder = MarketMath.Holder.parse(key);
                    MarketListing.ShortPosition pos = gone.shorts().get(key);
                    if (holder != null && pos != null) {
                        coverShort(holder, co, pos.shares(), true);
                    }
                }
            }
            Issuer self = new Issuer(co.id(), co, null, gone, co.name());
            for (MarketListing.BondIssue issue : new ArrayList<>(gone.bondIssues())) {
                if (issue.live()) {
                    if (issue.arrearsPrincipal() <= 0) {
                        issue.setArrearsPrincipal(issue.faceOutstanding());
                    }
                    defaultBond(self, issue);
                }
            }
            String companyKey = new MarketMath.Holder(MarketMath.HolderType.COMPANY, co.id()).key();
            String ceoKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER, co.ceo()).key();
            for (MarketListing book : listings.values()) {
                if (book.companyId().equals(co.id())) {
                    continue;
                }
                MarketListing.ShortPosition pos = book.shorts().remove(companyKey);
                if (pos != null) {
                    book.shorts().merge(ceoKey, pos, (a, b) -> {
                        a.setShares(a.shares() + b.shares());
                        a.setLentFromMaker(a.lentFromMaker() + b.lentFromMaker());
                        a.setProceeds(r2(a.proceeds() + b.proceeds()));
                        a.setCollateral(r2(a.collateral() + b.collateral()));
                        a.setFeesPaid(r2(a.feesPaid() + b.feesPaid()));
                        return a;
                    });
                }
                for (Map<String, Double> holders : book.bondHoldings().values()) {
                    Double face = holders.remove(companyKey);
                    if (face != null && face > 0) {
                        holders.merge(ceoKey, face, Double::sum);
                    }
                }
                for (MarketListing.BondOffer o : book.bondOffers()) {
                    if (o.sellerKey().equals(companyKey)) {
                        o.setSellerKey(ceoKey);
                    }
                }
                Double units = book.fundUnits().remove(companyKey);
                if (units != null && units > 0) {
                    book.fundUnits().merge(ceoKey, units, Double::sum);
                }
                // SPEC 33: the company's option/futures positions
                // elsewhere pass to its CEO like its paper does.
                for (MarketListing.OptionContract o : book.options()) {
                    if (companyKey.equals(o.buyerKey())) {
                        o.setBuyerKey(ceoKey);
                    }
                    if (companyKey.equals(o.writerKey())) {
                        o.setWriterKey(ceoKey);
                    }
                }
                for (MarketListing.FutureContract f : book.futures()) {
                    if (companyKey.equals(f.holderKey())) {
                        f.setHolderKey(ceoKey);
                    }
                }
                if (book.proxyFight() != null) {
                    Boolean vote = book.proxyFight().votes().remove(companyKey);
                    if (vote != null) {
                        book.proxyFight().votes().put(ceoKey, vote);
                    }
                }
            }
        }
        if (gone != null && !peerSettledGhost && gone.makerReserve() > 0) {
            // SPEC 31/26: the reserve routes out before the registry
            // entry dies - disbanding burns no maker money.
            String recipient = manager.creditJurisdictionOrEndowment(co, gone.makerReserve(),
                    "market-maker reserve on disband");
            plugin.getLogger().info("ArgutusCompanies: market-maker reserve "
                    + CompanyManager.money(gone.makerReserve()) + " of disbanded " + co.name()
                    + " routed to " + recipient + ".");
            gone.setMakerReserve(0);
        }
        if (!peerSettledGhost) {
            // Settlement legs that landed in the dying company's own
            // treasury/endowment (cover value, routed reserves) sweep
            // to the CEO like the endowment always has (SPEC 26) -
            // the record is about to die and must strand nothing.
            double stranded = Math.max(0, co.treasury() - treasuryBefore)
                    + Math.max(0, co.endowmentFund() - endowmentBefore);
            if (stranded > 0) {
                co.setTreasury(treasuryBefore);
                co.setEndowmentFund(endowmentBefore);
                manager.deposit(co.ceo(), r2(stranded));
                plugin.getLogger().info("SPEC 32: " + money2(stranded)
                        + " of wave B settlement money swept to the CEO of disbanded " + co.name() + ".");
            }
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
        // (0b) SPEC 32 estate settlement: a dead/departed citizen's
        // wave B positions settle on the same inheritance-before-
        // escheat rule - shorts force-cover with the payout to the
        // heir (else HQ/endowment), bond face passes to the heir
        // (else back to issuer inventory), index units pass to the
        // heir (else escheat to the fund, accruing to the remaining
        // unit holders - no money burns either way).
        if (citizenRailAvailable()) {
            settleWaveBEstate();
            settleWaveCEstate();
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
                if (key.equals(selfKey(co)) || MarketMath.isCitizenKey(key) || MarketMath.isFundKey(key)) {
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
        // (3c) SPEC 32 wave B close: borrow fees + margin judgment
        // at the new close, bond coupons/maturity/defaults over
        // every issuer book, index reserve investment. Runs on the
        // one close runner like every other close step.
        for (Company co : listed) {
            waveBShortClose(co, listings.get(co.id()));
        }
        waveBBondClose();
        // (3d) SPEC 33 wave C close: spot indices, option/futures
        // expiry, proxy windows, bank confidence/crisis.
        waveCClose(listed);
        MarketListing indexBook = indexBook(false);
        if (indexBook != null && indexBook.fundUnitsOutstanding() > 0) {
            investIndexCash(indexBook);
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

    // ---------- SPEC 32 market-sim wave B (1.3.30) ----------
    //
    // Short selling + margin, the bond market, and the realm index
    // fund. Tyler's order 2026-12-11 "add it". Money discipline is
    // the wave A discipline carried through: no mint, no burned
    // money, no leverage creation - a short's escrow is proceeds the
    // treasury really paid plus margin the holder really drew, a
    // bond is a claim on a real issuer treasury (default sweeps
    // distribute only what the sweep took), and the index fund
    // holds actual shares bought through the core trade path as a
    // FUND holder whose money rail is its cash-reserve ledger.
    // State rides the listing record (shorts on the shorted listing,
    // bonds on the issuer's record - a faction issuer's book is a
    // record keyed by the faction id, the fund's book by
    // INDEX_FUND_ID) so local YAML and the shared codec carry it
    // with the existing spine discipline. NPC policy lives in
    // ArgutusNPCs and codes against the public API at the end of
    // this section; players reach the same core through
    // /company market short|cover|margin|bond|index and the GUI.

    /** The index fund's book record id (a listing-shaped record, never listed). */
    public static final UUID INDEX_FUND_ID =
            UUID.nameUUIDFromBytes("argutus-index-fund".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    private double waveBCfg(String key, double dflt) {
        return plugin.getConfig().getDouble("stock-market.wave-b." + key, dflt);
    }

    private int waveBCfgInt(String key, int dflt) {
        return plugin.getConfig().getInt("stock-market.wave-b." + key, dflt);
    }

    // DESIGN DEFAULTS (stock-market.wave-b.*) - none is Tyler-locked.
    private double shortInitialMarginPercent() { return waveBCfg("short-initial-margin-percent", 50); }
    private double shortMaintenancePercent() { return waveBCfg("short-maintenance-margin-percent", 25); }
    private double shortBorrowFeePercent() { return waveBCfg("short-borrow-fee-percent-per-day", 0.10); }
    private double shortInterestCapPercent() { return waveBCfg("short-interest-cap-percent", 20); }
    private double shortPerHolderCapPercent() { return waveBCfg("short-per-holder-cap-percent", 10); }
    private double bondBaseCouponPercent() { return waveBCfg("bond-base-coupon-percent", 2); }
    private double bondMinCouponPercent() { return waveBCfg("bond-min-coupon-percent", 0.5); }
    private double bondMaxCouponPercent() { return waveBCfg("bond-max-coupon-percent", 10); }
    private double bondCreditSpreadFactor() { return waveBCfg("bond-credit-spread-factor-percent", 4); }
    private int bondTermDays() { return Math.max(1, waveBCfgInt("bond-term-days", 30)); }
    private int bondCouponPeriodDays() { return Math.max(1, waveBCfgInt("bond-coupon-period-days", 7)); }
    private double bondCapPercent() { return waveBCfg("bond-cap-percent-of-net-worth", 50); }
    private double bondMinNetWorth() { return waveBCfg("bond-min-net-worth", 1000); }
    private int bondGraceDays() { return Math.max(0, waveBCfgInt("bond-grace-days", 3)); }
    private double bondMissedSentimentHit() { return waveBCfg("bond-missed-sentiment-hit", 0.03); }
    private double bondDefaultSentimentHit() { return waveBCfg("bond-default-sentiment-hit", 0.10); }
    private double indexInitialUnitPrice() { return waveBCfg("index-initial-unit-price", 100); }
    private double indexFeePercent() { return waveBCfg("index-management-fee-percent", 0.5); }
    private double indexReservePercent() { return waveBCfg("index-cash-reserve-percent", 5); }

    private static double r2(double v) {
        return MarketWaveBMath.round2(v);
    }

    private static String money2(double v) {
        return MarketWaveBMath.money(v);
    }

    private String degradedRefusal() {
        return manager.crossServerDegraded()
                ? com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL : null;
    }

    /** Uniform withholding rate: the HQ-government climate rate, like dividends (SPEC 31/32). */
    private double taxRateFor(Company co) {
        return manager.climateOf(manager.hqGovernment(co)).taxRate();
    }

    /** Company treasury balance on the fresh record when the spine is on. */
    private double companyTreasuryBalance(Company co) {
        Company fresh = manager.shared() != null ? manager.freshCompany(co.id()) : co;
        return fresh == null ? 0 : fresh.treasury();
    }

    private boolean withdrawCompanyTreasury(Company co, double amount) {
        if (amount <= 0) {
            return true;
        }
        return manager.shared() != null
                ? manager.companyTreasuryWithdraw(co.id(), amount)
                : co.treasuryWithdraw(amount);
    }

    private boolean depositCompanyTreasury(Company co, double amount) {
        if (amount <= 0) {
            return true;
        }
        return manager.shared() != null
                ? manager.companyTreasuryDeposit(co.id(), amount)
                : co.treasuryDeposit(amount);
    }

    /**
     * Pay a holder and report whether it landed (the wave B legs
     * must never burn a refused payout - callers route it to the
     * jurisdiction/endowment instead, SPEC 26).
     */
    private boolean payChecked(MarketMath.Holder h, double amount) {
        if (amount <= 0) {
            return true;
        }
        return switch (h.type()) {
            case PLAYER -> manager.deposit(h.id(), amount);
            case COMPANY -> manager.byId(h.id()) != null
                    && depositCompanyTreasury(manager.byId(h.id()), amount);
            case FACTION -> manager.factions() != null
                    && manager.factions().treasuryDeposit(h.id(), amount);
            case CITIZEN -> npcs != null && npcs.citizenPurseDeposit(h.id(), amount);
            case FUND -> {
                MarketListing book = indexBook(true);
                book.setFundCash(r2(book.fundCash() + amount));
                yield true;
            }
        };
    }

    // ----- short selling + margin -----

    /**
     * Open (or add to) a short: borrow real shares - maker inventory
     * first, then pool shares issued against the collateral - and
     * sell them into the treasury redemption at the close price
     * minus spread, exactly like a sell (the redemption floor binds:
     * a short cannot drain a treasury below it). Proceeds plus
     * initial margin sit in the escrow ledger on the listing; the
     * spread splits reserve/HQ like every trade spread.
     */
    public String openShort(MarketMath.Holder holder, Company target, int shares) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (holder.type() == MarketMath.HolderType.FUND) {
            return "The index fund does not short.";
        }
        if (holder.type() == MarketMath.HolderType.COMPANY && holder.id().equals(target.id())) {
            return "A company cannot short itself.";
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (shares <= 0) {
            return "Share count must be positive.";
        }
        double price = l.lastPrice();
        if (price <= 0) {
            return target.name() + " has no close price yet.";
        }
        int interestCap = MarketWaveBMath.shortCapShares(l.outstanding(), shortInterestCapPercent());
        if (l.lentShares() + shares > interestCap) {
            return "Short-interest cap reached in " + target.name() + " (" + interestCap
                    + " shares, " + shortInterestCapPercent() + "% of outstanding).";
        }
        MarketListing.ShortPosition existing = l.shorts().get(holder.key());
        int heldShort = existing == null ? 0 : existing.shares();
        int holderCap = MarketWaveBMath.shortCapShares(l.outstanding(), shortPerHolderCapPercent());
        if (heldShort + shares > holderCap) {
            return "Per-holder short cap reached in " + target.name() + " (" + holderCap + " shares).";
        }
        MarketMath.Config cfg = cfg();
        int dailyCap = MarketMath.dailyTradeCapShares(l.outstanding(), cfg);
        if (l.tradedToday().getOrDefault(holder.key(), 0) + shares > dailyCap) {
            return "Daily trade cap reached for this holder (" + dailyCap
                    + " shares/day in " + target.name() + ").";
        }
        int fromMaker = Math.min(shares, l.makerShares());
        int fromPool = shares - fromMaker;
        if (fromPool > l.poolShares()) {
            return "Only " + (l.poolShares() + l.makerShares())
                    + " shares can be borrowed (pool + market-maker inventory).";
        }
        MarketMath.SellQuote q = MarketMath.sellQuote(price, shares, cfg);
        double treasury = companyTreasuryBalance(target);
        if (q.value() > treasury - cfg.redemptionFloor() + 1e-9) {
            return target.name() + "'s treasury cannot fund the short sale above its redemption floor ("
                    + money2(cfg.redemptionFloor()) + ") - the sale value is " + money2(q.value())
                    + " against a treasury of " + money2(treasury) + ".";
        }
        double collateral = MarketWaveBMath.initialMargin(q.value(), shortInitialMarginPercent());
        if (balanceOf(holder) < collateral - 1e-9) {
            return holderName(holder) + " cannot post the " + money2(collateral)
                    + " initial margin (" + shortInitialMarginPercent() + "% of " + money2(q.value()) + ").";
        }
        if (!draw(holder, collateral)) {
            return "The margin collateral could not be drawn.";
        }
        if (!withdrawCompanyTreasury(target, q.value())) {
            payChecked(holder, collateral);
            return target.name() + "'s treasury could not fund the short sale - margin refunded.";
        }
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(q.spread(), makerReserveSharePercent());
        l.setMakerShares(l.makerShares() - fromMaker);
        MarketListing.ShortPosition pos = l.shorts().computeIfAbsent(holder.key(),
                k -> new MarketListing.ShortPosition());
        if (pos.shares() == 0) {
            pos.setOpenedAt(System.currentTimeMillis());
        }
        pos.setShares(pos.shares() + shares);
        pos.setLentFromMaker(pos.lentFromMaker() + fromMaker);
        pos.setProceeds(r2(pos.proceeds() + q.sellerReceives()));
        pos.setCollateral(r2(pos.collateral() + collateral));
        l.addMakerReserve(split.toReserve());
        String spreadRecipient = spreadLabel(
                manager.creditJurisdictionOrEndowment(target, split.routed(), "short-sale spread"),
                split.toReserve());
        l.tradedToday().merge(holder.key(), shares, Integer::sum);
        noteCapitalFlow(target.id(), -q.value());
        if (holder.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(holder.id(), -collateral);
        }
        manager.announce(target, "SHORT: " + holderName(holder) + " shorted " + shares + " shares of "
                + target.name() + " at " + money2(price) + " - proceeds " + money2(q.sellerReceives())
                + " + margin " + money2(collateral) + " held in escrow, spread "
                + money2(q.spread()) + " to " + spreadRecipient + ".");
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /**
     * Cover a short (voluntary, or forced at the close when equity
     * falls below maintenance): buy the shares back from the
     * treasury at the close price plus spread out of the escrow,
     * return them to their lender source (maker inventory / pool),
     * withhold the uniform HQ climate tax on a realised gain, and
     * land the remainder on the holder. A forced cover underwater
     * is capped at the escrow - the loss stops at the collateral.
     * {@code payoutTo} overrides the payout holder (estate
     * settlement pays the heir); null pays the holder, and an
     * unpayable payout routes to the jurisdiction/endowment.
     */
    public String coverShort(MarketMath.Holder holder, Company target, int shares, boolean forced) {
        return coverShort(holder, target, shares, forced, null);
    }

    private String coverShort(MarketMath.Holder holder, Company target, int shares,
                              boolean forced, MarketMath.Holder payoutTo) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        MarketListing.ShortPosition pos = l.shorts().get(holder.key());
        if (pos == null || pos.shares() <= 0) {
            return holderName(holder) + " has no short position in " + target.name() + ".";
        }
        if (shares <= 0) {
            return "Share count must be positive.";
        }
        int cover = Math.min(shares, pos.shares());
        double price = l.lastPrice();
        MarketMath.Config cfg = cfg();
        double taxRate = taxRateFor(target);
        MarketWaveBMath.CoverSettlement s = MarketWaveBMath.coverSettlement(
                pos.proceeds(), pos.collateral(), pos.feesPaid(), pos.shares(), cover,
                price, cfg.spreadPercent(), taxRate);
        if (!forced && s.cappedAtEscrow()) {
            return "The escrow (" + money2(pos.escrow()) + ") cannot fund covering " + cover
                    + " shares at " + money2(price) + " - add margin first, or the close will "
                    + "liquidate the position at the escrow cap.";
        }
        int posShares = pos.shares();
        int lentReturned = cover == posShares ? pos.lentFromMaker()
                : (int) Math.floor((double) pos.lentFromMaker() * cover / posShares);
        double feesReleased = cover == posShares ? pos.feesPaid()
                : r2(pos.feesPaid() * cover / posShares);
        pos.setShares(posShares - cover);
        pos.setLentFromMaker(pos.lentFromMaker() - lentReturned);
        pos.setProceeds(r2(pos.proceeds() - s.releasedProceeds()));
        pos.setCollateral(r2(pos.collateral() - s.releasedCollateral()));
        pos.setFeesPaid(r2(pos.feesPaid() - feesReleased));
        if (pos.shares() <= 0) {
            l.shorts().remove(holder.key());
        }
        l.setMakerShares(l.makerShares() + lentReturned);
        // Money legs, exact: cover value to the treasury (or routed
        // if the treasury is gone), spread split reserve/HQ, gain
        // tax to the HQ jurisdiction/endowment, payout to the holder.
        String valueRecipient = target.name() + " treasury";
        if (s.coverValue() > 0 && !depositCompanyTreasury(target, s.coverValue())) {
            valueRecipient = manager.creditJurisdictionOrEndowment(target, s.coverValue(),
                    "short cover value (treasury unavailable)");
        }
        MarketSimMath.SpreadSplit split = MarketSimMath.spreadSplit(s.coverSpread(),
                makerReserveSharePercent());
        l.addMakerReserve(split.toReserve());
        String spreadRecipient = spreadLabel(
                manager.creditJurisdictionOrEndowment(target, split.routed(), "short-cover spread"),
                split.toReserve());
        String taxRecipient = s.tax() > 0
                ? manager.creditJurisdictionOrEndowment(target, s.tax(), "short-gain withholding tax")
                : "no tax (no realised gain)";
        MarketMath.Holder payee = payoutTo != null ? payoutTo : holder;
        String payoutNote = "";
        if (s.payout() > 0 && !payChecked(payee, s.payout())) {
            String routed = manager.creditJurisdictionOrEndowment(target, s.payout(),
                    "unpayable short payout");
            payoutNote = " Payout could not land on " + holderName(payee) + " - routed to " + routed + ".";
        }
        l.tradedToday().merge(holder.key(), cover, Integer::sum);
        noteCapitalFlow(target.id(), s.coverValue());
        if (holder.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(holder.id(), s.releasedCollateral());
        }
        manager.announce(target, (forced ? "FORCED COVER (margin liquidation): " : "COVER: ")
                + holderName(holder) + " covered " + cover + " shares of " + target.name()
                + " at " + money2(price) + " - cover cost " + money2(s.coverCost())
                + " (" + money2(s.coverValue()) + " to " + valueRecipient + ", spread "
                + money2(s.coverSpread()) + " to " + spreadRecipient + "), realised "
                + (s.realisedGain() >= 0 ? "gain " : "loss ") + money2(Math.abs(s.realisedGain()))
                + ", tax " + money2(s.tax()) + " to " + taxRecipient
                + ", payout " + money2(s.payout()) + " to " + holderName(payee)
                + (s.cappedAtEscrow() ? " (loss capped at the escrow)" : "") + "." + payoutNote);
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /** Add margin collateral, or withdraw excess above the initial requirement. */
    public String adjustMargin(MarketMath.Holder holder, Company target, double amount, boolean withdraw) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        MarketListing.ShortPosition pos = l.shorts().get(holder.key());
        if (pos == null || pos.shares() <= 0) {
            return holderName(holder) + " has no short position in " + target.name() + ".";
        }
        amount = r2(amount);
        if (amount <= 0) {
            return "Amount must be positive.";
        }
        if (!withdraw) {
            if (balanceOf(holder) < amount - 1e-9 || !draw(holder, amount)) {
                return holderName(holder) + " cannot post " + money2(amount) + " of margin.";
            }
            pos.setCollateral(r2(pos.collateral() + amount));
            manager.announce(target, "MARGIN: " + holderName(holder) + " posted " + money2(amount)
                    + " more margin on their " + target.name() + " short (escrow now "
                    + money2(pos.escrow()) + ").");
        } else {
            double value = pos.shares() * l.lastPrice();
            double excess = MarketWaveBMath.shortEquity(pos.escrow(), pos.shares(), l.lastPrice())
                    - MarketWaveBMath.maintenanceRequirement(value, shortInitialMarginPercent());
            double maxOut = Math.min(pos.collateral(), Math.max(0, excess));
            if (amount > maxOut + 1e-9) {
                return "Only " + money2(maxOut) + " of margin is excess above the initial requirement.";
            }
            pos.setCollateral(r2(pos.collateral() - amount));
            if (!payChecked(holder, amount)) {
                pos.setCollateral(r2(pos.collateral() + amount));
                return "The margin withdrawal could not land on " + holderName(holder) + " - nothing moved.";
            }
            manager.announce(target, "MARGIN: " + holderName(holder) + " withdrew " + money2(amount)
                    + " of excess margin from their " + target.name() + " short (escrow now "
                    + money2(pos.escrow()) + ").");
        }
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /** One-line margin readout for a holder's short in a target. */
    public String marginLine(MarketMath.Holder holder, Company target) {
        MarketListing l = freshListing(target.id());
        MarketListing.ShortPosition pos = l == null ? null : l.shorts().get(holder.key());
        if (pos == null || pos.shares() <= 0) {
            return holderName(holder) + " has no short position in " + target.name() + ".";
        }
        double price = l.lastPrice();
        double value = pos.shares() * price;
        double equity = MarketWaveBMath.shortEquity(pos.escrow(), pos.shares(), price);
        return "Short: " + holderName(holder) + " is short " + pos.shares() + " shares of "
                + target.name() + " at " + money2(price) + " (value " + money2(value)
                + ") - escrow " + money2(pos.escrow()) + " (proceeds " + money2(pos.proceeds())
                + " + collateral " + money2(pos.collateral()) + "), equity " + money2(equity)
                + ", maintenance " + money2(MarketWaveBMath.maintenanceRequirement(
                        value, shortMaintenancePercent()))
                + ", borrow fees paid " + money2(pos.feesPaid()) + ".";
    }

    /** Short-interest readout for a listing. */
    public String shortInterestLine(Company target) {
        MarketListing l = freshListing(target.id());
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        return "Short interest in " + target.name() + ": " + l.lentShares() + " shares across "
                + l.shorts().size() + " position(s), cap "
                + MarketWaveBMath.shortCapShares(l.outstanding(), shortInterestCapPercent())
                + " shares (" + shortInterestCapPercent() + "% of outstanding).";
    }

    /** Estate settlement for dead/departed citizens' wave B positions (close step 0b). */
    private void settleWaveBEstate() {
        Set<String> deadKeys = new HashSet<>();
        for (MarketListing book : listings.values()) {
            Set<String> keys = new HashSet<>();
            keys.addAll(book.shorts().keySet());
            book.bondHoldings().values().forEach(m -> keys.addAll(m.keySet()));
            book.bondOffers().forEach(o -> keys.add(o.sellerKey()));
            keys.addAll(book.fundUnits().keySet());
            for (String key : keys) {
                MarketMath.Holder h = MarketMath.Holder.parse(key);
                if (h != null && h.type() == MarketMath.HolderType.CITIZEN
                        && !npcs.citizenReceivable(h.id())) {
                    deadKeys.add(key);
                }
            }
        }
        for (String key : deadKeys) {
            MarketMath.Holder dead = MarketMath.Holder.parse(key);
            UUID heir = npcs.citizenHeir(dead.id());
            String heirKey = heir == null ? null
                    : new MarketMath.Holder(MarketMath.HolderType.CITIZEN, heir).key();
            MarketMath.Holder heirHolder = heir == null ? null
                    : new MarketMath.Holder(MarketMath.HolderType.CITIZEN, heir);
            for (Company co : listedCompanies()) {
                MarketListing l = listings.get(co.id());
                MarketListing.ShortPosition pos = l.shorts().get(key);
                if (pos != null && pos.shares() > 0) {
                    manager.announce(co, "Estate settlement: closing a departed citizen's short in "
                            + co.name() + (heirHolder != null ? " for their heir." : " (no heir)."));
                    coverShort(dead, co, pos.shares(), true, heirHolder);
                }
            }
            for (MarketListing book : new ArrayList<>(listings.values())) {
                for (Map.Entry<UUID, Map<String, Double>> e
                        : new ArrayList<>(book.bondHoldings().entrySet())) {
                    Double face = e.getValue().remove(key);
                    if (face != null && face > 0) {
                        if (heirKey != null) {
                            book.addBondFace(e.getKey(), heirKey, face);
                        } else {
                            MarketListing.BondIssue issue = book.bondIssue(e.getKey());
                            if (issue != null && issue.live()) {
                                issue.setFaceOutstanding(r2(issue.faceOutstanding() - face));
                                issue.setInventoryFace(r2(issue.inventoryFace() + face));
                            }
                        }
                    }
                }
                for (MarketListing.BondOffer o : new ArrayList<>(book.bondOffers())) {
                    if (o.sellerKey().equals(key)) {
                        if (heirKey != null) {
                            o.setSellerKey(heirKey);
                        } else {
                            MarketListing.BondIssue issue = book.bondIssue(o.issueId());
                            if (issue != null && issue.live()) {
                                issue.setFaceOutstanding(r2(issue.faceOutstanding() - o.face()));
                                issue.setInventoryFace(r2(issue.inventoryFace() + o.face()));
                            }
                            book.bondOffers().remove(o);
                        }
                    }
                }
                Double units = book.fundUnits().remove(key);
                if (units != null && units > 0 && heirKey != null) {
                    book.fundUnits().merge(heirKey, units, Double::sum);
                }
                // No heir: units escheat to the fund (burned; the
                // reserve and shares accrue to remaining holders).
            }
        }
    }

    /**
     * The close's short step: daily borrow fee out of each escrow
     * (uniform withholding at the HQ climate rate; the net fee is
     * the lender's and lands in the maker/lending reserve), then
     * margin judgment at the new close - below maintenance forces
     * liquidation, below initial is a margin call.
     */
    private void waveBShortClose(Company co, MarketListing l) {
        if (l.shorts().isEmpty()) {
            return;
        }
        double price = l.lastPrice();
        double taxRate = taxRateFor(co);
        double feesTotal = 0;
        double withheldTotal = 0;
        for (Map.Entry<String, MarketListing.ShortPosition> e
                : new ArrayList<>(l.shorts().entrySet())) {
            MarketListing.ShortPosition pos = e.getValue();
            double fee = Math.min(MarketWaveBMath.borrowFee(pos.shares(), price, shortBorrowFeePercent()),
                    pos.escrow());
            if (fee > 0) {
                double fromCollateral = Math.min(pos.collateral(), fee);
                pos.setCollateral(r2(pos.collateral() - fromCollateral));
                pos.setProceeds(r2(pos.proceeds() - (fee - fromCollateral)));
                pos.setFeesPaid(r2(pos.feesPaid() + fee));
                double withheld = MarketWaveBMath.floor2(fee * taxRate);
                l.addMakerReserve(r2(fee - withheld));
                if (withheld > 0) {
                    manager.creditJurisdictionOrEndowment(co, withheld, "borrow-fee withholding tax");
                }
                feesTotal += fee;
                withheldTotal += withheld;
            }
        }
        if (feesTotal > 0) {
            manager.announce(co, "Borrow fees on " + co.name() + " shorts: " + money2(r2(feesTotal))
                    + " drawn from escrow (" + money2(r2(feesTotal - withheldTotal))
                    + " to the lending reserve, " + money2(r2(withheldTotal))
                    + " withheld at " + String.format(java.util.Locale.ROOT, "%.0f%%", taxRate * 100.0)
                    + " for the HQ jurisdiction/endowment).");
        }
        for (String key : new ArrayList<>(l.shorts().keySet())) {
            MarketListing.ShortPosition pos = l.shorts().get(key);
            if (pos == null) {
                continue;
            }
            MarketMath.Holder holder = MarketMath.Holder.parse(key);
            if (holder == null) {
                continue;
            }
            if (MarketWaveBMath.belowMaintenance(pos.escrow(), pos.shares(), price,
                    shortMaintenancePercent())) {
                manager.announce(co, "MARGIN CALL FAILED: " + holderName(holder) + "'s short in "
                        + co.name() + " is below maintenance margin - liquidating at the close.");
                coverShort(holder, co, pos.shares(), true);
            } else if (MarketWaveBMath.marginCall(pos.escrow(), pos.shares(), price,
                    shortInitialMarginPercent(), shortMaintenancePercent())) {
                manager.announce(co, "MARGIN CALL: " + holderName(holder) + "'s short in " + co.name()
                        + " has equity " + money2(MarketWaveBMath.shortEquity(
                                pos.escrow(), pos.shares(), price))
                        + " against an initial requirement of "
                        + money2(MarketWaveBMath.maintenanceRequirement(
                                pos.shares() * price, shortInitialMarginPercent()))
                        + " - add margin or cover before it breaches maintenance ("
                        + money2(MarketWaveBMath.maintenanceRequirement(
                                pos.shares() * price, shortMaintenancePercent())) + ").");
            }
        }
    }

    // ----- bond market -----

    /** A bond issuer: a company or a faction, with its book record. */
    private record Issuer(UUID id, Company company, FactionsHook.FactionInfo faction,
                          MarketListing book, String name) {
        boolean isCompany() { return company != null; }
    }

    private Issuer resolveIssuer(UUID issuerId, boolean createBook) {
        if (issuerId == null) {
            return null;
        }
        Company co = manager.byId(issuerId);
        if (co != null) {
            MarketListing book = listings.get(issuerId);
            if (book == null && createBook) {
                book = record(co);
            }
            return book == null ? null : new Issuer(issuerId, co, null, book, co.name());
        }
        if (manager.factions() != null) {
            FactionsHook.FactionInfo f = manager.factions().byId(issuerId, null);
            if (f != null) {
                MarketListing book = listings.get(issuerId);
                if (book == null && createBook) {
                    book = new MarketListing(issuerId);
                    listings.put(issuerId, book);
                }
                return book == null ? null : new Issuer(issuerId, null, f, book, f.name());
            }
        }
        return null;
    }

    private double issuerTreasuryBalance(Issuer issuer) {
        return issuer.isCompany() ? companyTreasuryBalance(issuer.company())
                : manager.factions().treasuryBalance(issuer.id());
    }

    private boolean issuerWithdraw(Issuer issuer, double amount) {
        if (amount <= 0) {
            return true;
        }
        return issuer.isCompany() ? withdrawCompanyTreasury(issuer.company(), amount)
                : manager.factions().treasuryWithdraw(issuer.id(), amount);
    }

    private boolean issuerDeposit(Issuer issuer, double amount) {
        if (amount <= 0) {
            return true;
        }
        return issuer.isCompany() ? depositCompanyTreasury(issuer.company(), amount)
                : manager.factions().treasuryDeposit(issuer.id(), amount);
    }

    /** Issuer credit: book net worth for a company, treasury for a faction. */
    private double issuerNetWorth(Issuer issuer) {
        if (!issuer.isCompany()) {
            return manager.factions().treasuryBalance(issuer.id());
        }
        Company co = manager.shared() != null ? manager.freshCompany(issuer.id()) : issuer.company();
        if (co == null) {
            co = issuer.company();
        }
        return MarketMath.bookCap(co.treasury() - debtOf(co), co.hqKey() != null,
                co.claims().size(), manager.tierOf(co), cfg());
    }

    private double issuerTaxRate(Issuer issuer) {
        return issuer.isCompany() ? taxRateFor(issuer.company())
                : manager.climateOf(issuer.faction().governmentId()).taxRate();
    }

    private void announceIssuer(Issuer issuer, String text) {
        if (issuer.isCompany()) {
            manager.announce(issuer.company(), text);
        } else {
            plugin.getLogger().info("[Bond " + issuer.name() + "] " + text);
            Player leader = issuer.faction().leader() == null ? null
                    : Bukkit.getPlayer(issuer.faction().leader());
            if (leader != null) {
                manager.msg(leader, text);
            }
        }
    }

    /** Route a sum that could not land where it was owed (SPEC 26: never burned). */
    private String routeUnpayable(Issuer issuer, double amount, String what) {
        if (amount <= 0) {
            return "no recipient (zero)";
        }
        if (issuer.isCompany()) {
            return manager.creditJurisdictionOrEndowment(issuer.company(), amount, what);
        }
        if (issuerDeposit(issuer, amount)) {
            return issuer.name() + " treasury (held for the payee)";
        }
        plugin.getLogger().warning("SPEC 32: " + what + " of " + money2(amount)
                + " could not land anywhere for faction issuer " + issuer.name() + ".");
        return issuer.name() + " treasury";
    }

    private double committedBondFace(MarketListing book) {
        double total = 0;
        for (MarketListing.BondIssue b : book.bondIssues()) {
            if (b.live()) {
                total += b.committedFace();
            }
        }
        return r2(total);
    }

    private double bondCapRoom(Issuer issuer) {
        return r2(MarketWaveBMath.bondCapFace(issuerNetWorth(issuer), bondCapPercent())
                - committedBondFace(issuer.book()));
    }

    private int bondPeriodsRemaining(MarketListing.BondIssue b) {
        int daysLeft = Math.max(0, b.termDays() - b.closesElapsed());
        return (int) Math.ceil((double) daysLeft / bondCouponPeriodDays());
    }

    private double bondPrice(MarketListing.BondIssue b) {
        return MarketWaveBMath.bondPricePerFace(b.couponPercent(), bondBaseCouponPercent(),
                bondPeriodsRemaining(b), MarketListing.BondIssue.MISSED.equals(b.status()),
                !b.live());
    }

    /** The best live issue to buy/read: highest coupon ACTIVE, else a MISSED one. */
    private MarketListing.BondIssue bestBondIssue(MarketListing book, boolean activeOnly) {
        MarketListing.BondIssue best = null;
        for (MarketListing.BondIssue b : book.bondIssues()) {
            if (!b.live()) {
                continue;
            }
            if (activeOnly && !MarketListing.BondIssue.ACTIVE.equals(b.status())) {
                continue;
            }
            if (best == null
                    || b.couponPercent() > best.couponPercent()
                    || (b.couponPercent() == best.couponPercent()
                            && MarketListing.BondIssue.ACTIVE.equals(b.status())
                            && !MarketListing.BondIssue.ACTIVE.equals(best.status()))) {
                best = b;
            }
        }
        return best;
    }

    /**
     * Explicit issuance (CEO / faction leadership, or system): a new
     * issue with unsold inventory face. No money moves at issuance -
     * proceeds land in the issuer treasury exact as paper sells.
     * Committed face is capped by issuer net worth.
     */
    public String issueBondCore(UUID issuerId, double face, double couponPercent, int termDays) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        Issuer issuer = resolveIssuer(issuerId, true);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        face = r2(face);
        if (face <= 0) {
            return "Face amount must be positive.";
        }
        if (couponPercent < bondMinCouponPercent() || couponPercent > bondMaxCouponPercent()) {
            return "Coupon must be between " + bondMinCouponPercent() + "% and "
                    + bondMaxCouponPercent() + "% per coupon period.";
        }
        if (termDays < bondCouponPeriodDays() || termDays > 365) {
            return "Term must be between " + bondCouponPeriodDays() + " and 365 closes.";
        }
        double netWorth = issuerNetWorth(issuer);
        if (netWorth < bondMinNetWorth()) {
            return issuer.name() + "'s net worth (" + money2(netWorth)
                    + ") is below the bond-issuance minimum (" + money2(bondMinNetWorth()) + ").";
        }
        double room = bondCapRoom(issuer);
        if (face > room + 1e-9) {
            return "Issuance cap: " + issuer.name() + " may commit at most "
                    + money2(MarketWaveBMath.bondCapFace(netWorth, bondCapPercent()))
                    + " face (" + bondCapPercent() + "% of net worth " + money2(netWorth)
                    + "); room left is " + money2(Math.max(0, room)) + ".";
        }
        MarketListing.BondIssue b = new MarketListing.BondIssue();
        b.setInventoryFace(face);
        b.setCouponPercent(r2(couponPercent));
        b.setTermDays(termDays);
        b.setIssuedAt(System.currentTimeMillis());
        issuer.book().bondIssues().add(b);
        announceIssuer(issuer, "BOND ISSUED: " + issuer.name() + " issued " + money2(face)
                + " face of bonds at " + String.format(java.util.Locale.ROOT, "%.2f%%", couponPercent)
                + " coupon per " + bondCouponPeriodDays() + " closes, maturing in " + termDays
                + " closes (net worth " + money2(netWorth) + ").");
        save();
        manager.save();
        syncSharedListing(issuer.book(), true);
        return null;
    }

    /** Explicit issuance at the credit-priced default terms (the GUI issue tile). */
    public String issueBondDefaultTerms(UUID issuerId, double face) {
        Issuer issuer = resolveIssuer(issuerId, true);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        double coupon = MarketWaveBMath.autoCouponPercent(bondBaseCouponPercent(),
                committedBondFace(issuer.book()), issuerNetWorth(issuer), bondCreditSpreadFactor(),
                bondMinCouponPercent(), bondMaxCouponPercent());
        return issueBondCore(issuerId, face, coupon, bondTermDays());
    }

    /**
     * Buy bonds of an issuer for a money amount (the amount is a
     * budget; the exact cost of the face bought is drawn). Paper
     * comes from issue inventory first, then by extending the best
     * issue - or auto-issuing at the credit-priced coupon when no
     * live issue exists, so NPC companies/factions issue on the
     * same road with no separate policy seam. Proceeds land in the
     * issuer treasury exact; committed face never crosses the
     * net-worth cap.
     */
    public String buyBond(MarketMath.Holder holder, UUID issuerId, double amount) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (holder.type() == MarketMath.HolderType.FUND) {
            return "The index fund holds shares, not bonds.";
        }
        if (holder.id().equals(issuerId)
                && (holder.type() == MarketMath.HolderType.COMPANY
                        || holder.type() == MarketMath.HolderType.FACTION)) {
            return "An issuer cannot buy its own bonds.";
        }
        amount = r2(amount);
        if (amount <= 0) {
            return "Amount must be positive.";
        }
        Issuer issuer = resolveIssuer(issuerId, true);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        refreshListing(issuer.book());
        double netWorth = issuerNetWorth(issuer);
        if (netWorth < bondMinNetWorth()) {
            return issuer.name() + "'s net worth (" + money2(netWorth)
                    + ") is below the bond-issuance minimum (" + money2(bondMinNetWorth()) + ").";
        }
        for (MarketListing.BondIssue b : issuer.book().bondIssues()) {
            if (MarketListing.BondIssue.MISSED.equals(b.status())) {
                return issuer.name() + " has a missed bond payment in its grace period - "
                        + "no new paper sells until it cures or defaults.";
            }
        }
        MarketListing.BondIssue issue = bestBondIssue(issuer.book(), true);
        boolean autoIssued = false;
        if (issue == null) {
            issue = new MarketListing.BondIssue();
            issue.setCouponPercent(MarketWaveBMath.autoCouponPercent(bondBaseCouponPercent(),
                    committedBondFace(issuer.book()), netWorth, bondCreditSpreadFactor(),
                    bondMinCouponPercent(), bondMaxCouponPercent()));
            issue.setTermDays(bondTermDays());
            issue.setIssuedAt(System.currentTimeMillis());
            issuer.book().bondIssues().add(issue);
            autoIssued = true;
        }
        double price = bondPrice(issue);
        if (price <= 0) {
            if (autoIssued) {
                issuer.book().bondIssues().remove(issue);
            }
            return issuer.name() + "'s bonds are not trading.";
        }
        double room = Math.max(0, bondCapRoom(issuer));
        double face = Math.min(MarketWaveBMath.floor2(amount / price),
                r2(issue.inventoryFace() + room));
        double cost = r2(face * price);
        if (face < 0.01 || cost <= 0) {
            if (autoIssued) {
                issuer.book().bondIssues().remove(issue);
            }
            return room <= 0 && issue.inventoryFace() <= 0
                    ? issuer.name() + " has no bond issuance room left (cap "
                            + bondCapPercent() + "% of net worth " + money2(netWorth) + ")."
                    : "Amount too small to buy bond face at " + price + " per face.";
        }
        if (balanceOf(holder) < cost - 1e-9) {
            if (autoIssued) {
                issuer.book().bondIssues().remove(issue);
            }
            return holderName(holder) + " cannot afford " + money2(cost) + " of bonds.";
        }
        if (!draw(holder, cost)) {
            if (autoIssued) {
                issuer.book().bondIssues().remove(issue);
            }
            return "The bond payment could not be drawn.";
        }
        if (!issuerDeposit(issuer, cost)) {
            payChecked(holder, cost);
            if (autoIssued) {
                issuer.book().bondIssues().remove(issue);
            }
            return "The proceeds could not land in " + issuer.name() + "'s treasury - refunded.";
        }
        double fromInventory = Math.min(face, issue.inventoryFace());
        issue.setInventoryFace(r2(issue.inventoryFace() - fromInventory));
        issue.setFaceOutstanding(r2(issue.faceOutstanding() + face));
        issuer.book().addBondFace(issue.id(), holder.key(), face);
        if (issuer.isCompany()) {
            noteCapitalFlow(issuer.id(), cost);
        }
        announceIssuer(issuer, "BOND SALE: " + holderName(holder) + " bought " + money2(face)
                + " face of " + issuer.name() + " bonds for " + money2(cost) + " at " + price
                + " per face (coupon " + String.format(java.util.Locale.ROOT, "%.2f%%",
                        issue.couponPercent())
                + " per period, matures in " + Math.max(0, issue.termDays() - issue.closesElapsed())
                + " closes) - proceeds to " + issuer.name() + " treasury."
                + (autoIssued ? " (auto-issued at the credit-priced coupon)" : ""));
        save();
        manager.save();
        syncSharedListing(issuer.book(), true);
        return null;
    }

    /** Market value of a holder's bond paper across every issuer. */
    public double bondValueOf(MarketMath.Holder holder) {
        double total = 0;
        for (MarketListing book : listings.values()) {
            for (MarketListing.BondIssue b : book.bondIssues()) {
                if (!b.live()) {
                    continue;
                }
                double face = book.bondFaceOf(b.id(), holder.key());
                for (MarketListing.BondOffer o : book.bondOffers()) {
                    if (o.issueId() != null && o.issueId().equals(b.id())
                            && o.sellerKey().equals(holder.key())) {
                        face += o.face();
                    }
                }
                total += face * bondPrice(b);
            }
        }
        return r2(total);
    }

    /** Offer held bond face on the secondary market at an asking price per face. */
    public String offerBond(MarketMath.Holder holder, UUID issuerId, double face, double pricePerFace) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        Issuer issuer = resolveIssuer(issuerId, false);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        refreshListing(issuer.book());
        face = r2(face);
        pricePerFace = r2(pricePerFace);
        if (face <= 0 || pricePerFace < 0.01 || pricePerFace > 2.0) {
            return "Face must be positive and price per face between 0.01 and 2.00.";
        }
        MarketListing.BondIssue best = null;
        double bestFace = 0;
        for (MarketListing.BondIssue b : issuer.book().bondIssues()) {
            if (!b.live()) {
                continue;
            }
            double held = issuer.book().bondFaceOf(b.id(), holder.key());
            if (held > bestFace) {
                bestFace = held;
                best = b;
            }
        }
        if (best == null || bestFace < face - 1e-9) {
            return holderName(holder) + " holds only " + money2(bestFace)
                    + " face of " + issuer.name() + " bonds.";
        }
        issuer.book().addBondFace(best.id(), holder.key(), -face);
        MarketListing.BondOffer offer = new MarketListing.BondOffer();
        offer.setIssueId(best.id());
        offer.setSellerKey(holder.key());
        offer.setFace(face);
        offer.setPricePerFace(pricePerFace);
        issuer.book().bondOffers().add(offer);
        announceIssuer(issuer, "BOND OFFER: " + holderName(holder) + " offers " + money2(face)
                + " face of " + issuer.name() + " bonds at " + pricePerFace + " per face.");
        save();
        syncSharedListing(issuer.book(), true);
        return null;
    }

    /** Accept a secondary-market bond offer: buyer pays seller exact, face moves. */
    public String acceptBondOffer(MarketMath.Holder buyer, UUID issuerId, String sellerKey) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        Issuer issuer = resolveIssuer(issuerId, false);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        refreshListing(issuer.book());
        MarketListing.BondOffer offer = null;
        for (MarketListing.BondOffer o : issuer.book().bondOffers()) {
            if (o.sellerKey().equals(sellerKey)) {
                offer = o;
                break;
            }
        }
        if (offer == null) {
            return "No open bond offer from that seller on " + issuer.name() + ".";
        }
        if (offer.sellerKey().equals(buyer.key())) {
            return "You cannot accept your own bond offer.";
        }
        MarketListing.BondIssue issue = issuer.book().bondIssue(offer.issueId());
        if (issue == null || !issue.live()) {
            return "That bond issue is no longer live.";
        }
        double cost = r2(offer.face() * offer.pricePerFace());
        MarketMath.Holder seller = MarketMath.Holder.parse(offer.sellerKey());
        if (seller == null) {
            return "That bond offer is malformed.";
        }
        if (balanceOf(buyer) < cost - 1e-9 || !draw(buyer, cost)) {
            return holderName(buyer) + " cannot pay " + money2(cost) + " for that bond offer.";
        }
        if (!payChecked(seller, cost)) {
            payChecked(buyer, cost);
            return "The seller could not be paid - the trade is refunded.";
        }
        issuer.book().bondOffers().remove(offer);
        issuer.book().addBondFace(issue.id(), buyer.key(), offer.face());
        announceIssuer(issuer, "BOND TRADE: " + holderName(buyer) + " bought " + money2(offer.face())
                + " face of " + issuer.name() + " bonds from " + holderName(seller)
                + " for " + money2(cost) + " at " + offer.pricePerFace() + " per face.");
        save();
        manager.save();
        syncSharedListing(issuer.book(), true);
        return null;
    }

    /** Cancel the holder's open offers on an issuer; escrowed face returns. */
    public String cancelBondOffers(MarketMath.Holder holder, UUID issuerId) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        Issuer issuer = resolveIssuer(issuerId, false);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        refreshListing(issuer.book());
        double returned = 0;
        for (MarketListing.BondOffer o : new ArrayList<>(issuer.book().bondOffers())) {
            if (o.sellerKey().equals(holder.key())) {
                issuer.book().addBondFace(o.issueId(), holder.key(), o.face());
                returned += o.face();
                issuer.book().bondOffers().remove(o);
            }
        }
        if (returned <= 0) {
            return holderName(holder) + " has no open bond offers on " + issuer.name() + ".";
        }
        save();
        syncSharedListing(issuer.book(), true);
        return null;
    }

    public String bondOffersLine(UUID issuerId) {
        Issuer issuer = resolveIssuer(issuerId, false);
        if (issuer == null) {
            return "No such bond issuer (company or faction).";
        }
        if (issuer.book().bondOffers().isEmpty()) {
            return "No open bond offers on " + issuer.name() + ".";
        }
        List<String> parts = new ArrayList<>();
        for (MarketListing.BondOffer o : issuer.book().bondOffers()) {
            MarketMath.Holder seller = MarketMath.Holder.parse(o.sellerKey());
            parts.add((seller == null ? o.sellerKey() : holderName(seller)) + ": "
                    + money2(o.face()) + " face @ " + o.pricePerFace());
        }
        return "Bond offers on " + issuer.name() + ": " + String.join("; ", parts) + ".";
    }

    /** Face base for a distribution: holdings plus offered face (the seller still owns it). */
    private Map<String, Double> bondDistributionBase(MarketListing book, MarketListing.BondIssue issue) {
        Map<String, Double> base = new HashMap<>();
        Map<String, Double> held = book.bondHoldings().get(issue.id());
        if (held != null) {
            held.forEach((k, v) -> {
                if (v > 0) {
                    base.merge(k, v, Double::sum);
                }
            });
        }
        for (MarketListing.BondOffer o : book.bondOffers()) {
            if (o.issueId() != null && o.issueId().equals(issue.id()) && o.face() > 0) {
                base.merge(o.sellerKey(), o.face(), Double::sum);
            }
        }
        return base;
    }

    /**
     * Distribute a real sum to bond holders pro-rata exact to the
     * cent, withholding the uniform rate on the coupon fraction.
     * Returns {paidNet, withheld}; unpayable legs route per SPEC 26.
     */
    private double[] distributeBondMoney(Issuer issuer, MarketListing.BondIssue issue,
                                         double total, double couponFraction, String what) {
        Map<String, Double> base = bondDistributionBase(issuer.book(), issue);
        Map<String, Double> shares = MarketWaveBMath.proRataExact(total, base);
        double taxRate = issuerTaxRate(issuer);
        double paidNet = 0;
        double withheld = 0;
        for (Map.Entry<String, Double> e : shares.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            double tax = MarketWaveBMath.floor2(e.getValue() * couponFraction * taxRate);
            double net = r2(e.getValue() - tax);
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h == null || !payChecked(h, net)) {
                routeUnpayable(issuer, net, what + " (unpayable holder)");
            } else {
                garnishPlayerLanding(h, net);
            }
            paidNet += net;
            withheld += tax;
        }
        if (withheld > 0) {
            if (issuer.isCompany()) {
                manager.creditJurisdictionOrEndowment(issuer.company(), r2(withheld),
                        what + " withholding tax");
            } else {
                issuerDeposit(issuer, r2(withheld));
            }
        }
        return new double[]{r2(paidNet), r2(withheld)};
    }

    /** Default: sweep the issuer treasury pro-rata to holders, mark the issue defaulted. */
    private void defaultBond(Issuer issuer, MarketListing.BondIssue issue) {
        double claimCoupon = issue.arrearsCoupon();
        double claimPrincipal = issue.arrearsPrincipal() > 0
                ? issue.arrearsPrincipal() : issue.faceOutstanding();
        double totalClaim = r2(claimCoupon + claimPrincipal);
        double sweep = Math.min(issuerTreasuryBalance(issuer), totalClaim);
        sweep = r2(Math.max(0, sweep));
        if (sweep > 0 && !issuerWithdraw(issuer, sweep)) {
            sweep = 0;
        }
        double couponFraction = totalClaim > 0 ? claimCoupon / totalClaim : 0;
        double[] paid = sweep > 0
                ? distributeBondMoney(issuer, issue, sweep, couponFraction, "bond default recovery")
                : new double[]{0, 0};
        issue.setStatus(MarketListing.BondIssue.DEFAULTED);
        issue.setRecovered(sweep);
        issue.setFaceOutstanding(0);
        issue.setInventoryFace(0);
        issue.setArrearsCoupon(0);
        issue.setArrearsPrincipal(0);
        issuer.book().bondHoldings().remove(issue.id());
        issuer.book().bondOffers().removeIf(o -> issue.id().equals(o.issueId()));
        if (issuer.isCompany()) {
            noteCapitalFlow(issuer.id(), -sweep);
        }
        announceIssuer(issuer, "BOND DEFAULT: " + issuer.name() + " has DEFAULTED on its bonds - claim "
                + money2(totalClaim) + ", treasury sweep " + money2(sweep) + " distributed pro-rata ("
                + money2(paid[0]) + " net to holders, " + money2(paid[1])
                + " withheld); the paper is marked defaulted and the shortfall is written down.");
        if (issuer.isCompany()) {
            MarketListing l = listings.get(issuer.id());
            if (l != null && l.listed() && bondDefaultSentimentHit() > 0) {
                applyMarketSentiment(issuer.id(), -bondDefaultSentimentHit(),
                        issuer.name() + " defaults on its bonds");
            }
        }
    }

    /**
     * The close's bond step over every issuer book: coupons from the
     * issuer treasury (uniform withholding), maturity redemption,
     * missed coupon -> grace -> default sweep. No leg mints: a
     * payment the treasury cannot fund is missed, never invented.
     */
    private void waveBBondClose() {
        for (MarketListing book : new ArrayList<>(listings.values())) {
            if (book.bondIssues().isEmpty()) {
                continue;
            }
            Issuer issuer = resolveIssuer(book.companyId(), false);
            for (MarketListing.BondIssue issue : new ArrayList<>(book.bondIssues())) {
                if (!issue.live()) {
                    continue;
                }
                if (issuer == null) {
                    if (manager.factions() == null) {
                        continue; // faction rail down: the book waits, nothing defaults on a guess
                    }
                    // Issuer gone (faction dissolved): default with no sweep.
                    plugin.getLogger().warning("SPEC 32: bond issuer " + book.companyId()
                            + " no longer exists - marking its bonds defaulted with no recovery.");
                    issue.setStatus(MarketListing.BondIssue.DEFAULTED);
                    issue.setFaceOutstanding(0);
                    issue.setInventoryFace(0);
                    book.bondHoldings().remove(issue.id());
                    book.bondOffers().removeIf(o -> issue.id().equals(o.issueId()));
                    continue;
                }
                issue.setClosesElapsed(issue.closesElapsed() + 1);
                issue.setClosesSinceCoupon(issue.closesSinceCoupon() + 1);
                boolean maturity = issue.closesElapsed() >= issue.termDays();
                boolean couponPeriod = issue.closesSinceCoupon() >= bondCouponPeriodDays();
                double dueCoupon = (couponPeriod || maturity) && issue.faceOutstanding() > 0
                        ? MarketWaveBMath.couponDue(issue.faceOutstanding(), issue.couponPercent()) : 0;
                double principalDue = issue.arrearsPrincipal() > 0 ? issue.arrearsPrincipal()
                        : (maturity ? issue.faceOutstanding() : 0);
                double totalDue = r2(issue.arrearsCoupon() + dueCoupon + principalDue);
                if (totalDue <= 0) {
                    if (maturity) {
                        issue.setStatus(MarketListing.BondIssue.REDEEMED);
                        issue.setInventoryFace(0);
                    }
                    continue;
                }
                if (issuerTreasuryBalance(issuer) >= totalDue - 1e-9
                        && issuerWithdraw(issuer, totalDue)) {
                    double couponPart = r2(issue.arrearsCoupon() + dueCoupon);
                    double couponFraction = totalDue > 0 ? couponPart / totalDue : 0;
                    double[] paid = distributeBondMoney(issuer, issue, totalDue, couponFraction,
                            maturity ? "bond redemption" : "bond coupon");
                    if (issuer.isCompany()) {
                        noteCapitalFlow(issuer.id(), -totalDue);
                    }
                    boolean cured = MarketListing.BondIssue.MISSED.equals(issue.status());
                    issue.setArrearsCoupon(0);
                    issue.setArrearsPrincipal(0);
                    issue.setMissedCloses(0);
                    if (couponPeriod || maturity) {
                        issue.setClosesSinceCoupon(0);
                    }
                    if (maturity) {
                        issue.setStatus(MarketListing.BondIssue.REDEEMED);
                        issue.setFaceOutstanding(0);
                        issue.setInventoryFace(0);
                        book.bondHoldings().remove(issue.id());
                        book.bondOffers().removeIf(o -> issue.id().equals(o.issueId()));
                        announceIssuer(issuer, "BOND MATURED: " + issuer.name() + " redeemed its bonds - "
                                + money2(totalDue) + " paid from the treasury (" + money2(paid[0])
                                + " net to holders, " + money2(paid[1]) + " withheld).");
                    } else {
                        issue.setStatus(MarketListing.BondIssue.ACTIVE);
                        announceIssuer(issuer, "Bond coupon: " + issuer.name() + " paid " + money2(totalDue)
                                + " from its treasury (" + money2(paid[0]) + " net to holders, "
                                + money2(paid[1]) + " withheld at the uniform rate)"
                                + (cured ? " - the missed coupon is cured." : "."));
                    }
                } else if (MarketListing.BondIssue.ACTIVE.equals(issue.status())) {
                    issue.setStatus(MarketListing.BondIssue.MISSED);
                    issue.setArrearsCoupon(r2(issue.arrearsCoupon() + dueCoupon));
                    if (maturity) {
                        issue.setArrearsPrincipal(principalDue);
                    }
                    issue.setMissedCloses(0);
                    if (couponPeriod || maturity) {
                        issue.setClosesSinceCoupon(0);
                    }
                    announceIssuer(issuer, "MISSED BOND PAYMENT: " + issuer.name() + " could not pay "
                            + money2(totalDue) + " due on its bonds (treasury "
                            + money2(issuerTreasuryBalance(issuer)) + ") - grace of " + bondGraceDays()
                            + " close(s) before default is declared.");
                    if (issuer.isCompany()) {
                        MarketListing l = listings.get(issuer.id());
                        if (l != null && l.listed() && bondMissedSentimentHit() > 0) {
                            applyMarketSentiment(issuer.id(), -bondMissedSentimentHit(),
                                    issuer.name() + " misses a bond payment");
                        }
                    }
                } else {
                    issue.setArrearsCoupon(r2(issue.arrearsCoupon() + dueCoupon));
                    if (couponPeriod || maturity) {
                        issue.setClosesSinceCoupon(0);
                    }
                    issue.setMissedCloses(issue.missedCloses() + 1);
                    if (issue.missedCloses() > bondGraceDays()) {
                        defaultBond(issuer, issue);
                    } else {
                        announceIssuer(issuer, "Bond grace: " + issuer.name() + " still owes "
                                + money2(r2(issue.arrearsCoupon() + issue.arrearsPrincipal()))
                                + " on its bonds (" + issue.missedCloses() + "/" + bondGraceDays()
                                + " grace closes used).");
                    }
                }
            }
        }
    }

    // ----- realm index fund -----

    private MarketListing indexBook(boolean create) {
        MarketListing book = listings.get(INDEX_FUND_ID);
        if (book == null && create) {
            book = new MarketListing(INDEX_FUND_ID);
            listings.put(INDEX_FUND_ID, book);
        }
        return book;
    }

    private MarketMath.Holder fundHolder() {
        return new MarketMath.Holder(MarketMath.HolderType.FUND, INDEX_FUND_ID);
    }

    /** Constituent capitalisation: reference value x outstanding (settled-book cap). */
    private Map<UUID, Double> indexConstituentCaps() {
        Map<UUID, Double> caps = new HashMap<>();
        for (Company co : listedCompanies()) {
            MarketListing l = listings.get(co.id());
            double ref = referenceValue(co.id());
            double cap = (ref > 0 ? ref : l.lastPrice()) * l.outstanding();
            if (cap > 0) {
                caps.put(co.id(), cap);
            }
        }
        return caps;
    }

    /** Fund NAV: cash reserve + actual shares held at close prices. */
    private double indexNav(MarketListing book) {
        double nav = book.fundCash();
        String fundKey = fundHolder().key();
        for (MarketListing l : listings.values()) {
            if (l.companyId().equals(INDEX_FUND_ID)) {
                continue;
            }
            int shares = l.sharesOf(fundKey);
            if (shares > 0) {
                nav += shares * l.lastPrice();
            }
        }
        return r2(nav);
    }

    /** Route the management fee to the largest constituent's HQ jurisdiction/endowment. */
    private String routeIndexFee(double fee) {
        if (fee <= 0) {
            return "no fee";
        }
        Map<UUID, Double> caps = indexConstituentCaps();
        UUID largest = null;
        double best = -1;
        for (Map.Entry<UUID, Double> e : caps.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                largest = e.getKey();
            }
        }
        Company co = largest == null ? null : manager.byId(largest);
        if (co == null) {
            MarketListing book = indexBook(true);
            book.setFundCash(r2(book.fundCash() + fee));
            return "the index fund reserve (no constituent to route to)";
        }
        return manager.creditJurisdictionOrEndowment(co, fee, "index fund management fee");
    }

    /**
     * Invest reserve cash above the target reserve leg pro-rata by
     * cap weight, through the core trade path (close price, spread
     * routed, daily cap, maker inventory first). Unfilled cash
     * stays in the reserve for the next close - never synthetic.
     */
    private void investIndexCash(MarketListing book) {
        Map<UUID, Double> caps = indexConstituentCaps();
        if (caps.isEmpty()) {
            return;
        }
        double nav = indexNav(book);
        double reserveTarget = nav * Math.max(0, Math.min(100, indexReservePercent())) / 100.0;
        double excess = r2(book.fundCash() - reserveTarget);
        if (excess <= 0) {
            return;
        }
        Map<UUID, Double> weights = MarketWaveBMath.indexWeights(caps);
        MarketMath.Config cfg = cfg();
        for (Map.Entry<UUID, Double> e : weights.entrySet()) {
            Company co = manager.byId(e.getKey());
            MarketListing l = listings.get(e.getKey());
            if (co == null || l == null || !l.listed() || l.lastPrice() <= 0) {
                continue;
            }
            double spend = excess * e.getValue();
            double perShare = l.lastPrice() * (1 + cfg.spreadPercent() / 100.0);
            int shares = perShare > 0 ? (int) Math.floor(spend / perShare + 1e-9) : 0;
            if (shares > 0) {
                coreBuy(fundHolder(), co, shares, false);
            }
        }
    }

    /**
     * Buy index units for a money amount: management fee routed to
     * the largest constituent's HQ jurisdiction/endowment, the net
     * enters the cash reserve, units issue at the pre-trade unit
     * price, and excess reserve buys actual constituent shares
     * pro-rata through the core trade path.
     */
    public String buyIndex(MarketMath.Holder holder, double amount) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (holder.type() == MarketMath.HolderType.FUND) {
            return "The index fund cannot buy itself.";
        }
        amount = r2(amount);
        if (amount <= 0) {
            return "Amount must be positive.";
        }
        if (indexConstituentCaps().isEmpty()) {
            return "The index has no listed constituents yet.";
        }
        MarketListing book = indexBook(true);
        refreshListing(book);
        double unitPrice = MarketWaveBMath.unitPrice(indexNav(book),
                book.fundUnitsOutstanding(), indexInitialUnitPrice());
        double fee = MarketWaveBMath.managementFee(amount, indexFeePercent());
        double net = r2(amount - fee);
        if (net <= 0) {
            return "Amount too small after the management fee.";
        }
        if (balanceOf(holder) < amount - 1e-9 || !draw(holder, amount)) {
            return holderName(holder) + " cannot afford " + money2(amount) + " of index units.";
        }
        double units = Math.round(net / unitPrice * 1_000_000.0) / 1_000_000.0;
        book.setFundCash(r2(book.fundCash() + net));
        book.fundUnits().merge(holder.key(), units, (a, b) -> Math.round((a + b) * 1_000_000.0) / 1_000_000.0);
        String feeRecipient = routeIndexFee(fee);
        plugin.getLogger().info("[Index fund] " + holderName(holder) + " bought " + units
                + " units for " + money2(amount) + " at " + money2(unitPrice)
                + "/unit (management fee " + money2(fee) + " to " + feeRecipient + ").");
        investIndexCash(book);
        save();
        manager.save();
        syncSharedListing(book, true);
        return null;
    }

    /**
     * Redeem index units for a money amount (capped at the holder's
     * unit value): constituent shares sell pro-rata through the
     * core trade path to raise the cash, the management fee routes
     * like the buy leg, and the payout is capped at cash actually
     * raised - a partial redemption burns only the units paid for.
     */
    public String sellIndex(MarketMath.Holder holder, double amount) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        amount = r2(amount);
        if (amount <= 0) {
            return "Amount must be positive.";
        }
        MarketListing book = indexBook(false);
        if (book == null) {
            return holderName(holder) + " holds no index units.";
        }
        refreshListing(book);
        double unitsHeld = book.fundUnitsOf(holder.key());
        if (unitsHeld <= 0) {
            return holderName(holder) + " holds no index units.";
        }
        double nav = indexNav(book);
        double unitPrice = MarketWaveBMath.unitPrice(nav, book.fundUnitsOutstanding(),
                indexInitialUnitPrice());
        double gross = Math.min(amount, r2(unitsHeld * unitPrice));
        if (gross <= 0 || nav <= 0) {
            return "The index fund has no redeemable value right now.";
        }
        double fraction = gross / nav;
        String fundKey = fundHolder().key();
        for (Company co : listedCompanies()) {
            MarketListing l = listings.get(co.id());
            int held = l.sharesOf(fundKey);
            int sell = (int) Math.floor(held * fraction);
            if (sell > 0) {
                coreSell(fundHolder(), co, sell);
            }
        }
        double payoutGross = Math.min(gross, book.fundCash());
        payoutGross = r2(payoutGross);
        if (payoutGross <= 0) {
            return "The index fund could not raise cash for a redemption right now "
                    + "(constituent treasuries at their redemption floors) - units unchanged.";
        }
        double fee = MarketWaveBMath.managementFee(payoutGross, indexFeePercent());
        double payout = r2(payoutGross - fee);
        if (!payChecked(holder, payout)) {
            return "The redemption payout could not land on " + holderName(holder)
                    + " - units unchanged, cash held in the fund reserve.";
        }
        garnishPlayerLanding(holder, payout);
        double unitsBurned = payoutGross >= r2(unitsHeld * unitPrice) - 1e-9
                ? unitsHeld
                : Math.min(unitsHeld, Math.round(payoutGross / unitPrice * 1_000_000.0) / 1_000_000.0);
        book.setFundCash(r2(book.fundCash() - payoutGross));
        double remaining = Math.round((unitsHeld - unitsBurned) * 1_000_000.0) / 1_000_000.0;
        if (remaining <= 0.0000005) {
            book.fundUnits().remove(holder.key());
        } else {
            book.fundUnits().put(holder.key(), remaining);
        }
        String feeRecipient = routeIndexFee(fee);
        plugin.getLogger().info("[Index fund] " + holderName(holder) + " redeemed " + unitsBurned
                + " units for " + money2(payout) + " net at " + money2(unitPrice)
                + "/unit (management fee " + money2(fee) + " to " + feeRecipient + ").");
        save();
        manager.save();
        syncSharedListing(book, true);
        return null;
    }

    /** Index readout: unit price, NAV legs, constituents. */
    public String indexLine() {
        MarketListing book = indexBook(false);
        int constituents = indexConstituentCaps().size();
        if (book == null) {
            return "Index fund: unit " + money2(indexInitialUnitPrice()) + " (initial), "
                    + constituents + " listed constituent(s), no units issued yet.";
        }
        double nav = indexNav(book);
        double unitPrice = MarketWaveBMath.unitPrice(nav, book.fundUnitsOutstanding(),
                indexInitialUnitPrice());
        return "Index fund: unit " + money2(unitPrice) + ", NAV " + money2(nav)
                + " (cash reserve " + money2(book.fundCash()) + " + constituent shares "
                + money2(r2(nav - book.fundCash())) + "), "
                + String.format(java.util.Locale.ROOT, "%.4f", book.fundUnitsOutstanding())
                + " units over " + constituents + " listed constituent(s), management fee "
                + indexFeePercent() + "%.";
    }

    /** A holder's index position readout. */
    public String indexPositionLine(MarketMath.Holder holder) {
        MarketListing book = indexBook(false);
        double units = book == null ? 0 : book.fundUnitsOf(holder.key());
        return holderName(holder) + " holds " + String.format(java.util.Locale.ROOT, "%.4f", units)
                + " index units worth " + money2(r2(units * indexUnitPrice())) + ".";
    }

    // ----- SPEC 32 public API (NPCs reflective-optional, exact signatures) -----

    public String citizenShort(UUID citizenId, UUID companyId, int shares) {
        Company co = manager.byId(companyId);
        if (co == null) {
            return "No such company.";
        }
        return openShort(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId), co, shares);
    }

    public String citizenCover(UUID citizenId, UUID companyId, int shares) {
        Company co = manager.byId(companyId);
        if (co == null) {
            return "No such company.";
        }
        return coverShort(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId),
                co, shares, false);
    }

    public int citizenShortShares(UUID citizenId, UUID companyId) {
        MarketListing l = freshListing(companyId);
        if (l == null || citizenId == null) {
            return 0;
        }
        MarketListing.ShortPosition pos = l.shorts().get(
                new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId).key());
        return pos == null ? 0 : pos.shares();
    }

    public String companyShort(UUID companyId, UUID targetId, int shares) {
        Company target = manager.byId(targetId);
        if (target == null) {
            return "No such company.";
        }
        if (manager.byId(companyId) == null) {
            return "No such shorting company.";
        }
        if (companyId.equals(targetId)) {
            return "A company cannot short itself.";
        }
        return openShort(new MarketMath.Holder(MarketMath.HolderType.COMPANY, companyId),
                target, shares);
    }

    public String companyCover(UUID companyId, UUID targetId, int shares) {
        Company target = manager.byId(targetId);
        if (target == null) {
            return "No such company.";
        }
        if (manager.byId(companyId) == null) {
            return "No such covering company.";
        }
        return coverShort(new MarketMath.Holder(MarketMath.HolderType.COMPANY, companyId),
                target, shares, false);
    }

    /** Best live bond of an issuer as a readout line, or "none". */
    public String bondLine(UUID issuerId) {
        Issuer issuer = resolveIssuer(issuerId, false);
        if (issuer == null) {
            return "none";
        }
        MarketListing.BondIssue best = bestBondIssue(issuer.book(), false);
        if (best == null) {
            return "none";
        }
        return MarketWaveBMath.bondLine(issuer.name(), best.faceOutstanding(), best.couponPercent(),
                Math.max(0, best.termDays() - best.closesElapsed()), bondPrice(best),
                best.status().toLowerCase(java.util.Locale.ROOT))
                + " Issuance room " + money2(Math.max(0, bondCapRoom(issuer)))
                + " face; inventory " + money2(best.inventoryFace()) + " face.";
    }

    public String citizenBuyBond(UUID citizenId, UUID issuerId, double amount) {
        return buyBond(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId),
                issuerId, amount);
    }

    public double citizenBondValue(UUID citizenId) {
        return bondValueOf(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId));
    }

    public String companyBuyBond(UUID companyId, UUID issuerId, double amount) {
        if (manager.byId(companyId) == null) {
            return "No such buying company.";
        }
        return buyBond(new MarketMath.Holder(MarketMath.HolderType.COMPANY, companyId),
                issuerId, amount);
    }

    public double indexUnitPrice() {
        MarketListing book = indexBook(false);
        if (book == null) {
            return MarketWaveBMath.unitPrice(0, 0, indexInitialUnitPrice());
        }
        return MarketWaveBMath.unitPrice(indexNav(book), book.fundUnitsOutstanding(),
                indexInitialUnitPrice());
    }

    public String citizenBuyIndex(UUID citizenId, double amount) {
        return buyIndex(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId), amount);
    }

    public String citizenSellIndex(UUID citizenId, double amount) {
        return sellIndex(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId), amount);
    }

    public double citizenIndexValue(UUID citizenId) {
        MarketListing book = indexBook(false);
        if (book == null || citizenId == null) {
            return 0;
        }
        return r2(book.fundUnitsOf(
                new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId).key())
                * indexUnitPrice());
    }

    public String companyBuyIndex(UUID companyId, double amount) {
        if (manager.byId(companyId) == null) {
            return "No such buying company.";
        }
        return buyIndex(new MarketMath.Holder(MarketMath.HolderType.COMPANY, companyId), amount);
    }

    public String companySellIndex(UUID companyId, double amount) {
        if (manager.byId(companyId) == null) {
            return "No such selling company.";
        }
        return sellIndex(new MarketMath.Holder(MarketMath.HolderType.COMPANY, companyId), amount);
    }

    /** Realm wave B readout: index level, total short interest, bonds outstanding/defaulted. */
    public String marketWaveBLine() {
        int shortShares = 0;
        double bondsFace = 0;
        int defaulted = 0;
        for (MarketListing book : listings.values()) {
            shortShares += book.lentShares();
            for (MarketListing.BondIssue b : book.bondIssues()) {
                if (b.live()) {
                    bondsFace += b.faceOutstanding();
                } else if (MarketListing.BondIssue.DEFAULTED.equals(b.status())) {
                    defaulted++;
                }
            }
        }
        return MarketWaveBMath.waveBLine(indexUnitPrice(), indexConstituentCaps().size(),
                shortShares, r2(bondsFace), defaulted);
    }

    // ---------- SPEC 33 market-sim wave C (1.3.31) ----------
    //
    // Options, commodity futures, proxy fights, bank runs/panics.
    // Tyler's order 2026-12-11 "add it" (final wave). Money
    // discipline is the wave A/B discipline carried through: no
    // mint, no burned money, uniform tax at the HQ climate rate,
    // NPC and player on identical rails. An option writer posts
    // real escrow before the contract can sell (a holder-written
    // offer, else the underlying company auto-writes like bond
    // auto-issue); expiry pays intrinsic only out of that escrow.
    // Futures margin pools per commodity cohort and settles
    // zero-sum exact. A proxy fight is share-weighted voting that
    // installs through the governance seam. Bank confidence drives
    // the existing liquidity-freeze queue; a crisis resolves by a
    // routed faction bailout or a pro-rata collapse distribution
    // of the assets actually swept. State rides the listing record
    // (options/proxy/confidence on the company, futures/spot on
    // the futures book) so local YAML + the shared codec carry it.
    // NPC policy lives in ArgutusNPCs against the public API at
    // the end of this section; players reach the same core through
    // /company market option|future|proxy|bank and the GUI.

    /** The futures book record id (a listing-shaped record, never listed). */
    public static final UUID FUTURES_BOOK_ID =
            UUID.nameUUIDFromBytes("argutus-futures-book".getBytes(java.nio.charset.StandardCharsets.UTF_8));

    private double waveCCfg(String key, double dflt) {
        return plugin.getConfig().getDouble("stock-market.wave-c." + key, dflt);
    }

    private int waveCCfgInt(String key, int dflt) {
        return plugin.getConfig().getInt("stock-market.wave-c." + key, dflt);
    }

    // DESIGN DEFAULTS (stock-market.wave-c.*) - none is Tyler-locked.
    private int optionSharesPerContract() { return Math.max(1, waveCCfgInt("option-shares-per-contract", 10)); }
    private int optionTermDays() { return Math.max(1, waveCCfgInt("option-term-days", 14)); }
    private double optionCollateralPercent() { return waveCCfg("option-collateral-percent", 50); }
    private double optionBasePremiumPercent() { return waveCCfg("option-base-premium-percent", 2); }
    private double optionVolFactorPercent() { return waveCCfg("option-volatility-factor-percent", 40); }
    private double optionSentimentFactorPercent() { return waveCCfg("option-sentiment-factor-percent", 4); }
    private double optionVolFloor() { return waveCCfg("option-volatility-floor", 0.02); }
    private double optionVolCap() { return waveCCfg("option-volatility-cap", 0.50); }
    private double optionWriterTreasuryCapPercent() { return waveCCfg("option-writer-treasury-cap-percent", 25); }
    private int optionMaxContracts() { return Math.max(1, waveCCfgInt("option-max-contracts-per-trade", 100)); }
    private int futureUnitsPerContract() { return Math.max(1, waveCCfgInt("future-units-per-contract", 10)); }
    private int futureTermDays() { return Math.max(1, waveCCfgInt("future-term-days", 14)); }
    private double futureMarginPercent() { return waveCCfg("future-margin-percent", 25); }
    private int futureMaxContracts() { return Math.max(1, waveCCfgInt("future-max-contracts-per-trade", 100)); }
    private double futureMaxSpotMovePercent() { return waveCCfg("future-max-spot-move-percent-per-close", 8); }
    private int futureHarvestPeriodCloses() { return Math.max(0, waveCCfgInt("future-harvest-period-closes", 28)); }
    private double proxyThresholdPercent() { return waveCCfg("proxy-threshold-percent", 15); }
    private int proxyWindowCloses() { return Math.max(1, waveCCfgInt("proxy-window-closes", 7)); }
    private double proxyQuorumPercent() { return waveCCfg("proxy-quorum-percent", 25); }
    private int proxyCooldownCloses() { return Math.max(0, waveCCfgInt("proxy-cooldown-closes", 14)); }
    private double bankPanicThreshold() { return waveCCfg("bank-panic-confidence-threshold", 0.35); }
    private int bankCrisisGraceCloses() { return Math.max(0, waveCCfgInt("bank-crisis-grace-closes", 3)); }
    private double bankConfidenceFallStep() { return waveCCfg("bank-confidence-fall-step", 0.25); }
    private double bankConfidenceRiseStep() { return waveCCfg("bank-confidence-rise-step", 0.05); }
    private double bankDefaultConfidence() { return waveCCfg("bank-default-confidence", 0.80); }

    private double commodityBase(String commodity) {
        return switch (commodity) {
            case "iron" -> waveCCfg("future-base-spot-iron", 50);
            case "gold" -> waveCCfg("future-base-spot-gold", 200);
            default -> waveCCfg("future-base-spot-wheat", 10);
        };
    }

    // ----- options -----

    private double optionVolatility(MarketListing l) {
        return MarketWaveCMath.volatility(l.priceHistory(), optionVolFloor(), optionVolCap());
    }

    private double optionPremiumFor(MarketListing l, double strike, int contracts) {
        return MarketWaveCMath.optionPremium(strike, optionSharesPerContract(), contracts,
                optionVolatility(l), l.sentiment(), optionTermDays(),
                optionBasePremiumPercent(), optionVolFactorPercent(),
                optionSentimentFactorPercent());
    }

    private double optionEscrowFor(double strike, int contracts) {
        return MarketWaveCMath.optionEscrow(strike, optionSharesPerContract(), contracts,
                optionCollateralPercent());
    }

    /** Quote line for the text/GUI confirm surfaces. */
    public String optionQuoteLine(Company target, boolean call, int contracts) {
        MarketListing l = freshListing(target.id());
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        double strike = l.lastPrice();
        return (call ? "Call" : "Put") + " option on " + target.name() + ": " + contracts
                + " contract(s) x " + optionSharesPerContract() + " shares, strike "
                + money2(strike) + ", premium " + money2(optionPremiumFor(l, strike, contracts))
                + " (volatility " + String.format(java.util.Locale.ROOT, "%.1f%%",
                        optionVolatility(l) * 100.0)
                + ", sentiment " + String.format(java.util.Locale.ROOT, "%+.1f%%",
                        l.sentiment() * 100.0)
                + "), writer escrow " + money2(optionEscrowFor(strike, contracts))
                + ", expires in " + optionTermDays() + " close(s), cash-settled intrinsic.";
    }

    /**
     * Write an option offer: the writer posts escrow collateral up
     * front (drawn exact, ledger-held on the listing) and the
     * contract waits for a buyer; unsold at expiry the escrow
     * returns whole. The premium is priced at sale off the then
     * volatility/sentiment, so a stale offer never sells cheap.
     */
    public String writeOption(MarketMath.Holder writer, Company target, boolean call,
                              int contracts) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (writer.type() == MarketMath.HolderType.FUND) {
            return "The index fund does not write options.";
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (contracts <= 0 || contracts > optionMaxContracts()) {
            return "Contract count must be 1.." + optionMaxContracts() + ".";
        }
        double strike = l.lastPrice();
        if (strike <= 0) {
            return target.name() + " has no close price yet.";
        }
        double escrow = optionEscrowFor(strike, contracts);
        if (balanceOf(writer) < escrow - 1e-9 || !draw(writer, escrow)) {
            return holderName(writer) + " cannot post the " + money2(escrow)
                    + " writer escrow (" + optionCollateralPercent() + "% of strike notional).";
        }
        MarketListing.OptionContract o = new MarketListing.OptionContract();
        o.setWriterKey(writer.key());
        o.setCall(call);
        o.setContracts(contracts);
        o.setStrike(strike);
        o.setEscrow(escrow);
        o.setTermDays(optionTermDays());
        o.setStatus(MarketListing.OptionContract.OFFER);
        l.options().add(o);
        if (writer.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(writer.id(), -escrow);
        }
        manager.announce(target, "OPTION WRITTEN: " + holderName(writer) + " wrote " + contracts
                + " " + (call ? "call" : "put") + " contract(s) on " + target.name()
                + " at strike " + money2(strike) + " - escrow " + money2(escrow)
                + " posted, premium priced at sale, expires in " + optionTermDays() + " close(s).");
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /** Cancel the holder's unsold option offers on a target; escrow returns exact. */
    public String cancelOptionOffers(MarketMath.Holder writer, Company target) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null) {
            return target.name() + " has no option book.";
        }
        double returned = 0;
        int cancelled = 0;
        for (MarketListing.OptionContract o : new ArrayList<>(l.options())) {
            if (MarketListing.OptionContract.OFFER.equals(o.status())
                    && o.writerKey().equals(writer.key())) {
                if (o.escrow() > 0 && !payChecked(writer, o.escrow())) {
                    String routed = manager.creditJurisdictionOrEndowment(target, o.escrow(),
                            "unpayable option escrow refund");
                    manager.announce(target, "Option escrow refund of " + money2(o.escrow())
                            + " could not land on " + holderName(writer)
                            + " - routed to " + routed + ".");
                }
                returned = r2(returned + o.escrow());
                cancelled++;
                l.options().remove(o);
            }
        }
        if (cancelled == 0) {
            return holderName(writer) + " has no open option offers on " + target.name() + ".";
        }
        if (writer.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(writer.id(), returned);
        }
        manager.announce(target, "OPTION OFFERS CANCELLED: " + holderName(writer)
                + " withdrew " + cancelled + " offer(s) on " + target.name()
                + " - escrow " + money2(returned) + " returned.");
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /**
     * Buy options: matched against the oldest holder-written offers
     * first (splitting an offer when it is larger than the buy),
     * and the underlying company auto-writes the remainder from its
     * treasury escrow like bond auto-issue, capped at a share of
     * its treasury. The buyer pays the volatility-priced premium;
     * uniform withholding at the HQ climate rate routes HQ
     * treasury/endowment and the writer lands the net exact. A
     * premium leg that cannot land refunds the buyer whole.
     */
    public String buyOption(MarketMath.Holder buyer, Company target, boolean call,
                            int contracts) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (buyer.type() == MarketMath.HolderType.FUND) {
            return "The index fund does not buy options.";
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (contracts <= 0 || contracts > optionMaxContracts()) {
            return "Contract count must be 1.." + optionMaxContracts() + ".";
        }
        double strike = l.lastPrice();
        if (strike <= 0) {
            return target.name() + " has no close price yet.";
        }
        // Plan the fill: offers first, company auto-write for the rest.
        int offerContracts = 0;
        for (MarketListing.OptionContract o : l.options()) {
            if (MarketListing.OptionContract.OFFER.equals(o.status()) && o.call() == call
                    && !o.writerKey().equals(buyer.key())) {
                offerContracts += o.contracts();
            }
        }
        int fromOffers = Math.min(contracts, offerContracts);
        int autoWrite = contracts - fromOffers;
        double autoEscrow = autoWrite > 0 ? optionEscrowFor(strike, autoWrite) : 0;
        if (autoWrite > 0) {
            double treasury = companyTreasuryBalance(target);
            double alreadyWritten = 0;
            String selfKey = selfKey(target);
            for (MarketListing.OptionContract o : l.options()) {
                if (o.live() && o.writerKey().equals(selfKey)) {
                    alreadyWritten += o.escrow();
                }
            }
            double cap = treasury * Math.max(0, optionWriterTreasuryCapPercent()) / 100.0;
            if (alreadyWritten + autoEscrow > cap + 1e-9 || autoEscrow > treasury - cfg().redemptionFloor() + 1e-9) {
                return target.name() + "'s treasury cannot auto-write " + autoWrite
                        + " contract(s) (escrow " + money2(autoEscrow) + " against the "
                        + optionWriterTreasuryCapPercent() + "% writer cap / redemption floor) - "
                        + offerContracts + " contract(s) are on offer from holders.";
            }
        }
        double premium = optionPremiumFor(l, strike, contracts);
        if (balanceOf(buyer) < premium - 1e-9 || !draw(buyer, premium)) {
            return holderName(buyer) + " cannot afford the " + money2(premium) + " premium.";
        }
        // Draw the auto-write escrow from the company treasury; a
        // failure refunds the premium whole, nothing half-moves.
        if (autoWrite > 0 && !withdrawCompanyTreasury(target, autoEscrow)) {
            payChecked(buyer, premium);
            return target.name() + "'s treasury could not post the writer escrow - premium refunded.";
        }
        double taxRate = taxRateFor(target);
        int remaining = contracts;
        double premiumLeft = premium;
        List<String> writerNotes = new ArrayList<>();
        // Fill from offers, oldest first, premium split pro-rata by contracts.
        for (MarketListing.OptionContract offer : new ArrayList<>(l.options())) {
            if (remaining <= 0) {
                break;
            }
            if (!MarketListing.OptionContract.OFFER.equals(offer.status())
                    || offer.call() != call || offer.writerKey().equals(buyer.key())) {
                continue;
            }
            int take = Math.min(remaining, offer.contracts());
            double legPremium = take == remaining ? premiumLeft
                    : r2(premium * take / contracts);
            premiumLeft = r2(premiumLeft - legPremium);
            double legEscrow = take == offer.contracts() ? offer.escrow()
                    : r2(offer.escrow() * take / offer.contracts());
            MarketListing.OptionContract bought = new MarketListing.OptionContract();
            bought.setWriterKey(offer.writerKey());
            bought.setBuyerKey(buyer.key());
            bought.setCall(call);
            bought.setContracts(take);
            bought.setStrike(offer.strike());
            bought.setPremium(legPremium);
            bought.setEscrow(legEscrow);
            bought.setTermDays(offer.termDays());
            bought.setClosesElapsed(offer.closesElapsed());
            bought.setStatus(MarketListing.OptionContract.OPEN);
            if (take == offer.contracts()) {
                l.options().remove(offer);
            } else {
                offer.setContracts(offer.contracts() - take);
                offer.setEscrow(r2(offer.escrow() - legEscrow));
            }
            l.options().add(bought);
            MarketWaveCMath.PremiumSplit split = MarketWaveCMath.premiumSplit(legPremium, taxRate);
            MarketMath.Holder writer = MarketMath.Holder.parse(offer.writerKey());
            String taxRecipient = split.tax() > 0
                    ? manager.creditJurisdictionOrEndowment(target, split.tax(),
                            "option premium withholding tax")
                    : "no tax";
            if (writer == null || !payChecked(writer, split.writerNet())) {
                String routed = manager.creditJurisdictionOrEndowment(target, split.writerNet(),
                        "unpayable option premium");
                writerNotes.add(holderName(buyer) + " bought " + take + " from "
                        + (writer == null ? offer.writerKey() : holderName(writer))
                        + " (premium net " + money2(split.writerNet()) + " routed to " + routed
                        + ", tax " + money2(split.tax()) + " to " + taxRecipient + ")");
            } else {
                garnishPlayerLanding(writer, split.writerNet());
                writerNotes.add(holderName(buyer) + " bought " + take + " from "
                        + holderName(writer) + " (premium net " + money2(split.writerNet())
                        + " to the writer, tax " + money2(split.tax()) + " to " + taxRecipient + ")");
            }
            remaining -= take;
        }
        if (remaining > 0) {
            // Company auto-write: escrow already drawn above.
            MarketListing.OptionContract bought = new MarketListing.OptionContract();
            bought.setWriterKey(selfKey(target));
            bought.setBuyerKey(buyer.key());
            bought.setCall(call);
            bought.setContracts(remaining);
            bought.setStrike(strike);
            bought.setPremium(premiumLeft);
            bought.setEscrow(autoEscrow);
            bought.setTermDays(optionTermDays());
            bought.setStatus(MarketListing.OptionContract.OPEN);
            l.options().add(bought);
            MarketWaveCMath.PremiumSplit split = MarketWaveCMath.premiumSplit(premiumLeft, taxRate);
            String taxRecipient = split.tax() > 0
                    ? manager.creditJurisdictionOrEndowment(target, split.tax(),
                            "option premium withholding tax")
                    : "no tax";
            if (!depositCompanyTreasury(target, split.writerNet())) {
                String routed = manager.creditJurisdictionOrEndowment(target, split.writerNet(),
                        "option premium (treasury unavailable)");
                writerNotes.add(target.name() + " auto-wrote " + remaining
                        + " (premium net " + money2(split.writerNet()) + " routed to " + routed
                        + ", tax " + money2(split.tax()) + " to " + taxRecipient + ")");
            } else {
                writerNotes.add(target.name() + " auto-wrote " + remaining
                        + " (premium net " + money2(split.writerNet())
                        + " to its treasury, tax " + money2(split.tax()) + " to " + taxRecipient + ")");
            }
            noteCapitalFlow(target.id(), -autoEscrow);
            remaining = 0;
        }
        if (buyer.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(buyer.id(), -premium);
        }
        manager.announce(target, "OPTION BOUGHT: " + holderName(buyer) + " bought " + contracts
                + " " + (call ? "call" : "put") + " contract(s) on " + target.name()
                + " at strike " + money2(strike) + " for premium " + money2(premium)
                + " - " + String.join("; ", writerNotes) + ".");
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /** Mark-to-market value of a holder's bought options on one listing (or all when target null). */
    public double optionValueOf(MarketMath.Holder holder, Company target) {
        double total = 0;
        List<Company> scope = target != null ? List.of(target) : listedCompanies();
        for (Company co : scope) {
            MarketListing l = listings.get(co.id());
            if (l == null) {
                continue;
            }
            for (MarketListing.OptionContract o : l.options()) {
                if (MarketListing.OptionContract.OPEN.equals(o.status())
                        && o.buyerKey().equals(holder.key())) {
                    double intrinsic = MarketWaveCMath.intrinsic(o.call(), o.strike(),
                            l.lastPrice(), optionSharesPerContract(), o.contracts());
                    total += MarketWaveCMath.optionValue(o.escrow(), intrinsic, o.premium(),
                            o.closesLeft(), o.termDays());
                }
            }
        }
        return r2(total);
    }

    /** One-line option book readout for a listing + a holder's position. */
    public String optionLine(MarketMath.Holder holder, Company target) {
        MarketListing l = freshListing(target.id());
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        int offers = 0;
        int open = 0;
        double escrow = 0;
        for (MarketListing.OptionContract o : l.options()) {
            if (MarketListing.OptionContract.OFFER.equals(o.status())) {
                offers += o.contracts();
            } else if (MarketListing.OptionContract.OPEN.equals(o.status())) {
                open += o.contracts();
                escrow += o.escrow();
            }
        }
        return "Options on " + target.name() + ": " + open + " open contract(s) backed by "
                + money2(r2(escrow)) + " escrow, " + offers + " on offer; "
                + optionQuoteLine(target, true, 1) + " " + holderName(holder)
                + "'s bought options are worth " + money2(optionValueOf(holder, target)) + ".";
    }

    /**
     * Settle one option at the current close price (expiry, estate,
     * disband): intrinsic from escrow to the buyer, remainder to
     * the writer; unpayable legs route HQ/endowment, never burn.
     * An unsold offer simply returns its escrow.
     */
    private void settleOption(Company target, MarketListing l,
                              MarketListing.OptionContract o, String why) {
        l.options().remove(o);
        MarketMath.Holder writer = MarketMath.Holder.parse(o.writerKey());
        if (MarketListing.OptionContract.OFFER.equals(o.status())
                || o.buyerKey().isEmpty()) {
            String note = "";
            if (o.escrow() > 0 && (writer == null || !payChecked(writer, o.escrow()))) {
                String routed = manager.creditJurisdictionOrEndowment(target, o.escrow(),
                        "unpayable option escrow return");
                note = " Escrow could not land on the writer - routed to " + routed + ".";
            }
            if (writer != null && writer.type() == MarketMath.HolderType.COMPANY) {
                noteCapitalFlow(writer.id(), o.escrow());
            }
            manager.announce(target, "OPTION OFFER EXPIRED (" + why + "): "
                    + (writer == null ? o.writerKey() : holderName(writer)) + "'s "
                    + o.contracts() + " " + (o.call() ? "call" : "put") + " contract(s) on "
                    + target.name() + " went unsold - escrow " + money2(o.escrow())
                    + " returned." + note);
            return;
        }
        double intrinsic = MarketWaveCMath.intrinsic(o.call(), o.strike(), l.lastPrice(),
                optionSharesPerContract(), o.contracts());
        MarketWaveCMath.OptionSettlement s = MarketWaveCMath.optionSettlement(o.escrow(), intrinsic);
        MarketMath.Holder buyer = MarketMath.Holder.parse(o.buyerKey());
        String payoutNote = "";
        if (s.payout() > 0 && (buyer == null || !payChecked(buyer, s.payout()))) {
            String routed = manager.creditJurisdictionOrEndowment(target, s.payout(),
                    "unpayable option settlement");
            payoutNote = " Payout could not land on the buyer - routed to " + routed + ".";
        } else if (buyer != null) {
            garnishPlayerLanding(buyer, s.payout());
        }
        String remainderNote = "";
        if (s.remainder() > 0 && (writer == null || !payChecked(writer, s.remainder()))) {
            String routed = manager.creditJurisdictionOrEndowment(target, s.remainder(),
                    "unpayable option escrow remainder");
            remainderNote = " Remainder could not land on the writer - routed to " + routed + ".";
        }
        if (writer != null && writer.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(writer.id(), s.remainder());
        }
        manager.announce(target, "OPTION SETTLED (" + why + "): " + o.contracts() + " "
                + (o.call() ? "call" : "put") + " contract(s) on " + target.name()
                + " at strike " + money2(o.strike()) + ", close " + money2(l.lastPrice())
                + " - intrinsic " + money2(intrinsic) + ", buyer "
                + (buyer == null ? o.buyerKey() : holderName(buyer)) + " paid "
                + money2(s.payout()) + " from escrow"
                + (s.cappedAtEscrow() ? " (capped at the escrow - writer loss stops there)" : "")
                + ", remainder " + money2(s.remainder()) + " returned to writer "
                + (writer == null ? o.writerKey() : holderName(writer)) + "."
                + payoutNote + remainderNote);
    }

    // ----- commodity futures -----

    private MarketListing futuresBook(boolean create) {
        MarketListing book = listings.get(FUTURES_BOOK_ID);
        if (book == null && create) {
            book = new MarketListing(FUTURES_BOOK_ID);
            listings.put(FUTURES_BOOK_ID, book);
        }
        return book;
    }

    /** Current spot index for a commodity (base price until the first close moves it). */
    public double commoditySpot(String commodity) {
        String c = MarketWaveCMath.commodity(commodity);
        if (c == null) {
            return 0;
        }
        MarketListing book = futuresBook(false);
        Double spot = book == null ? null : book.spotPrices().get(c);
        return spot != null && spot > 0 ? spot : commodityBase(c);
    }

    /** Futures readout: spot indices + open interest. */
    public String futuresLine() {
        MarketListing book = futuresBook(false);
        StringBuilder sb = new StringBuilder("Commodity futures spot:");
        for (String c : List.of("wheat", "iron", "gold")) {
            int open = 0;
            if (book != null) {
                for (MarketListing.FutureContract f : book.futures()) {
                    if (f.live() && f.commodity().equals(c)) {
                        open += f.contracts();
                    }
                }
            }
            sb.append(" ").append(c).append(" ").append(money2(commoditySpot(c)))
                    .append(" (").append(open).append(" open)");
        }
        sb.append("; margin ").append(futureMarginPercent())
                .append("% of notional, term ").append(futureTermDays())
                .append(" close(s), cash-settled zero-sum from the margin pool.");
        return sb.toString();
    }

    /**
     * Open a futures contract: margin drawn exact into the cohort
     * pool, entry at the current spot index. Hedging and
     * speculation are the same contract on the same rules for
     * every holder kind.
     */
    public String openFuture(MarketMath.Holder holder, String commodity, boolean longSide,
                             int contracts) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (holder.type() == MarketMath.HolderType.FUND) {
            return "The index fund does not trade futures.";
        }
        String c = MarketWaveCMath.commodity(commodity);
        if (c == null) {
            return "Unknown commodity - traded: wheat, iron, gold.";
        }
        if (contracts <= 0 || contracts > futureMaxContracts()) {
            return "Contract count must be 1.." + futureMaxContracts() + ".";
        }
        MarketListing book = futuresBook(true);
        refreshListing(book);
        double spot = commoditySpot(c);
        double margin = MarketWaveCMath.futureMargin(spot, futureUnitsPerContract(), contracts,
                futureMarginPercent());
        if (balanceOf(holder) < margin - 1e-9 || !draw(holder, margin)) {
            return holderName(holder) + " cannot post the " + money2(margin)
                    + " margin (" + futureMarginPercent() + "% of notional at spot "
                    + money2(spot) + ").";
        }
        MarketListing.FutureContract f = new MarketListing.FutureContract();
        f.setHolderKey(holder.key());
        f.setCommodity(c);
        f.setLongSide(longSide);
        f.setContracts(contracts);
        f.setEntrySpot(spot);
        f.setMargin(margin);
        f.setTermDays(futureTermDays());
        f.setStatus(MarketListing.FutureContract.OPEN);
        book.futures().add(f);
        book.spotPrices().putIfAbsent(c, spot);
        if (holder.type() == MarketMath.HolderType.COMPANY) {
            noteCapitalFlow(holder.id(), -margin);
        }
        plugin.getLogger().info("[Futures] " + holderName(holder) + " opened "
                + (longSide ? "LONG" : "SHORT") + " " + contracts + " " + c
                + " contract(s) at spot " + money2(spot) + ", margin " + money2(margin)
                + " escrowed, expiry in " + futureTermDays() + " close(s).");
        save();
        manager.save();
        syncSharedListing(book, true);
        return null;
    }

    /** Mark-to-market value of a holder's open futures (margin + P&amp;L, floored). */
    public double futureValueOf(MarketMath.Holder holder) {
        MarketListing book = futuresBook(false);
        if (book == null) {
            return 0;
        }
        double total = 0;
        for (MarketListing.FutureContract f : book.futures()) {
            if (f.live() && f.holderKey().equals(holder.key())) {
                double pnl = MarketWaveCMath.futurePnl(f.longSide(), f.entrySpot(),
                        commoditySpot(f.commodity()), futureUnitsPerContract(), f.contracts());
                total += MarketWaveCMath.futureValue(f.margin(), pnl);
            }
        }
        return r2(total);
    }

    /** A holder's futures position readout. */
    public String futurePositionLine(MarketMath.Holder holder) {
        MarketListing book = futuresBook(false);
        List<String> parts = new ArrayList<>();
        if (book != null) {
            for (MarketListing.FutureContract f : book.futures()) {
                if (f.live() && f.holderKey().equals(holder.key())) {
                    double pnl = MarketWaveCMath.futurePnl(f.longSide(), f.entrySpot(),
                            commoditySpot(f.commodity()), futureUnitsPerContract(), f.contracts());
                    parts.add((f.longSide() ? "long " : "short ") + f.contracts() + " "
                            + f.commodity() + " @ " + money2(f.entrySpot()) + " (spot "
                            + money2(commoditySpot(f.commodity())) + ", P&L " + money2(pnl)
                            + ", margin " + money2(f.margin()) + ", "
                            + f.closesLeft() + " close(s) left)");
                }
            }
        }
        return holderName(holder) + " futures: "
                + (parts.isEmpty() ? "none open." : String.join("; ", parts) + ".");
    }

    /**
     * Settle one expiring cohort (same commodity, same expiry
     * close) zero-sum exact from the margin pool: losers forfeit
     * up to their margin, winners claim pro-rata when the pool is
     * short, uniform tax on gains routes like the index fee (the
     * largest constituent's HQ/endowment), remaining margin
     * returns. Unpayable legs route the same way, never burn.
     */
    private void settleFutureCohort(MarketListing book, String commodity,
                                    List<MarketListing.FutureContract> cohort) {
        if (cohort.isEmpty()) {
            return;
        }
        double spot = commoditySpot(commodity);
        Map<String, Double> margins = new java.util.LinkedHashMap<>();
        Map<String, Double> pnls = new java.util.LinkedHashMap<>();
        for (MarketListing.FutureContract f : cohort) {
            margins.put(f.id().toString(), f.margin());
            pnls.put(f.id().toString(), MarketWaveCMath.futurePnl(f.longSide(), f.entrySpot(),
                    spot, futureUnitsPerContract(), f.contracts()));
        }
        // Uniform tax at the largest constituent's HQ climate rate
        // (the futures book has no HQ of its own - the index-fee road).
        double taxRate = 0;
        Map<UUID, Double> caps = indexConstituentCaps();
        UUID largest = null;
        double best = -1;
        for (Map.Entry<UUID, Double> e : caps.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                largest = e.getKey();
            }
        }
        Company taxHome = largest == null ? null : manager.byId(largest);
        if (taxHome != null) {
            taxRate = taxRateFor(taxHome);
        }
        Map<String, MarketWaveCMath.FutureLeg> legs =
                MarketWaveCMath.futureSettlement(margins, pnls, taxRate);
        double taxTotal = 0;
        List<String> notes = new ArrayList<>();
        for (MarketListing.FutureContract f : cohort) {
            book.futures().remove(f);
            MarketWaveCMath.FutureLeg leg = legs.get(f.id().toString());
            MarketMath.Holder holder = MarketMath.Holder.parse(f.holderKey());
            taxTotal = r2(taxTotal + leg.tax());
            String note = "";
            if (leg.payout() > 0 && (holder == null || !payChecked(holder, leg.payout()))) {
                String routed = taxHome != null
                        ? manager.creditJurisdictionOrEndowment(taxHome, leg.payout(),
                                "unpayable futures settlement")
                        : routeIndexFee(leg.payout());
                note = " (payout routed to " + routed + ")";
            } else if (holder != null) {
                garnishPlayerLanding(holder, leg.payout());
            }
            if (holder != null && holder.type() == MarketMath.HolderType.COMPANY) {
                noteCapitalFlow(holder.id(), leg.payout());
            }
            notes.add((holder == null ? f.holderKey() : holderName(holder)) + " "
                    + (f.longSide() ? "long" : "short") + " " + f.contracts()
                    + " entry " + money2(f.entrySpot()) + " P&L "
                    + money2(pnls.get(f.id().toString())) + " paid " + money2(leg.payout())
                    + note);
        }
        String taxRecipient = taxTotal > 0 ? routeIndexFee(taxTotal) : "no tax";
        plugin.getLogger().info("[Futures] " + commodity + " cohort settled at spot "
                + money2(spot) + ": " + String.join("; ", notes)
                + ". Gain tax " + money2(taxTotal) + " to " + taxRecipient + ".");
        if (taxHome != null) {
            manager.announce(taxHome, "Futures settled: " + commodity + " at spot "
                    + money2(spot) + " - " + cohort.size() + " contract(s) cash-settled "
                    + "zero-sum from the margin pool, gain tax " + money2(taxTotal)
                    + " to " + taxRecipient + ".");
        }
    }

    // ----- proxy fights -----

    /** Resolve a raider's default appointee: the raider themself / its CEO / faction leader. */
    private UUID defaultAppointee(MarketMath.Holder raider) {
        return switch (raider.type()) {
            case PLAYER -> raider.id();
            case COMPANY -> {
                Company co = manager.byId(raider.id());
                yield co == null ? null : co.ceo();
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null
                        : manager.factions().byId(raider.id(), null);
                yield f == null ? null : f.leader();
            }
            case CITIZEN, FUND -> null;
        };
    }

    /**
     * Open a proxy fight: an accumulator at/over the threshold
     * names an appointee (null = the raider-side default) and
     * shareholders vote share-weighted over the window. One fight
     * per listing, cooldown between fights.
     */
    public String startProxyFight(MarketMath.Holder raider, Company target, UUID appointee) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (raider.type() == MarketMath.HolderType.CITIZEN
                || raider.type() == MarketMath.HolderType.FUND) {
            return "Citizens and the index fund vote in proxy fights; they do not lead them.";
        }
        if (raider.type() == MarketMath.HolderType.COMPANY && raider.id().equals(target.id())) {
            return "A company cannot proxy-fight itself.";
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (l.proxyFight() != null) {
            return "A proxy fight is already live on " + target.name() + ".";
        }
        if (l.proxyCooldownCloses() > 0) {
            return "Proxy fights on " + target.name() + " are on cooldown for "
                    + l.proxyCooldownCloses() + " more close(s).";
        }
        int shares = l.sharesOf(raider.key());
        if (!MarketWaveCMath.proxyThresholdMet(shares, l.outstanding(), proxyThresholdPercent())) {
            return holderName(raider) + " holds " + shares + " of " + l.outstanding()
                    + " shares - opening a proxy fight needs " + proxyThresholdPercent()
                    + "% of outstanding.";
        }
        UUID named = appointee != null ? appointee : defaultAppointee(raider);
        MarketListing.ProxyFight fight = new MarketListing.ProxyFight();
        fight.setRaiderKey(raider.key());
        fight.setAppointee(named);
        fight.setClosesLeft(proxyWindowCloses());
        fight.setStartedAt(System.currentTimeMillis());
        fight.votes().put(raider.key(), true);
        l.setProxyFight(fight);
        manager.announce(target, "PROXY FIGHT: " + holderName(raider) + " (" + shares
                + " shares) challenges the board of " + target.name() + " and names "
                + (named == null ? "its own control" : manager.playerName(named))
                + " - shareholders vote share-weighted for " + proxyWindowCloses()
                + " close(s); support must beat opposition and reach "
                + proxyQuorumPercent() + "% of outstanding. Vote: /company market proxy vote "
                + target.name() + " support|oppose.");
        CompanyEvents.emit(plugin, "proxy_fight", target, holderName(raider),
                "Proxy fight opened on " + target.name() + " by " + holderName(raider));
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /** Cast (or change) a share-weighted proxy vote. Citizens vote through ArgutusNPCs. */
    public String proxyVote(MarketMath.Holder holder, Company target, boolean support) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (holder.type() == MarketMath.HolderType.FUND) {
            return "The index fund abstains in proxy fights.";
        }
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (l.proxyFight() == null) {
            return "No proxy fight is live on " + target.name() + ".";
        }
        if (holder.key().equals(selfKey(target))) {
            return "The company's own holding does not vote in its proxy fight.";
        }
        int shares = l.sharesOf(holder.key());
        if (shares <= 0) {
            return holderName(holder) + " holds no shares in " + target.name()
                    + " - only shareholders vote.";
        }
        l.proxyFight().votes().put(holder.key(), support);
        MarketWaveCMath.ProxyTally tally = MarketWaveCMath.proxyTally(
                l.proxyFight().votes(), l.holdings(), l.outstanding(), proxyQuorumPercent());
        manager.announce(target, "Proxy vote: " + holderName(holder) + " votes "
                + (support ? "SUPPORT" : "OPPOSE") + " with " + shares + " shares in "
                + target.name() + " (support " + tally.supportShares() + " vs oppose "
                + tally.opposeShares() + ", " + l.proxyFight().closesLeft()
                + " close(s) left).");
        save();
        syncSharedListing(l, true);
        return null;
    }

    /**
     * Incumbent defense - buyback: the company buys its own shares
     * through the core trade path into the self-holding (treasury
     * cash out, spread routed like every trade), shrinking the
     * float the raider's percentage is measured against. CEO/board
     * authorization is the caller's door check.
     */
    public String proxyDefenseBuyback(Company target, int shares) {
        MarketListing l = listings.get(target.id());
        if (l == null || l.proxyFight() == null) {
            return "No proxy fight is live on " + target.name() + " to defend against.";
        }
        TradeResult r = coreBuy(new MarketMath.Holder(MarketMath.HolderType.COMPANY, target.id()),
                target, shares, false);
        if (r.error() != null) {
            return r.error();
        }
        manager.announce(target, "PROXY DEFENSE (buyback): " + target.name() + " bought back "
                + r.filled() + " shares for " + money2(r.moved())
                + " into its own holding against the proxy fight.");
        save();
        manager.save();
        return null;
    }

    /** Incumbent defense - poison pill through the section 23 seam. */
    public String proxyDefensePill(Company target) {
        MarketListing l = listings.get(target.id());
        if (l == null || l.proxyFight() == null) {
            return "No proxy fight is live on " + target.name() + " to defend against.";
        }
        int issued = poisonPillDilute(target.id(), l.proxyFight().raiderKey(), 0.25);
        if (issued <= 0) {
            return "The poison pill could not fire (empty pool or no eligible holders).";
        }
        manager.announce(target, "PROXY DEFENSE (poison pill): " + target.name() + " issued "
                + issued + " shares to holders other than the raider.");
        return null;
    }

    /**
     * White knight: a friendly holder declares for the incumbent,
     * is recorded on the fight, and casts its shares OPPOSE. The
     * knight accumulates further through the ordinary buy path -
     * no treasury is conscripted without its own door.
     */
    public String proxyWhiteKnight(MarketMath.Holder knight, Company target) {
        MarketListing l = listings.get(target.id());
        if (l != null) {
            refreshListing(l);
        }
        if (l == null || l.proxyFight() == null) {
            return "No proxy fight is live on " + target.name() + ".";
        }
        if (knight.key().equals(l.proxyFight().raiderKey())) {
            return "The raider cannot be its own white knight.";
        }
        if (l.sharesOf(knight.key()) <= 0) {
            return holderName(knight) + " holds no shares in " + target.name()
                    + " - a white knight first buys a stake through the market.";
        }
        l.proxyFight().setWhiteKnightKey(knight.key());
        String err = proxyVote(knight, target, false);
        if (err != null) {
            return err;
        }
        manager.announce(target, "WHITE KNIGHT: " + holderName(knight) + " rides for the "
                + "incumbent board of " + target.name() + " with "
                + l.sharesOf(knight.key()) + " shares against the proxy fight.");
        save();
        syncSharedListing(l, true);
        return null;
    }

    /** Proxy fight readout for a company (or "none"). */
    public String proxyLineFor(Company target) {
        MarketListing l = freshListing(target.id());
        if (l == null || !l.listed()) {
            return target.name() + " is not listed.";
        }
        if (l.proxyFight() == null) {
            return "Proxy: no fight live on " + target.name()
                    + (l.proxyCooldownCloses() > 0
                            ? " (cooldown " + l.proxyCooldownCloses() + " close(s))"
                            : " (an accumulator at " + proxyThresholdPercent()
                                    + "% may open one)") + ".";
        }
        MarketListing.ProxyFight fight = l.proxyFight();
        MarketMath.Holder raider = MarketMath.Holder.parse(fight.raiderKey());
        MarketWaveCMath.ProxyTally tally = MarketWaveCMath.proxyTally(
                fight.votes(), l.holdings(), l.outstanding(), proxyQuorumPercent());
        return "Proxy fight on " + target.name() + ": raider "
                + (raider == null ? fight.raiderKey() : holderName(raider))
                + " names " + (fight.appointee() == null ? "its own control"
                        : manager.playerName(fight.appointee()))
                + "; support " + tally.supportShares() + " vs oppose " + tally.opposeShares()
                + " of " + l.outstanding() + " outstanding (quorum " + proxyQuorumPercent()
                + "%), " + fight.closesLeft() + " close(s) left"
                + (fight.whiteKnightKey().isEmpty() ? "" : "; white knight "
                        + holderName(MarketMath.Holder.parse(fight.whiteKnightKey()))) + ".";
    }

    /** Tally a finished fight: success transfers control through the governance seam. */
    private void resolveProxyFight(Company target, MarketListing l) {
        MarketListing.ProxyFight fight = l.proxyFight();
        if (fight == null) {
            return;
        }
        MarketWaveCMath.ProxyTally tally = MarketWaveCMath.proxyTally(
                fight.votes(), l.holdings(), l.outstanding(), proxyQuorumPercent());
        MarketMath.Holder raider = MarketMath.Holder.parse(fight.raiderKey());
        String raiderName = raider == null ? fight.raiderKey() : holderName(raider);
        l.setProxyFight(null);
        l.setProxyCooldownCloses(proxyCooldownCloses());
        if (!tally.passed()) {
            manager.announce(target, "PROXY FIGHT FAILED: shareholders of " + target.name()
                    + " reject " + raiderName + " (support " + tally.supportShares()
                    + " vs oppose " + tally.opposeShares() + " of " + l.outstanding()
                    + ") - the incumbent board stands.");
            CompanyEvents.emit(plugin, "proxy_fight_failed", target, raiderName,
                    "Proxy fight on " + target.name() + " failed");
            return;
        }
        // Success: a company raider takes control as parent (the
        // merger seam); a named free appointee is installed CEO
        // through the shareholder-vote seam (golden share still
        // vetoes). Both may land; either is announced exact.
        List<String> landed = new ArrayList<>();
        if (raider != null && raider.type() == MarketMath.HolderType.COMPANY) {
            String err = setParentCompanySystem(target.id(), raider.id());
            landed.add(err == null
                    ? target.name() + " becomes a subsidiary of " + raiderName
                    : "parent transfer refused: " + err);
        }
        UUID appointee = fight.appointee();
        if (appointee != null && !appointee.equals(target.ceo())) {
            Company other = manager.companyOf(appointee);
            if (other == null || other.id().equals(target.id())) {
                String err = governanceInstallCeo(target.id(), appointee, false,
                        "proxy fight won by " + raiderName + " " + tally.supportShares()
                                + " to " + tally.opposeShares());
                landed.add(err == null
                        ? manager.playerName(appointee) + " installed as CEO"
                        : "CEO install refused: " + err);
            } else {
                landed.add("appointee " + manager.playerName(appointee)
                        + " belongs to " + other.name() + " and cannot take the chair");
            }
        }
        if (landed.isEmpty()) {
            landed.add("control passes to " + raiderName + " as majority voice");
        }
        manager.announce(target, "PROXY FIGHT WON: " + raiderName + " carries the shareholders "
                + "of " + target.name() + " " + tally.supportShares() + " to "
                + tally.opposeShares() + " - " + String.join("; ", landed) + ".");
        CompanyEvents.takeover(plugin, target, raiderName);
        if (l.listed() && bondDefaultSentimentHit() > 0) {
            // Press interlock: a won fight is market news either way.
            applyMarketSentiment(target.id(), -0.02,
                    "Proxy fight reshapes " + target.name());
        }
    }

    // ----- bank runs / panics -----

    /** Stored confidence, or the configured default when never measured. */
    public double bankConfidenceOf(Company co) {
        MarketListing l = listings.get(co.id());
        double stored = l == null ? -1 : l.bankConfidence();
        return stored < 0 ? Math.max(0, Math.min(1, bankDefaultConfidence())) : stored;
    }

    private MarketListing bankRecord(Company co) {
        MarketListing l = listings.get(co.id());
        if (l == null) {
            l = record(co);
        }
        return l;
    }

    /** Missed/defaulted bond count on a company's own book (bad-news input). */
    private int badPaperCount(MarketListing l) {
        int n = 0;
        if (l != null) {
            for (MarketListing.BondIssue b : l.bondIssues()) {
                if (MarketListing.BondIssue.MISSED.equals(b.status())
                        || MarketListing.BondIssue.DEFAULTED.equals(b.status())) {
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * Bank-run readout. A banking company reads confidence,
     * deposits, liquidity, queue and crisis state; any other
     * company reads its confidence target (no deposits to run on);
     * a faction id reads its treasury confidence (faction banks
     * hold no deposit ledger here - named limit).
     */
    public String bankRunLineFor(UUID companyId) {
        Company co = manager.byId(companyId);
        if (co == null) {
            if (manager.factions() != null) {
                FactionsHook.FactionInfo f = manager.factions().byId(companyId, null);
                if (f != null) {
                    double treasury = manager.factions().treasuryBalance(companyId);
                    MarketListing book = listings.get(companyId);
                    double target = MarketWaveCMath.confidenceTarget(treasury, 0, 0,
                            false, false, badPaperCount(book));
                    return "Bank confidence: " + f.name() + " (faction treasury "
                            + money2(treasury) + ") reads "
                            + String.format(java.util.Locale.ROOT, "%.0f%%", target * 100.0)
                            + " - factions hold no deposit ledger in Companies, "
                            + "so there is no depositor queue to run.";
                }
            }
            return "No such company.";
        }
        MarketListing l = listings.get(co.id());
        double confidence = bankConfidenceOf(co);
        if (!co.isBank()) {
            double target = MarketWaveCMath.confidenceTarget(companyTreasuryBalance(co), 0,
                    l == null ? 0 : l.sentiment(), co.inDebt(), false, badPaperCount(l));
            return "Bank confidence: " + co.name() + " is not a banking company - confidence "
                    + String.format(java.util.Locale.ROOT, "%.0f%%", target * 100.0)
                    + " on treasury/sentiment/debt, no deposits to run on.";
        }
        double deposits = plugin.bank() == null ? 0 : plugin.bank().totalDeposits(co.id());
        double queued = plugin.bank() == null ? 0 : plugin.bank().queuedWithdrawals(co.id());
        String state = l != null && l.bankCollapsed() ? "COLLAPSED"
                : l != null && l.crisisCloses() > 0 ? "LIQUIDITY CRISIS ("
                        + l.crisisCloses() + " close(s), bailout or collapse after "
                        + bankCrisisGraceCloses() + " grace close(s))"
                : co.bankFrozen() ? "FROZEN (withdrawals queue)"
                : MarketWaveCMath.panic(confidence, bankPanicThreshold()) ? "PANIC"
                : "stable";
        return "Bank run watch: " + co.name() + " confidence "
                + String.format(java.util.Locale.ROOT, "%.0f%%", confidence * 100.0)
                + " (panic under " + String.format(java.util.Locale.ROOT, "%.0f%%",
                        bankPanicThreshold() * 100.0)
                + "), deposits " + money2(deposits) + ", liquid treasury "
                + money2(companyTreasuryBalance(co)) + ", queued withdrawals "
                + money2(queued) + ", state " + state + ".";
    }

    /**
     * Panic withdrawal for one deposit owner across every bank:
     * paid at once where the bank is liquid and unfrozen, queued
     * in request order against the freeze queue where it is not.
     * Citizens are paid on the purse rail; a refused purse queues
     * instead of burning. Returns error or null.
     */
    public String panicWithdraw(Loan.PartyType ownerType, UUID ownerId) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (plugin.bank() == null) {
            return "Banking is unavailable.";
        }
        List<com.argutus.companies.model.DepositAccount> accounts = new ArrayList<>();
        accounts.addAll(plugin.bank().depositsOfOwner(ownerType, ownerId));
        if (ownerType == Loan.PartyType.CITIZEN) {
            // A citizen deposit may sit under either party type.
            accounts.addAll(plugin.bank().depositsOfOwner(Loan.PartyType.PLAYER, ownerId));
        }
        if (accounts.isEmpty()) {
            return "No deposits found to withdraw.";
        }
        double paid = 0;
        double queued = 0;
        for (com.argutus.companies.model.DepositAccount acc : accounts) {
            Company bankCo = manager.byId(acc.bankCompanyId());
            if (bankCo == null) {
                continue;
            }
            double amount = r2(acc.balance());
            boolean liquid = !bankCo.bankFrozen()
                    && companyTreasuryBalance(bankCo) >= amount - 1e-9;
            boolean landed = false;
            if (liquid && withdrawCompanyTreasury(bankCo, amount)) {
                MarketMath.Holder payee = switch (ownerType) {
                    case CITIZEN -> new MarketMath.Holder(MarketMath.HolderType.CITIZEN, ownerId);
                    case COMPANY -> new MarketMath.Holder(MarketMath.HolderType.COMPANY, ownerId);
                    case FACTION -> new MarketMath.Holder(MarketMath.HolderType.FACTION, ownerId);
                    case PLAYER -> new MarketMath.Holder(MarketMath.HolderType.PLAYER, ownerId);
                };
                landed = payChecked(payee, amount);
                if (!landed) {
                    depositCompanyTreasury(bankCo, amount); // refund the vault exact
                }
            }
            if (landed) {
                acc.setBalance(0);
                paid = r2(paid + amount);
                manager.announce(bankCo, "Panic withdrawal: " + money2(amount)
                        + " withdrawn from " + bankCo.name() + " in full.");
            } else {
                if (!bankCo.bankFrozen()) {
                    bankCo.setBankFrozen(true);
                    CompanyEvents.emit(plugin, "bank_freeze", bankCo, null,
                            bankCo.name() + " has entered a LIQUIDITY FREEZE - withdrawals queue in order");
                }
                double q = plugin.bank().queuePanicWithdrawal(acc, amount);
                queued = r2(queued + q);
                manager.announce(bankCo, "PANIC WITHDRAWAL QUEUED: " + money2(q)
                        + " queued against " + bankCo.name()
                        + " - paid pro-rata as liquidity returns (confidence "
                        + String.format(java.util.Locale.ROOT, "%.0f%%",
                                bankConfidenceOf(bankCo) * 100.0) + ").");
            }
        }
        plugin.bank().save();
        manager.save();
        save();
        if (paid <= 0 && queued <= 0) {
            return "No deposits could be withdrawn or queued.";
        }
        return null;
    }

    /**
     * Faction bailout: the faction treasury covers the bank's
     * liquidity shortfall (deposits over liquid treasury), routed
     * exact and announced; confidence is restored toward stable
     * and the freeze lifts once the queue is covered. A partial
     * bailout below the shortfall is refused - half a rescue is
     * just a slower collapse with the faction's money in it.
     */
    public String bailoutBank(UUID factionId, Company bankCo) {
        String degraded = degradedRefusal();
        if (degraded != null) {
            return degraded;
        }
        if (!bankCo.isBank()) {
            return bankCo.name() + " is not a banking company.";
        }
        if (manager.factions() == null || manager.factions().byId(factionId, null) == null) {
            return "No such faction to bail out " + bankCo.name() + ".";
        }
        double deposits = plugin.bank() == null ? 0 : plugin.bank().totalDeposits(bankCo.id());
        double need = MarketWaveCMath.bailoutNeed(companyTreasuryBalance(bankCo), deposits);
        FactionsHook.FactionInfo faction = manager.factions().byId(factionId, null);
        if (need <= 0) {
            return bankCo.name() + " has no liquidity shortfall to bail out (deposits "
                    + money2(deposits) + ", treasury " + money2(companyTreasuryBalance(bankCo)) + ").";
        }
        if (manager.factions().treasuryBalance(factionId) < need - 1e-9
                || !manager.factions().treasuryWithdraw(factionId, need)) {
            return faction.name() + "'s treasury cannot cover the " + money2(need)
                    + " bailout " + bankCo.name() + " needs.";
        }
        if (!depositCompanyTreasury(bankCo, need)) {
            manager.factions().treasuryDeposit(factionId, need);
            return "The bailout could not land in " + bankCo.name() + "'s treasury - refunded.";
        }
        MarketListing l = bankRecord(bankCo);
        l.setBankConfidence(Math.max(bankConfidenceOf(bankCo), 0.65));
        l.setCrisisCloses(0);
        double queued = plugin.bank() == null ? 0 : plugin.bank().queuedWithdrawals(bankCo.id());
        if (queued <= companyTreasuryBalance(bankCo) + 1e-9) {
            bankCo.setBankFrozen(false);
        }
        noteCapitalFlow(bankCo.id(), need);
        manager.announce(bankCo, "BAILOUT: " + faction.name() + " treasury covers "
                + bankCo.name() + "'s " + money2(need) + " liquidity shortfall - depositors "
                + "made whole on paper, confidence restored to "
                + String.format(java.util.Locale.ROOT, "%.0f%%", l.bankConfidence() * 100.0)
                + (bankCo.bankFrozen() ? ", freeze stands until the queue clears."
                        : ", freeze lifted."));
        CompanyEvents.emit(plugin, "bank_bailout", bankCo, faction.name(),
                faction.name() + " bailed out " + bankCo.name() + " for " + money2(need));
        if (l.listed()) {
            applyMarketSentiment(bankCo.id(), 0.03, faction.name() + " bails out " + bankCo.name());
        }
        save();
        manager.save();
        syncSharedListing(l, true);
        return null;
    }

    /**
     * Collapse: remaining assets (liquid treasury + endowment) are
     * swept and distributed to depositors pro-rata exact to the
     * cent; accounts and queue close, the shortfall is written
     * down, sentiment/press interlock fires. Nothing is minted to
     * make depositors whole - they share what is actually there.
     */
    private void collapseBank(Company bankCo, String why) {
        MarketListing l = bankRecord(bankCo);
        double deposits = plugin.bank() == null ? 0 : plugin.bank().totalDeposits(bankCo.id());
        double treasury = companyTreasuryBalance(bankCo);
        double endowment = bankCo.endowmentFund();
        double assets = r2(treasury + endowment);
        Map<String, Double> claims = new java.util.LinkedHashMap<>();
        Map<String, com.argutus.companies.model.DepositAccount> byKey = new HashMap<>();
        if (plugin.bank() != null) {
            for (com.argutus.companies.model.DepositAccount acc
                    : plugin.bank().accountsOf(bankCo.id())) {
                if (acc.balance() > 0) {
                    String key = acc.ownerType() + ":" + acc.ownerId();
                    claims.merge(key, r2(acc.balance()), Double::sum);
                    byKey.put(key, acc);
                }
            }
        }
        // Sweep the assets first; only what the sweep took is distributed.
        double swept = 0;
        if (treasury > 0 && withdrawCompanyTreasury(bankCo, r2(treasury))) {
            swept = r2(swept + treasury);
        }
        if (endowment > 0) {
            bankCo.setEndowmentFund(0);
            swept = r2(swept + endowment);
        }
        Map<String, Double> payouts = MarketWaveCMath.collapsePayouts(
                Math.min(swept, deposits > 0 ? deposits : swept), claims);
        double paidTotal = 0;
        for (Map.Entry<String, Double> e : payouts.entrySet()) {
            double amount = e.getValue();
            if (amount <= 0) {
                continue;
            }
            String[] parts = e.getKey().split(":", 2);
            Loan.PartyType type = Loan.PartyType.valueOf(parts[0]);
            UUID ownerId = UUID.fromString(parts[1]);
            MarketMath.Holder payee = switch (type) {
                case CITIZEN -> new MarketMath.Holder(MarketMath.HolderType.CITIZEN, ownerId);
                case COMPANY -> new MarketMath.Holder(MarketMath.HolderType.COMPANY, ownerId);
                case FACTION -> new MarketMath.Holder(MarketMath.HolderType.FACTION, ownerId);
                case PLAYER -> new MarketMath.Holder(MarketMath.HolderType.PLAYER, ownerId);
            };
            if (!payChecked(payee, amount)) {
                // Citizen purse refused: try the Vault rail, else the
                // jurisdiction/endowment - collapse money never burns.
                boolean landed = type == Loan.PartyType.CITIZEN
                        && manager.deposit(ownerId, amount);
                if (!landed) {
                    manager.creditJurisdictionOrEndowment(bankCo, amount,
                            "unpayable collapse distribution");
                }
            } else {
                garnishPlayerLanding(payee, amount);
            }
            paidTotal = r2(paidTotal + amount);
        }
        double leftover = r2(swept - paidTotal);
        if (leftover > 0) {
            // Assets above deposit claims stay with the bank shell.
            depositCompanyTreasury(bankCo, leftover);
        }
        if (plugin.bank() != null) {
            plugin.bank().closeAllDeposits(bankCo.id());
        }
        l.setBankCollapsed(true);
        l.setBankConfidence(0);
        l.setCrisisCloses(0);
        bankCo.setBankFrozen(true);
        noteCapitalFlow(bankCo.id(), -paidTotal);
        manager.announce(bankCo, "BANK COLLAPSE: " + bankCo.name() + " has COLLAPSED (" + why
                + ") - remaining assets " + money2(swept) + " distributed pro-rata to "
                + "depositors (" + money2(paidTotal) + " paid on " + money2(deposits)
                + " of deposits); the shortfall is written down and the deposit ledger closes.");
        CompanyEvents.emit(plugin, "bank_collapse", bankCo, null,
                bankCo.name() + " collapsed; depositors shared " + money2(paidTotal));
        if (l.listed()) {
            applyMarketSentiment(bankCo.id(), -bondDefaultSentimentHit(),
                    bankCo.name() + " collapses in a bank run");
        }
        save();
        manager.save();
        syncSharedListing(l, true);
    }

    // ----- wave C close step -----

    /**
     * The close's wave C step: spot indices move on
     * harvest/war/sentiment, options and futures age and settle at
     * expiry, proxy windows tick and tally (with accumulator
     * auto-open), bank confidence updates and crises resolve by
     * bailout or collapse. Runs on the one close runner.
     */
    private void waveCClose(List<Company> listed) {
        // Spot indices: war pressure is the share of listed
        // companies in debt or carrying missed/defaulted paper -
        // the realm stress the existing books actually record.
        MarketListing book = futuresBook(true);
        double avgSentiment = 0;
        int stressed = 0;
        for (Company co : listed) {
            MarketListing l = listings.get(co.id());
            if (l != null) {
                avgSentiment += l.sentiment();
                if (co.inDebt() || badPaperCount(l) > 0) {
                    stressed++;
                }
            }
        }
        avgSentiment = listed.isEmpty() ? 0 : avgSentiment / listed.size();
        double warPressure = listed.isEmpty() ? 0 : (double) stressed / listed.size();
        book.setFuturesCloses(book.futuresCloses() + 1);
        for (String c : List.of("wheat", "iron", "gold")) {
            double next = MarketWaveCMath.spotNext(c, commoditySpot(c), commodityBase(c),
                    avgSentiment, warPressure, book.futuresCloses(),
                    futureHarvestPeriodCloses(), futureMaxSpotMovePercent());
            book.spotPrices().put(c, next);
        }
        // Futures expiry cohorts.
        Map<String, List<MarketListing.FutureContract>> cohorts = new HashMap<>();
        for (MarketListing.FutureContract f : new ArrayList<>(book.futures())) {
            if (!f.live()) {
                continue;
            }
            f.setClosesElapsed(f.closesElapsed() + 1);
            if (f.closesElapsed() >= f.termDays()) {
                cohorts.computeIfAbsent(f.commodity(), k -> new ArrayList<>()).add(f);
            }
        }
        for (Map.Entry<String, List<MarketListing.FutureContract>> e : cohorts.entrySet()) {
            settleFutureCohort(book, e.getKey(), e.getValue());
        }
        syncSharedListing(book, true);
        // Options age/settle and proxy windows tick on listed names.
        for (Company co : listed) {
            MarketListing l = listings.get(co.id());
            if (l == null) {
                continue;
            }
            for (MarketListing.OptionContract o : new ArrayList<>(l.options())) {
                if (!o.live()) {
                    continue;
                }
                o.setClosesElapsed(o.closesElapsed() + 1);
                if (o.closesElapsed() >= o.termDays()) {
                    settleOption(co, l, o, "expiry at the close");
                }
            }
            if (l.proxyCooldownCloses() > 0 && l.proxyFight() == null) {
                l.setProxyCooldownCloses(l.proxyCooldownCloses() - 1);
            }
            if (l.proxyFight() != null) {
                l.proxyFight().setClosesLeft(l.proxyFight().closesLeft() - 1);
                if (l.proxyFight().closesLeft() <= 0) {
                    resolveProxyFight(co, l);
                }
            } else if (l.proxyCooldownCloses() <= 0) {
                maybeAutoOpenProxy(co, l);
            }
        }
        // Bank confidence / panic / crisis resolution over every bank.
        if (plugin.bank() != null) {
            for (Company co : new ArrayList<>(manager.companies().values())) {
                if (co.isBank()) {
                    bankCloseStep(co);
                }
            }
        }
    }

    /** An accumulator over threshold with no fight live opens one at the close. */
    private void maybeAutoOpenProxy(Company target, MarketListing l) {
        String controller = controllerKey(target);
        String ceoKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER, target.ceo()).key();
        MarketMath.Holder best = null;
        int bestShares = 0;
        for (Map.Entry<String, Integer> e : l.holdings().entrySet()) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h == null || h.type() == MarketMath.HolderType.CITIZEN
                    || h.type() == MarketMath.HolderType.FUND
                    || e.getKey().equals(selfKey(target))
                    || e.getKey().equals(controller) || e.getKey().equals(ceoKey)) {
                continue;
            }
            if (e.getValue() > bestShares
                    && MarketWaveCMath.proxyThresholdMet(e.getValue(), l.outstanding(),
                            proxyThresholdPercent())) {
                best = h;
                bestShares = e.getValue();
            }
        }
        if (best != null) {
            startProxyFight(best, target, null);
        }
    }

    /** One bank's close: confidence toward target, panic freeze, crisis resolution. */
    private void bankCloseStep(Company bankCo) {
        MarketListing l = bankRecord(bankCo);
        if (l.bankCollapsed()) {
            return;
        }
        double deposits = plugin.bank().totalDeposits(bankCo.id());
        double treasury = companyTreasuryBalance(bankCo);
        int bad = badPaperCount(l) + plugin.bank().creditorDefaults(bankCo.id());
        double target = MarketWaveCMath.confidenceTarget(treasury, deposits,
                l.listed() ? l.sentiment() : 0, bankCo.inDebt(), bankCo.bankFrozen(), bad);
        double confidence = MarketWaveCMath.confidenceNext(bankConfidenceOf(bankCo), target,
                bankConfidenceFallStep(), bankConfidenceRiseStep());
        l.setBankConfidence(confidence);
        boolean panic = MarketWaveCMath.panic(confidence, bankPanicThreshold())
                && deposits > 0;
        if (panic && l.crisisCloses() == 0) {
            bankCo.setBankFrozen(true);
            manager.announce(bankCo, "BANK RUN: confidence in " + bankCo.name() + " has fallen to "
                    + String.format(java.util.Locale.ROOT, "%.0f%%", confidence * 100.0)
                    + " - depositors are queueing withdrawals against "
                    + money2(deposits) + " of deposits and " + money2(treasury)
                    + " liquid. Liquidity crisis: a faction bailout within "
                    + bankCrisisGraceCloses() + " close(s), or collapse.");
            CompanyEvents.emit(plugin, "bank_run", bankCo, null,
                    "Bank run on " + bankCo.name());
            if (l.listed()) {
                applyMarketSentiment(bankCo.id(), -bondMissedSentimentHit(),
                        "Bank run on " + bankCo.name());
            }
        }
        if (panic || (l.crisisCloses() > 0 && deposits > treasury + 1e-9)) {
            l.setCrisisCloses(l.crisisCloses() + 1);
            if (l.crisisCloses() > bankCrisisGraceCloses()
                    && MarketWaveCMath.bailoutNeed(treasury, deposits) <= 0) {
                // Liquid enough to cover deposits: the run burns
                // out on its own - no bailout needed, no collapse.
                l.setCrisisCloses(0);
                if (plugin.bank().queuedWithdrawals(bankCo.id()) <= treasury + 1e-9) {
                    bankCo.setBankFrozen(false);
                }
                manager.announce(bankCo, "Bank run over: " + bankCo.name()
                        + " covered its deposits from liquid treasury - crisis resolved "
                        + "without a bailout.");
            } else if (l.crisisCloses() > bankCrisisGraceCloses()) {
                // Bailout road: guarantee faction, then HQ
                // jurisdiction, then owner faction - routed exact.
                UUID rescuer = bankCo.depositGuaranteeFaction();
                if (rescuer == null) {
                    FactionsHook.FactionInfo hq = manager.hqFaction(bankCo);
                    rescuer = hq == null ? bankCo.ownerFaction() : hq.id();
                }
                String err = rescuer == null ? "no faction stands behind the bank"
                        : bailoutBank(rescuer, bankCo);
                if (err != null) {
                    collapseBank(bankCo, "no bailout landed: " + err);
                }
            }
        } else if (l.crisisCloses() > 0) {
            l.setCrisisCloses(0);
            double queued = plugin.bank().queuedWithdrawals(bankCo.id());
            if (queued <= treasury + 1e-9) {
                bankCo.setBankFrozen(false);
            }
            manager.announce(bankCo, "Bank run over: confidence in " + bankCo.name()
                    + " recovered to "
                    + String.format(java.util.Locale.ROOT, "%.0f%%", confidence * 100.0)
                    + (bankCo.bankFrozen() ? "; freeze stands until the queue clears."
                            : "; freeze lifted."));
        }
        syncSharedListing(l, true);
    }

    /** Estate settlement for dead/departed citizens' wave C positions (close step 0b). */
    private void settleWaveCEstate() {
        Set<String> deadKeys = new HashSet<>();
        for (MarketListing book : listings.values()) {
            Set<String> keys = new HashSet<>();
            for (MarketListing.OptionContract o : book.options()) {
                keys.add(o.writerKey());
                keys.add(o.buyerKey());
            }
            for (MarketListing.FutureContract f : book.futures()) {
                keys.add(f.holderKey());
            }
            if (book.proxyFight() != null) {
                keys.addAll(book.proxyFight().votes().keySet());
            }
            for (String key : keys) {
                MarketMath.Holder h = MarketMath.Holder.parse(key);
                if (h != null && h.type() == MarketMath.HolderType.CITIZEN
                        && !npcs.citizenReceivable(h.id())) {
                    deadKeys.add(key);
                }
            }
        }
        for (String key : deadKeys) {
            MarketMath.Holder dead = MarketMath.Holder.parse(key);
            UUID heir = npcs.citizenHeir(dead.id());
            String heirKey = heir == null ? null
                    : new MarketMath.Holder(MarketMath.HolderType.CITIZEN, heir).key();
            for (Company co : listedCompanies()) {
                MarketListing l = listings.get(co.id());
                for (MarketListing.OptionContract o : new ArrayList<>(l.options())) {
                    if (key.equals(o.buyerKey()) || key.equals(o.writerKey())) {
                        if (heirKey != null) {
                            if (key.equals(o.buyerKey())) {
                                o.setBuyerKey(heirKey);
                            }
                            if (key.equals(o.writerKey())) {
                                o.setWriterKey(heirKey);
                            }
                        } else {
                            settleOption(co, l, o, "estate settlement, no heir");
                        }
                    }
                }
                if (l.proxyFight() != null) {
                    Boolean vote = l.proxyFight().votes().remove(key);
                    if (vote != null && heirKey != null) {
                        l.proxyFight().votes().put(heirKey, vote);
                    }
                }
            }
            MarketListing book = futuresBook(false);
            if (book != null) {
                for (MarketListing.FutureContract f : new ArrayList<>(book.futures())) {
                    if (key.equals(f.holderKey())) {
                        if (heirKey != null) {
                            f.setHolderKey(heirKey);
                        } else {
                            // No heir: margin returns to the largest
                            // constituent's HQ/endowment at settlement
                            // value - the contract leaves the pool.
                            book.futures().remove(f);
                            double pnl = MarketWaveCMath.futurePnl(f.longSide(), f.entrySpot(),
                                    commoditySpot(f.commodity()), futureUnitsPerContract(),
                                    f.contracts());
                            double value = MarketWaveCMath.futureValue(f.margin(), pnl);
                            // Only the margin actually escrowed can
                            // move; a paper gain with no counterparty
                            // payment yet is not minted for the estate.
                            double routed = Math.min(f.margin(), value);
                            String recipient = routeIndexFee(routed);
                            plugin.getLogger().info("[Futures] estate settlement: departed "
                                    + "citizen's " + f.commodity() + " margin "
                                    + money2(routed) + " routed to " + recipient + ".");
                        }
                    }
                }
            }
        }
    }

    // ----- SPEC 33 public API (NPCs reflective-optional, exact signatures) -----

    public String citizenBuyOption(UUID citizen, UUID company, boolean call, int contracts) {
        Company co = manager.byId(company);
        if (co == null) {
            return "No such company.";
        }
        return buyOption(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizen),
                co, call, contracts);
    }

    public String companyBuyOption(UUID company, UUID target, boolean call, int contracts) {
        Company co = manager.byId(target);
        if (co == null) {
            return "No such company.";
        }
        if (manager.byId(company) == null) {
            return "No such buying company.";
        }
        return buyOption(new MarketMath.Holder(MarketMath.HolderType.COMPANY, company),
                co, call, contracts);
    }

    public double citizenOptionValue(UUID citizen) {
        if (citizen == null) {
            return 0;
        }
        return optionValueOf(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizen), null);
    }

    public String citizenOpenFuture(UUID citizen, String commodity, boolean longSide,
                                    int contracts) {
        return openFuture(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizen),
                commodity, longSide, contracts);
    }

    public String companyOpenFuture(UUID company, String commodity, boolean longSide,
                                    int contracts) {
        if (manager.byId(company) == null) {
            return "No such company.";
        }
        return openFuture(new MarketMath.Holder(MarketMath.HolderType.COMPANY, company),
                commodity, longSide, contracts);
    }

    public double citizenFutureValue(UUID citizen) {
        if (citizen == null) {
            return 0;
        }
        return futureValueOf(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizen));
    }

    public String proxyLine(UUID company) {
        Company co = manager.byId(company);
        return co == null ? "No such company." : proxyLineFor(co);
    }

    public String citizenProxyVote(UUID citizen, UUID company, boolean support) {
        Company co = manager.byId(company);
        if (co == null) {
            return "No such company.";
        }
        return proxyVote(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizen),
                co, support);
    }

    public String bankRunLine(UUID company) {
        return bankRunLineFor(company);
    }

    public String citizenPanicWithdraw(UUID citizen) {
        if (citizen == null) {
            return "No such citizen.";
        }
        return panicWithdraw(Loan.PartyType.CITIZEN, citizen);
    }

    /** Per-company wave C readout: options, proxy, bank, futures spots. */
    public String marketWaveCLine(UUID company) {
        Company co = manager.byId(company);
        if (co == null) {
            return "No such company.";
        }
        MarketListing l = listings.get(co.id());
        int openOptions = 0;
        double escrow = 0;
        if (l != null) {
            for (MarketListing.OptionContract o : l.options()) {
                if (MarketListing.OptionContract.OPEN.equals(o.status())) {
                    openOptions++;
                    escrow += o.escrow();
                }
            }
        }
        int proxyFights = 0;
        int crisis = 0;
        for (MarketListing book : listings.values()) {
            if (book.proxyFight() != null) {
                proxyFights++;
            }
            if (book.crisisCloses() > 0) {
                crisis++;
            }
        }
        return MarketWaveCMath.waveCLine(openOptions, r2(escrow),
                "wheat " + money2(commoditySpot("wheat")) + ", iron "
                        + money2(commoditySpot("iron")) + ", gold "
                        + money2(commoditySpot("gold")),
                proxyFights, crisis)
                + " " + proxyLineFor(co) + " " + bankRunLineFor(co.id());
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
