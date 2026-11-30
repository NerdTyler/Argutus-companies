package com.argutus.companies;

import com.argutus.companies.hook.CompanyEvents;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.logic.MarketMath;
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
 * move buyer cash into the company treasury (spread destroyed),
 * sells move treasury cash to the seller (spread destroyed),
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

    public void load() {
        listings.clear();
        for (MarketListing l : store.loadAll()) {
            listings.put(l.companyId(), l);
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
        }
    }

    /** A commonly-controlled inflow that must never count as earnings (19.5). */
    public void noteRelatedPartyInflow(UUID companyId, double amount) {
        MarketListing l = listings.get(companyId);
        if (l != null && l.listed() && amount > 0) {
            l.addRelatedParty(amount);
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
        record(co).setNpcTrader(on);
        save();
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
                Company co = manager.byId(h.id());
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
                Company co = manager.byId(h.id());
                if (co != null) {
                    co.treasuryDeposit(amount);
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
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO lists the company.";
        }
        MarketListing l = listings.get(co.id());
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
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO delists the company.";
        }
        MarketListing l = listings.get(co.id());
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
        MarketListing l = listings.get(companyId);
        return l != null && l.listed();
    }

    /** The published close price of a listed company, 0 when unlisted/unknown. */
    public double marketPrice(UUID companyId) {
        MarketListing l = listings.get(companyId);
        return l == null || !l.listed() ? 0 : l.lastPrice();
    }

    public List<UUID> listedCompanyIds() {
        List<UUID> out = new ArrayList<>();
        for (Company co : listedCompanies()) {
            out.add(co.id());
        }
        return out;
    }

    public int citizenShares(UUID citizenId, UUID companyId) {
        MarketListing l = listings.get(companyId);
        if (l == null) {
            return 0;
        }
        return l.sharesOf(new MarketMath.Holder(MarketMath.HolderType.CITIZEN, citizenId).key());
    }

    /**
     * A citizen buys through the SAME core trade path as every holder
     * (19.15): same close price, same spread burned, same daily cap.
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
        return MarketMath.cappedPrice(formula, fundamental, cfg);
    }

    // ---------- trading (19.6) ----------

    public record TradeResult(String error, int filled, double value, double spreadBurned, double moved) {
        static TradeResult fail(String error) {
            return new TradeResult(error, 0, 0, 0, 0);
        }

        static TradeResult ok(int filled, double value, double spreadBurned, double moved) {
            return new TradeResult(null, filled, value, spreadBurned, moved);
        }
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

    private TradeResult coreBuy(MarketMath.Holder buyer, Company target, int shares, boolean machine) {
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
        if (shares > l.poolShares()) {
            return TradeResult.fail("Only " + l.poolShares() + " unissued shares remain in the pool.");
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
        // Value enters the treasury; the spread is destroyed (paid to no one).
        target.treasuryDeposit(q.value());
        noteCapitalFlow(target.id(), q.value());
        if (buyer.type() == MarketMath.HolderType.COMPANY) {
            // Investing is not an operating expense. For a buyback (buyer ==
            // target) both legs land on the same listing and net to the burn.
            noteCapitalFlow(buyer.id(), -q.totalCost());
        }
        l.addShares(buyer.key(), shares);
        l.tradedToday().merge(buyer.key(), shares, Integer::sum);
        save();
        manager.save(); // audit LOW-8: the draw/value legs moved Vault money and company treasuries (companies.yml ledgers)
        return TradeResult.ok(shares, q.value(), q.spreadBurned(), q.totalCost());
    }

    private TradeResult coreSell(MarketMath.Holder seller, Company target, int shares) {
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
        int fill = MarketMath.redemptionFill(price, shares, target.treasury(), cfg);
        if (fill <= 0) {
            return TradeResult.fail(target.name() + "'s treasury cannot redeem shares right now "
                    + "(redemption floor " + CompanyManager.money(cfg.redemptionFloor()) + ").");
        }
        MarketMath.SellQuote q = MarketMath.sellQuote(price, fill, cfg);
        if (!target.treasuryWithdraw(q.value())) {
            return TradeResult.fail(target.name() + "'s treasury could not cover the redemption.");
        }
        // The treasury pays out the full value; the seller receives value
        // minus the spread, and the spread is destroyed (19.6).
        pay(seller, q.sellerReceives());
        // Share-sale proceeds are garnishable investment income
        // (18.6, realism directive 2026-11-27): the court's share is
        // drawn the moment the proceeds land.
        garnishPlayerLanding(seller, q.sellerReceives());
        noteCapitalFlow(target.id(), -q.value());
        if (seller.type() == MarketMath.HolderType.COMPANY) {
            // Divesting is not operating revenue. For a self-redemption both
            // legs land on the same listing and net to the burn.
            noteCapitalFlow(seller.id(), q.sellerReceives());
        }
        l.addShares(seller.key(), -fill);
        l.tradedToday().merge(seller.key(), fill, Integer::sum);
        save();
        manager.save(); // audit LOW-8: the proceeds leg moved Vault money / a company treasury (companies.yml ledger)
        return TradeResult.ok(fill, q.value(), q.spreadBurned(), q.sellerReceives());
    }

    // ---------- control & board (19.8) ----------

    public String claimBoardSeat(Player actor, MarketMath.Holder holder, Company target, Player nominee) {
        String auth = authorizeHolder(actor, holder);
        if (auth != null) {
            return auth;
        }
        MarketListing l = listings.get(target.id());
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
        MarketListing l = listings.get(target.id());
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
        MarketListing l = listings.get(loan.borrowerId());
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
        if (loan == null) {
            return;
        }
        MarketListing l = listings.get(loan.borrowerId());
        if (l == null) {
            return;
        }
        if (!l.releaseEscrowToSources(loan.id()).isEmpty()) {
            save();
        }
    }

    /** Court-ordered execution: the escrow pool TRANSFERS to the creditor in this registry (19.8). */
    public int transferEscrowToCreditor(Loan loan) {
        if (loan == null) {
            return 0;
        }
        MarketListing l = listings.get(loan.borrowerId());
        if (l == null) {
            return 0;
        }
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
        if (listings.remove(co.id()) != null) {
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
            store.setLastCloseDate(today);
            runClose();
            save();
            manager.save();
        }
    }

    public void runClose() {
        MarketMath.Config cfg = cfg();
        int window = cfg.earningsWindowDays();
        // 1.3.13 (quality pass): the listed set is computed ONCE for the
        // whole close. Each step below used to call listedCompanies()
        // afresh — a full scan of every company plus a name sort per
        // step (4x per close). No step changes a company's listed
        // status (estate settlement moves shares, closes/dividends/
        // repricing mutate listing FIELDS only), so every step would
        // have iterated the identical list.
        List<Company> listed = listedCompanies();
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
            l.setLastPrice(MarketMath.cappedPrice(formula, fundamental, cfg));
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
        double paid = 0;
        for (Map.Entry<String, Double> e : split.entrySet()) {
            MarketMath.Holder h = MarketMath.Holder.parse(e.getKey());
            if (h == null || e.getValue() <= 0) {
                continue;
            }
            if (h.type() == MarketMath.HolderType.CITIZEN) {
                // Deposit-FIRST: the purse seam refuses the dead and the
                // departed, and a refused dividend must stay in the
                // treasury, never burn (19.15). The withdraw that follows
                // cannot fail - the pool was clamped against this treasury
                // and the split sums to at most the pool.
                if (citizenRailAvailable() && npcs.citizenPurseDeposit(h.id(), e.getValue())
                        && co.treasuryWithdraw(e.getValue())) {
                    paid += e.getValue();
                }
                continue;
            }
            if (co.treasuryWithdraw(e.getValue())) {
                pay(h, e.getValue());
                // Dividends are garnishable investment income (18.6,
                // realism directive 2026-11-27): the court's share is
                // drawn the moment the dividend lands.
                garnishPlayerLanding(h, e.getValue());
                // No capital note for the receiver: dividend income IS
                // operating for a holding company (19.7), so it flows into
                // the receiver's next operating result un-noted.
                paid += e.getValue();
            }
        }
        if (paid > 0) {
            // A distribution is a capital flow for the payer, never an operating loss (19.5/19.7).
            l.addCapitalFlow(-paid);
            manager.announce(co, "Dividend paid: " + CompanyManager.money(paid) + " across "
                    + split.size() + " holder(s) from measured profits.");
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
            int want = Math.min(room, Math.min(capLeft, l.poolShares()));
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
