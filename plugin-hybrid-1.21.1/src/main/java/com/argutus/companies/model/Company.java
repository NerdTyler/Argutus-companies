package com.argutus.companies.model;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Mutable company state. Persistence lives in CompanyStore; rules live in
 * CompanyManager and the pure logic classes. Mirrors the shape of
 * ArgutusFactions' Faction model.
 */
public final class Company {

    private final UUID id;
    private String name;
    private UUID ceo;
    private final Set<UUID> board = new HashSet<>();
    /** employee uuid -> joinedAt epoch ms. CEO and board are NOT in this map. */
    private final Map<UUID, Long> employees = new HashMap<>();
    private double treasury;
    private String industry; // ArgutusCore job id, or null
    private long industryChangedAt;
    private final long createdAt;

    // Land: chunk keys "world:x:z" (same format as ArgutusFactions).
    private final Set<String> claims = new HashSet<>();
    /** chunk key -> landlord faction id (absent = wilderness claim). */
    private final Map<String, UUID> claimLandlords = new HashMap<>();
    /** chunk key -> epoch ms when the claim lapses (eviction grace running). */
    private final Map<String, Long> evictionDeadlines = new HashMap<>();
    private String hqKey;
    private boolean hasHome;
    private String homeWorld;
    private double homeX, homeY, homeZ;
    private float homeYaw, homePitch;

    // Government layer: statuses granted by factions.
    /** Faction ids that granted this company tenancy permission. */
    private final Set<UUID> tenancyGrants = new HashSet<>();
    /** Faction ids that granted this company a charter. */
    private final Set<UUID> charters = new HashSet<>();
    /** SPEC 30 (1.3.28): charter-history terms per chartering faction
     *  (rent, renewal, violation, tax farm). Additive: a pre-SPEC-30
     *  charter has no entry until the manager migrates it. */
    private final Map<UUID, CharterTerms> charterTerms = new HashMap<>();
    private UUID monopolyFaction;
    private String monopolyIndustry;
    private long monopolyExpiresAt;
    private UUID blessedBy;      // Theocracy blessing (faction id)
    private UUID vassalOf;       // Feudal lord (faction id)
    private long certifiedUntil; // Technocracy certification expiry
    private boolean expansionFrozen; // failed Technocracy audit
    private long lastAuditAt;
    private boolean tradeSuspended;  // Theocracy declared the industry unholy here
    private UUID suspendedBy;

    // Money trouble.
    private double wage; // per-member payday wage set by the CEO
    private long lastPaydayAt;
    private boolean unpaidWages;
    private double debt;
    private long debtSince;
    /** SPEC 26 (route all sinks): additive endowment/public-works fund.
     *  Charges with no jurisdiction recipient (wilderness land, spread or
     *  espionage against a company with no HQ faction) land here instead
     *  of vanishing. Separate from the spendable treasury, so the cost
     *  stays real; swept to the CEO on dissolution. Absent on old saves = 0. */
    private double endowmentFund;
    /** SPEC 26: who the section 8 debt is owed TO, key -> amount.
     *  Keys: "faction:<uuid>" (landlord/HQ faction), "company:<uuid>"
     *  (lender bank), "player:<uuid>", "endowment" (wilderness slice).
     *  Debt repayment/buyout pays these creditors; absent on old saves
     *  = empty (legacy debt pays HQ jurisdiction/endowment). */
    private final Map<String, Double> debtCreditors = new HashMap<>();

    // Pushout vote.
    private UUID pushoutCandidate;
    private final Set<UUID> pushoutVotes = new HashSet<>();
    private long pushoutEndsAt;
    private long lastPushoutAt;

    // Strike.
    private boolean striking;
    private final Set<UUID> strikeVotes = new HashSet<>();
    private final Set<UUID> strikers = new HashSet<>();
    private long strikeEndsAt;

    /** uuid -> epoch ms until which they may not rejoin (fired strikers). */
    private final Map<UUID, Long> rejoinCooldowns = new HashMap<>();

    // SPEC 28 (company-founded factions): additive charter state.
    /** Town label of the sovereign faction this company chartered, or null. */
    private String charteredFaction;
    /** True only when the company dissolved INTO its chartered faction:
     *  the SPEC 27 town-dissolution notice is then suppressed (the town
     *  is a capital now, not a company town going independent). */
    private boolean dissolvedIntoFaction;

    // Takeover bookkeeping.
    private UUID parentCompany;
    private UUID ownerFaction;

    // Banking (SPEC section 18): only meaningful when industry == "banking".
    private double bankDepositRate;      // per-day deposit rate the bank pays (may be zero)
    private boolean bankFrozen;          // liquidity freeze (bank run, section 18.7)
    private boolean microloansEnabled = true; // player banks may switch citizen microloans off (18.11)
    private boolean npcBank;             // NPC director bank: auto-LEND step (18.11)
    private UUID depositGuaranteeFaction; // R8 opt-in charter guarantee (faction id), or null

    // Shared HQ storage, Base64 Bukkit-serialized inventory contents.
    private String storageData;

    // Cross-server spine (SPEC section 20.3.1): stamps carried by the
    // SHARED record only. Inert when cross-server.enabled is false -
    // the per-server companies.yml book neither reads nor writes them
    // (CompanyStore's shape is unchanged); RecordCodec carries them.
    private long revision;
    private String writer;
    private String ownerServer;
    private String foundingServer;
    private UUID homeFaction;
    /** server-id -> physical summary (claim count + holds-the-HQ). Index only (20.3.1). */
    private final Map<String, HoldingsSummary> holdingsIndex = new HashMap<>();

    /** One server's physical summary inside the shared holdings index. */
    public record HoldingsSummary(int claims, boolean hq) {
    }

    public Company(UUID id, String name, UUID ceo, long createdAt) {
        this.id = id;
        this.name = name;
        this.ceo = ceo;
        this.createdAt = createdAt;
    }

    public UUID id() { return id; }
    public String name() { return name; }
    public UUID ceo() { return ceo; }
    public void setCeo(UUID ceo) { this.ceo = ceo; }
    public Set<UUID> board() { return board; }
    public Map<UUID, Long> employees() { return employees; }
    public long createdAt() { return createdAt; }

    public Role roleOf(UUID player) {
        if (player == null) {
            return null;
        }
        if (player.equals(ceo)) {
            return Role.CEO;
        }
        if (board.contains(player)) {
            return Role.BOARD;
        }
        if (employees.containsKey(player)) {
            return Role.EMPLOYEE;
        }
        return null;
    }

    public boolean isMember(UUID player) {
        return roleOf(player) != null;
    }

    /** All members: CEO + board + employees. */
    public Set<UUID> allMembers() {
        Set<UUID> all = new HashSet<>(employees.keySet());
        all.addAll(board);
        all.add(ceo);
        return all;
    }

    public int memberCount() {
        return allMembers().size();
    }

    // Treasury (TreasuryLedger semantics, as in ArgutusFactions).
    public double treasury() { return treasury; }
    public void setTreasury(double v) { this.treasury = Math.max(0, v); }
    public boolean treasuryDeposit(double amount) {
        if (amount <= 0) {
            return false;
        }
        treasury += amount;
        return true;
    }
    public boolean treasuryWithdraw(double amount) {
        if (amount <= 0 || treasury < amount) {
            return false;
        }
        treasury -= amount;
        return true;
    }
    public boolean treasuryCanAfford(double amount) {
        return treasury >= amount;
    }

    public String industry() { return industry; }
    public void setIndustry(String industry) { this.industry = industry; }
    public long industryChangedAt() { return industryChangedAt; }
    public void setIndustryChangedAt(long v) { this.industryChangedAt = v; }

    public Set<String> claims() { return claims; }
    public Map<String, UUID> claimLandlords() { return claimLandlords; }
    public Map<String, Long> evictionDeadlines() { return evictionDeadlines; }
    public String hqKey() { return hqKey; }

    /**
     * §71 seam (1.3.14): the HQ claim key under the name the NPCs
     * hook resolves — NPCs' CompaniesHook.CompanyInfo gains this
     * field so NPCs can resolve claim → town/government through
     * Factions (the §71.3 home-town reading). Null when the company
     * has no HQ claim (homeless for §71: voluntary rows only).
     */
    public String hqClaimKey() { return hqKey; }
    public void setHqKey(String hqKey) { this.hqKey = hqKey; }

    public boolean hasHome() { return hasHome; }
    public String homeWorld() { return homeWorld; }
    public double homeX() { return homeX; }
    public double homeY() { return homeY; }
    public double homeZ() { return homeZ; }
    public float homeYaw() { return homeYaw; }
    public float homePitch() { return homePitch; }
    public void setHome(String world, double x, double y, double z, float yaw, float pitch) {
        this.hasHome = true;
        this.homeWorld = world;
        this.homeX = x;
        this.homeY = y;
        this.homeZ = z;
        this.homeYaw = yaw;
        this.homePitch = pitch;
    }
    public void clearHome() { this.hasHome = false; }

    public Set<UUID> tenancyGrants() { return tenancyGrants; }
    public Set<UUID> charters() { return charters; }
    public Map<UUID, CharterTerms> charterTerms() { return charterTerms; }
    public UUID monopolyFaction() { return monopolyFaction; }
    public String monopolyIndustry() { return monopolyIndustry; }
    public long monopolyExpiresAt() { return monopolyExpiresAt; }
    public void setMonopoly(UUID faction, String industry, long expiresAt) {
        this.monopolyFaction = faction;
        this.monopolyIndustry = industry;
        this.monopolyExpiresAt = expiresAt;
    }
    public void clearMonopoly() {
        this.monopolyFaction = null;
        this.monopolyIndustry = null;
        this.monopolyExpiresAt = 0;
    }
    public UUID blessedBy() { return blessedBy; }
    public void setBlessedBy(UUID f) { this.blessedBy = f; }
    public UUID vassalOf() { return vassalOf; }
    public void setVassalOf(UUID f) { this.vassalOf = f; }
    public long certifiedUntil() { return certifiedUntil; }
    public void setCertifiedUntil(long v) { this.certifiedUntil = v; }
    public boolean certified(long now) { return certifiedUntil > now; }
    public boolean expansionFrozen() { return expansionFrozen; }
    public void setExpansionFrozen(boolean v) { this.expansionFrozen = v; }
    public long lastAuditAt() { return lastAuditAt; }
    public void setLastAuditAt(long v) { this.lastAuditAt = v; }
    public boolean tradeSuspended() { return tradeSuspended; }
    public void setTradeSuspended(boolean v) { this.tradeSuspended = v; }
    public UUID suspendedBy() { return suspendedBy; }
    public void setSuspendedBy(UUID f) { this.suspendedBy = f; }

    public double wage() { return wage; }
    public void setWage(double wage) { this.wage = Math.max(0, wage); }
    public long lastPaydayAt() { return lastPaydayAt; }
    public void setLastPaydayAt(long v) { this.lastPaydayAt = v; }
    public boolean unpaidWages() { return unpaidWages; }
    public void setUnpaidWages(boolean v) { this.unpaidWages = v; }
    public double debt() { return debt; }
    public void setDebt(double debt) { this.debt = Math.max(0, debt); }
    public long debtSince() { return debtSince; }
    public void setDebtSince(long v) { this.debtSince = v; }
    public boolean inDebt() { return debt > 0; }
    public double endowmentFund() { return endowmentFund; }
    public void setEndowmentFund(double v) { this.endowmentFund = Math.max(0, v); }
    public void creditEndowment(double amount) { if (amount > 0) endowmentFund += amount; }
    public Map<String, Double> debtCreditors() { return debtCreditors; }

    public UUID pushoutCandidate() { return pushoutCandidate; }
    public void setPushoutCandidate(UUID c) { this.pushoutCandidate = c; }
    public Set<UUID> pushoutVotes() { return pushoutVotes; }
    public long pushoutEndsAt() { return pushoutEndsAt; }
    public void setPushoutEndsAt(long v) { this.pushoutEndsAt = v; }
    public long lastPushoutAt() { return lastPushoutAt; }
    public void setLastPushoutAt(long v) { this.lastPushoutAt = v; }
    public boolean pushoutActive() { return pushoutCandidate != null; }

    public boolean striking() { return striking; }
    public void setStriking(boolean v) { this.striking = v; }
    public Set<UUID> strikeVotes() { return strikeVotes; }
    public Set<UUID> strikers() { return strikers; }
    public long strikeEndsAt() { return strikeEndsAt; }
    public void setStrikeEndsAt(long v) { this.strikeEndsAt = v; }

    public Map<UUID, Long> rejoinCooldowns() { return rejoinCooldowns; }

    public String charteredFaction() { return charteredFaction; }
    public void setCharteredFaction(String v) { this.charteredFaction = v; }
    public boolean dissolvedIntoFaction() { return dissolvedIntoFaction; }
    public void setDissolvedIntoFaction(boolean v) { this.dissolvedIntoFaction = v; }

    public UUID parentCompany() { return parentCompany; }
    public void setParentCompany(UUID c) { this.parentCompany = c; }
    public UUID ownerFaction() { return ownerFaction; }
    public void setOwnerFaction(UUID f) { this.ownerFaction = f; }

    public boolean isBank() { return "banking".equalsIgnoreCase(industry == null ? "" : industry); }
    public double bankDepositRate() { return bankDepositRate; }
    public void setBankDepositRate(double v) { this.bankDepositRate = Math.max(0, v); }
    public boolean bankFrozen() { return bankFrozen; }
    public void setBankFrozen(boolean v) { this.bankFrozen = v; }
    public boolean microloansEnabled() { return microloansEnabled; }
    public void setMicroloansEnabled(boolean v) { this.microloansEnabled = v; }
    public boolean npcBank() { return npcBank; }
    public void setNpcBank(boolean v) { this.npcBank = v; }
    public UUID depositGuaranteeFaction() { return depositGuaranteeFaction; }
    public void setDepositGuaranteeFaction(UUID f) { this.depositGuaranteeFaction = f; }

    public String storageData() { return storageData; }
    public void setStorageData(String s) { this.storageData = s; }

    /**
     * Section 20 refresh (1.3.16 fix wave): copy the ENTITY slice of
     * {@code src} (a company freshly decoded from the shared record)
     * into this live object, preserving object identity for every
     * holder of this reference. The local physical slice - claims,
     * claim landlords, eviction deadlines, the HQ key, the home
     * point and HQ storage - is NOT touched: those facts live on
     * this server only (J6) and the decoded record carries none.
     */
    public void absorbEntityFrom(Company src) {
        if (src == null || src == this) {
            return;
        }
        this.ceo = src.ceo;
        this.board.clear();
        this.board.addAll(src.board);
        this.employees.clear();
        this.employees.putAll(src.employees);
        this.treasury = src.treasury;
        this.industry = src.industry;
        this.industryChangedAt = src.industryChangedAt;
        this.tenancyGrants.clear();
        this.tenancyGrants.addAll(src.tenancyGrants);
        this.charters.clear();
        this.charters.addAll(src.charters);
        this.charterTerms.clear();
        src.charterTerms.forEach((k, v) -> this.charterTerms.put(k, v.copy()));
        this.monopolyFaction = src.monopolyFaction;
        this.monopolyIndustry = src.monopolyIndustry;
        this.monopolyExpiresAt = src.monopolyExpiresAt;
        this.blessedBy = src.blessedBy;
        this.vassalOf = src.vassalOf;
        this.certifiedUntil = src.certifiedUntil;
        this.expansionFrozen = src.expansionFrozen;
        this.lastAuditAt = src.lastAuditAt;
        this.tradeSuspended = src.tradeSuspended;
        this.suspendedBy = src.suspendedBy;
        this.wage = src.wage;
        this.lastPaydayAt = src.lastPaydayAt;
        this.unpaidWages = src.unpaidWages;
        this.debt = src.debt;
        this.debtSince = src.debtSince;
        this.endowmentFund = src.endowmentFund;
        this.debtCreditors.clear();
        this.debtCreditors.putAll(src.debtCreditors);
        this.pushoutCandidate = src.pushoutCandidate;
        this.pushoutVotes.clear();
        this.pushoutVotes.addAll(src.pushoutVotes);
        this.pushoutEndsAt = src.pushoutEndsAt;
        this.lastPushoutAt = src.lastPushoutAt;
        this.striking = src.striking;
        this.strikeVotes.clear();
        this.strikeVotes.addAll(src.strikeVotes);
        this.strikers.clear();
        this.strikers.addAll(src.strikers);
        this.strikeEndsAt = src.strikeEndsAt;
        this.rejoinCooldowns.clear();
        this.rejoinCooldowns.putAll(src.rejoinCooldowns);
        this.charteredFaction = src.charteredFaction;
        this.dissolvedIntoFaction = src.dissolvedIntoFaction;
        this.parentCompany = src.parentCompany;
        this.ownerFaction = src.ownerFaction;
        this.bankDepositRate = src.bankDepositRate;
        this.bankFrozen = src.bankFrozen;
        this.microloansEnabled = src.microloansEnabled;
        this.npcBank = src.npcBank;
        this.depositGuaranteeFaction = src.depositGuaranteeFaction;
        this.revision = src.revision;
        this.writer = src.writer;
        this.ownerServer = src.ownerServer;
        this.foundingServer = src.foundingServer;
        this.homeFaction = src.homeFaction;
        this.holdingsIndex.clear();
        this.holdingsIndex.putAll(src.holdingsIndex);
    }

    // ---------- cross-server spine stamps (section 20.3.1) ----------

    public long revision() { return revision; }
    public void setRevision(long v) { this.revision = Math.max(0, v); }
    public String writer() { return writer; }
    public void setWriter(String w) { this.writer = w; }
    public String ownerServer() { return ownerServer; }
    public void setOwnerServer(String s) { this.ownerServer = s; }
    public String foundingServer() { return foundingServer; }
    public void setFoundingServer(String s) { this.foundingServer = s; }
    public UUID homeFaction() { return homeFaction; }
    public void setHomeFaction(UUID f) { this.homeFaction = f; }
    public Map<String, HoldingsSummary> holdingsIndex() { return holdingsIndex; }
}
