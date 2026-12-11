package com.argutus.companies;

import com.argutus.companies.hook.CompanyEvents;
import com.argutus.companies.hook.CoreHook;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.logic.ClimateTable;
import com.argutus.companies.logic.ContractMath;
import com.argutus.companies.logic.DonationMath;
import com.argutus.companies.logic.EspionageMath;
import com.argutus.companies.logic.Industries;
import com.argutus.companies.logic.TierMath;
import com.argutus.companies.logic.UpkeepMath;
import com.argutus.companies.logic.VoteMath;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import com.argutus.companies.model.Role;
import com.argutus.companies.store.CompanyStore;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;
import org.yaml.snakeyaml.external.biz.base64Coder.Base64Coder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * All company rules and state transitions (SPEC sections 1-13).
 * Pure arithmetic lives in the logic package; this class owns Bukkit,
 * Vault, persistence and cross-plugin effects.
 */
public final class CompanyManager {

    public static final class Invite {
        public final UUID companyId;
        public final long expires;

        public Invite(UUID companyId, long expires) {
            this.companyId = companyId;
            this.expires = expires;
        }
    }

    /** In-flight collectivization vote (in-memory; a restart drops it). */
    public static final class CollectivizeVote {
        public final UUID factionId;
        public final Set<UUID> votes = new HashSet<>();
        public final long endsAt;

        public CollectivizeVote(UUID factionId, long endsAt) {
            this.factionId = factionId;
            this.endsAt = endsAt;
        }
    }

    private final ArgutusCompanies plugin;
    private final CompanyStore store;
    private final ClimateTable climate;
    private final com.argutus.companies.logic.HqLawTable hqLaw;
    private Economy economy;
    private FactionsHook factions;
    private CoreHook core;
    private NpcsHook npcs;
    private BankManager bank;
    // Cross-server spine (SPEC section 20): null store = disabled (the
    // pre-migration posture, bit-for-bit the old per-server books).
    private com.argutus.companies.store.SharedRecordStore shared;
    private boolean sharedDegraded;
    // The 1.3.16 fix-wave write-through engine (20.4 rule 3): every
    // act's save() publishes entity changes to the shared book as a
    // three-way merge against the fresh record - never a blind
    // overwrite from this server's cache (audit L1/L2).
    private com.argutus.companies.store.SharedBookSync bookSync;
    /** Structural intents already warned about as aged (log once, S11). */
    private final Set<UUID> warnedAgedIntents = new HashSet<>();

    private final Map<UUID, Company> companies = new HashMap<>();
    private final Map<UUID, UUID> membership = new HashMap<>(); // player -> company id
    private final Map<UUID, Contract> contracts = new HashMap<>();
    /**
     * Section 22 (1.3.19): the shared-board bookkeeping. Baselines
     * are the shard field-maps this server last wrote or absorbed,
     * per contract - the dirty check that lets save() publish only
     * real changes, and the peer-truth comparison when a publish is
     * refused. publishedBoardIds is the set of contract ids this
     * server's in-memory board held at the last publish: an id that
     * vanishes from the map was removed by the NPCs Director undo
     * (its hook deletes from the map and calls save), which the
     * publish leg translates into a shard delete - gated on the
     * fresh record still being OPEN.
     */
    private final Map<UUID, Map<String, String>> contractBaselines = new HashMap<>();
    private final Set<UUID> publishedBoardIds = new HashSet<>();
    private final Map<UUID, Invite> invites = new HashMap<>();
    private final Map<UUID, Long> homeCooldowns = new HashMap<>();
    private final Map<UUID, CollectivizeVote> collectivizeVotes = new HashMap<>();
    private final Map<UUID, Inventory> openStorages = new HashMap<>(); // company id -> live inventory
    private final Random random = new Random();

    public CompanyManager(ArgutusCompanies plugin, CompanyStore store) {
        this.plugin = plugin;
        this.store = store;
        this.climate = new ClimateTable(plugin.getConfig());
        this.hqLaw = new com.argutus.companies.logic.HqLawTable(plugin.getConfig());
    }

    public void setEconomy(Economy economy) { this.economy = economy; }
    public void setFactionsHook(FactionsHook factions) { this.factions = factions; }
    public void setCoreHook(CoreHook core) { this.core = core; }
    public void setNpcsHook(NpcsHook npcs) { this.npcs = npcs; }
    public void setBank(BankManager bank) { this.bank = bank; }

    // ---------- cross-server spine (SPEC section 20) ----------

    public void setSharedStore(com.argutus.companies.store.SharedRecordStore shared, boolean degraded) {
        this.shared = shared;
        this.sharedDegraded = degraded;
        if (shared == null) {
            this.bookSync = null;
        } else if (this.bookSync == null || this.bookSync.store() != shared) {
            // A fresh sync engine per STORE - the degraded-flag flip
            // on recovery re-calls this with the same store and must
            // keep the baselines the merges are computed against.
            this.bookSync = new com.argutus.companies.store.SharedBookSync(shared, plugin.getLogger());
        }
    }

    /**
     * Degraded recovery convergence (20.10): while degraded, every
     * shared act refused, so the local copies are a stale READ VIEW
     * and nothing legitimate is lost by converging them wholesale on
     * the book the moment the mount returns - absorb the fresh
     * records and re-prime the baselines before normal operation
     * (and the first post-recovery save) resumes.
     */
    public void resyncAfterRecovery() {
        if (shared == null || bookSync == null) {
            return;
        }
        for (Company co : new ArrayList<>(companies.values())) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id());
            if (snap == null) {
                continue;
            }
            try {
                co.absorbEntityFrom(
                        com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields()));
                bookSync.primeCompany(co.id(), snap.fields());
            } catch (IllegalArgumentException ignored) {
            }
        }
        membership.clear();
        for (Company co : companies.values()) {
            for (UUID member : co.allMembers()) {
                membership.put(member, co.id());
            }
        }
        // Section 22: the contract board converges the same way -
        // the local file's entries install (a degraded first boot
        // may never have migrated), map-held records publish, and
        // the board refreshes from the shards before any act runs.
        migrateLocalContracts();
        publishContracts();
        refreshContracts();
    }

    public com.argutus.companies.store.SharedRecordStore shared() { return shared; }
    public com.argutus.companies.store.SharedBookSync bookSync() { return bookSync; }
    public boolean crossServerEnabled() { return shared != null; }
    public boolean crossServerDegraded() { return shared != null && (sharedDegraded || !shared.available()); }

    /** J12: in degraded mode shared actions refuse - never a local fallback book. */
    public String sharedRefusalOrNull() {
        return crossServerDegraded() ? com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL : null;
    }

    /**
     * Publish one company's entity state to the shared book (20.4
     * rule 3, L1): a three-way merge against the fresh record under
     * the store's lock + revision gate, via SharedBookSync. The
     * holdings index entry for THIS server is first refreshed from
     * the local physical slice, so claim/unclaim/HQ acts update the
     * shared index transactionally with the act itself (20.3.1, L5).
     * Never creates a missing record unless asked (founding and the
     * close's catch-up pass true): a peer-dissolved company must not
     * be resurrected by a stale local save (L7).
     */
    public boolean syncSharedCompany(Company co) {
        return syncSharedCompany(co, false);
    }

    public boolean syncSharedCompany(Company co, boolean createIfAbsent) {
        if (shared == null || bookSync == null || co == null) {
            return false;
        }
        co.holdingsIndex().put(shared.serverId(),
                new Company.HoldingsSummary(co.claims().size(), co.hqKey() != null));
        boolean ok = bookSync.syncCompany(co.id(),
                com.argutus.companies.logic.RecordCodec.encodeCompany(co), createIfAbsent);
        if (ok) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id());
            if (snap != null) {
                co.setRevision(snap.revision());
                co.setWriter(snap.writer());
            }
        }
        return ok;
    }

    /**
     * Refresh the live local copy of a company from the shared book
     * before an act JUDGES it (spine rule 1): membership, treasury
     * and standing are read from the fresh record, so an act on this
     * server sees the peer's writes from seconds ago, not from boot
     * (L1). Safe at act entry: every act ends in save(), so the local
     * copy carries no unsynced changes when the next act begins.
     */
    public void refreshCompany(Company co) {
        if (shared == null || co == null || crossServerDegraded()) {
            return;
        }
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id());
        if (snap == null) {
            return;
        }
        try {
            // N2: never absorb over unsynced local changes - after a
            // double revision conflict the local copy carries state
            // the book has not seen, and the next save() must publish
            // it first. Mirrors MarketManager.refreshListing's guard.
            if (bookSync.companyDirty(co.id(),
                    com.argutus.companies.logic.RecordCodec.encodeCompany(co))) {
                return;
            }
            Company fresh = com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields());
            Set<UUID> before = co.allMembers();
            co.absorbEntityFrom(fresh);
            for (UUID member : before) {
                if (!co.isMember(member)) {
                    membership.remove(member, co.id());
                }
            }
            for (UUID member : co.allMembers()) {
                membership.put(member, co.id());
            }
            bookSync.primeCompany(co.id(), snap.fields());
        } catch (IllegalArgumentException ignored) {
        }
    }

    /** True when this server runs the company's owner cycles (20.7, J15). */
    public boolean ownsCycle(Company co) {
        if (shared == null || co == null) {
            return true;
        }
        return com.argutus.companies.logic.CrossServerMath.ownerRunsCycle(
                co.ownerServer(), co.foundingServer(), shared.serverId());
    }

    /**
     * Load a company FRESH from the shared book (spine rule 1: reads
     * that judge money, membership or standing never trust a cached
     * copy). Returns the local copy when cross-server is disabled or
     * no shared record exists yet.
     */
    public Company freshCompany(UUID companyId) {
        if (shared == null || companyId == null) {
            return byId(companyId);
        }
        var snap = shared.readFresh(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, companyId);
        if (snap == null) {
            return byId(companyId);
        }
        try {
            Company fresh = com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields());
            Company local = byId(companyId);
            if (local != null) {
                // Physical facts live only in the local slice: re-attach.
                fresh.claims().addAll(local.claims());
                fresh.claimLandlords().putAll(local.claimLandlords());
                fresh.evictionDeadlines().putAll(local.evictionDeadlines());
                fresh.setHqKey(local.hqKey());
                if (local.hasHome()) {
                    fresh.setHome(local.homeWorld(), local.homeX(), local.homeY(), local.homeZ(),
                            local.homeYaw(), local.homePitch());
                }
                fresh.setStorageData(local.storageData());
            }
            return fresh;
        } catch (IllegalArgumentException e) {
            return byId(companyId);
        }
    }

    /**
     * §71/§72 treasury seam (the reflective companyTreasuryDeposit /
     * companyTreasuryWithdraw surface NPCs' CompaniesHook binds):
     * with cross-server on, the move is a rule-3 transactional write
     * on the SHARED record and the local copy mirrors the result;
     * with it off, exactly the pre-§20 local behaviour.
     */
    public boolean companyTreasuryDeposit(UUID companyId, double amount) {
        Company co = byId(companyId);
        if (co == null || amount <= 0) {
            return false;
        }
        if (shared == null) {
            if (!co.treasuryDeposit(amount)) {
                return false;
            }
            save();
            return true;
        }
        if (crossServerDegraded()) {
            return false;
        }
        var result = shared.mutate(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, companyId, fields -> {
            double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
            fields.put("treasury", Double.toString(t + amount));
            return fields;
        });
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            return false;
        }
        Company fresh = freshCompany(companyId);
        if (fresh != null) {
            co.setTreasury(fresh.treasury());
        }
        save();
        return true;
    }

    public boolean companyTreasuryWithdraw(UUID companyId, double amount) {
        Company co = byId(companyId);
        if (co == null || amount <= 0) {
            return false;
        }
        if (shared == null) {
            if (!co.treasuryWithdraw(amount)) {
                return false;
            }
            save();
            return true;
        }
        if (crossServerDegraded()) {
            return false;
        }
        var result = shared.mutate(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, companyId, fields -> {
            double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
            if (t < amount) {
                return null; // insufficient: refuse, write nothing
            }
            fields.put("treasury", Double.toString(t - amount));
            return fields;
        });
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            return false;
        }
        Company fresh = freshCompany(companyId);
        if (fresh != null) {
            co.setTreasury(fresh.treasury());
        }
        save();
        return true;
    }

    /** Unified-surface display name (20.8, J4): the founding tag shows
     *  ONLY for a name another company also holds. GUI and text legs
     *  both render names through here, so the tag can never diverge. */
    public String displayNameOf(Company co) {
        if (co == null) {
            return "?";
        }
        List<String> names = new ArrayList<>();
        if (shared != null) {
            for (UUID id : shared.recordIds(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY)) {
                var snap = shared.readFresh(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, id);
                if (snap != null) {
                    try {
                        names.add(com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields()).name());
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } else {
            companies.values().forEach(c -> names.add(c.name()));
        }
        boolean collides = com.argutus.companies.logic.CrossServerMath.nameCollides(co.name(), names);
        boolean tag = plugin.getConfig().getBoolean("cross-server.name-collision-tag", true);
        return com.argutus.companies.logic.CrossServerMath.displayName(
                co.name(), co.foundingServer(), collides, tag);
    }

    /**
     * Home government (20.5, J9): the company's home FACTION's live
     * government, read fresh through the Factions hook. Null (the
     * homeless fallbacks) when the company has no home faction, the
     * faction is dissolved / lives on the other server (until brief
     * 5), or Factions is absent.
     */
    public String homeGovernmentOf(Company co) {
        if (co == null || co.homeFaction() == null || factions == null) {
            return null;
        }
        var f = factions.byId(co.homeFaction(), null);
        if (!com.argutus.companies.logic.CrossServerMath.homeResolves(co.homeFaction(), f != null)) {
            return null;
        }
        return f.governmentId();
    }
    public BankManager bank() { return bank; }
    public FactionsHook factions() { return factions; }
    public CoreHook core() { return core; }
    public NpcsHook npcsHook() { return npcs; }

    // ---------- §71 company donations: Companies-side seams (1.3.14) ----------

    /**
     * Book a completed write-off / waiver gift into NPCs' §71 ledger
     * through the reflective record seam (NpcsHook.recordCompanyGift,
     * mirroring recordCompanyGift(factionId, companyId, amount, form)
     * on NpcManager). Fail-soft by design (§71.6): NPCs unavailable
     * ⇒ false, and the Companies act that called this still completes
     * — money never waits on recognition.
     */
    public boolean bookCompanyGift(UUID factionId, UUID companyId, double amount, String form) {
        if (npcs == null || factionId == null || companyId == null || amount <= 0 || form == null) {
            return false;
        }
        return npcs.recordCompanyGift(factionId, companyId, amount, form);
    }

    /**
     * §71 HQ claim key exposure: the named reflective read NPCs'
     * CompaniesHook uses to fill CompanyInfo.hqClaimKey — the
     * company's HQ claim key ("world:x:z"), or null when the company
     * is unknown or has no HQ claim (homeless for §71). The same key
     * is on the model itself (Company.hqClaimKey, mirroring hqKey).
     */
    public String companyHqClaimKey(UUID companyId) {
        Company co = byId(companyId);
        return co == null ? null : co.hqClaimKey();
    }

    // ---------- SPEC 27 company towns: Companies-side seams (1.3.25) ----------

    /** company-towns.enabled toggle (DESIGN DEFAULT on, SPEC 27). */
    public boolean companyTownsEnabled() {
        return plugin.getConfig().getBoolean("company-towns.enabled", true);
    }

    /**
     * The company-town facts contract (SPEC 27): the reflective read
     * NPCs' CompaniesHook binds to judge town founding/administration.
     * Null when no such company exists. Keys (CompanyTownMath.facts):
     * name(String), ceo(String uuid), treasury(Double),
     * hqFactionId(String, "" if none), tenancyGrants(List<String>
     * faction uuids), charters(List<String>), claims(List<String>
     * chunk keys), npcCeo(Boolean).
     *
     * hqFactionId is the faction owning the HQ LOCATION (Tyler's
     * ruling 2026-12-11 15:20, SPEC 28, superseding the SPEC 27
     * jurisdictionOf reading): that faction inherits the company
     * town automatically if the company disbands; "" when the HQ
     * sits in the wilderness or the company has no HQ — NPCs then
     * falls back to the town's host / independence. The home-faction
     * anchor deliberately does NOT count: where the HQ is decides. claims are THIS server's
     * physical slice (the peer's claims live in its slice; the
     * shared holdings index carries only counts). npcCeo follows
     * CompanyTownMath.npcCeo's documented heuristic.
     *
     * Cross-server fresh (spine rule 1): a local copy is refreshed
     * from the shared book before it is read (refreshCompany); a
     * company known only to the shared book is read fresh from it
     * (freshCompany), so NPCs on either server judges the same
     * treasury/membership/standing the peer wrote seconds ago.
     */
    public Map<String, Object> companyTownFacts(UUID companyId) {
        if (companyId == null) {
            return null;
        }
        Company co = byId(companyId);
        if (co != null) {
            refreshCompany(co);
        } else {
            co = freshCompany(companyId);
        }
        if (co == null) {
            return null;
        }
        boolean ceoIsCitizen = npcs != null && co.ceo() != null
                && npcs.citizenName(co.ceo()) != null;
        boolean ceoHasPlayed = co.ceo() != null
                && Bukkit.getOfflinePlayer(co.ceo()).hasPlayedBefore();
        return com.argutus.companies.logic.CompanyTownMath.facts(
                co.name(), co.ceo(), co.treasury(),
                hqFactionId(co),
                co.tenancyGrants(), co.charters(), co.claims(),
                com.argutus.companies.logic.CompanyTownMath.npcCeo(
                        co.npcBank(), ceoHasPlayed, ceoIsCitizen));
    }

    // ---------- SPEC 28 company-founded factions: Companies-side seams (1.3.26) ----------

    /**
     * The faction owning the company's HQ location, as an id string
     * ("" when the HQ is in the wilderness, the company has no HQ,
     * or Factions is absent). Tyler's ruling 2026-12-11 15:20: that
     * faction gets the company town automatically if the company
     * disbands — carried in companyTownFacts and in the dissolution
     * notice, so NPCs transfers the town to the HQ jurisdiction
     * (fallback: the town's host, else independent).
     */
    public String hqFactionId(Company co) {
        if (co == null) {
            return "";
        }
        FactionsHook.FactionInfo hq = hqFaction(co);
        return hq == null ? "" : hq.id().toString();
    }

    /** company-charter.enabled toggle (DESIGN DEFAULT on, SPEC 28). */
    public boolean companyCharterEnabled() {
        return plugin.getConfig().getBoolean("company-charter.enabled", true);
    }

    /**
     * Governments a CEO may charter under right now: the local
     * company-friendly list (config company-charter.governments,
     * default CompanyCharterMath.DEFAULT_GOVERNMENTS) intersected
     * with NPCs' charterableGovernments("company") when NPCs
     * answers. Never wider than the local list (SPEC 28).
     */
    public List<String> charterGovernments() {
        List<String> local = com.argutus.companies.logic.CompanyCharterMath
                .normalizeGovernments(plugin.getConfig().getStringList("company-charter.governments"));
        List<String> offered = npcs == null ? null : npcs.charterableGovernments("company");
        return com.argutus.companies.logic.CompanyCharterMath.effectiveGovernments(local, offered);
    }

    /**
     * Execute a confirmed sovereign charter (SPEC 28): CEO gate
     * re-judged fresh at the act, government validated against the
     * effective company-friendly list, then forwarded reflectively
     * to NPCs' charterTownFaction. Returns the lines to print.
     *
     * Dissolve handling is defensive by design: the company is
     * marked chartered/dissolved-into-faction ONLY when NPCs'
     * message reads as success (CompanyCharterMath.succeeded);
     * any refusal, absence or ambiguous answer leaves the company
     * exactly as it stood. On a dissolve success the mark is saved
     * first (so a cross-server filed disband carries it to the
     * owner), then the ordinary CEO disband runs — with the SPEC 27
     * town notice suppressed, because the town is a capital now.
     * NPCs' purse routing stands: Companies moves no charter money.
     */
    public List<String> charterFaction(Player actor, Company co,
                                       com.argutus.companies.logic.CompanyCharterMath.Parse p) {
        if (!companyCharterEnabled()) {
            return List.of("&c" + com.argutus.companies.logic.CompanyCharterMath.DISABLED_REFUSAL);
        }
        if (actor == null || co == null || p == null) {
            return List.of("&c" + com.argutus.companies.logic.CompanyCharterMath.usage());
        }
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return List.of("&cOnly the CEO can charter a sovereign faction for the company.");
        }
        List<String> governments = charterGovernments();
        if (!governments.contains(p.government())) {
            return List.of("&c" + p.government() + " is not a company-friendly government."
                    + " A company may charter only: "
                    + (governments.isEmpty() ? "(none - the local list and ArgutusNPCs disagree)"
                            : String.join(", ", governments)) + ".");
        }
        if (npcs == null || !npcs.companyChartersAvailable()) {
            return List.of("&c" + com.argutus.companies.logic.CompanyCharterMath.ABSENT_REFUSAL);
        }
        String message = npcs.charterTownFaction(actor.getUniqueId(), p.town(),
                p.government(), p.secede(), p.dissolve());
        if (message == null || message.isBlank()) {
            return List.of("&c" + com.argutus.companies.logic.CompanyCharterMath.ABSENT_REFUSAL
                    + " The company is untouched.");
        }
        List<String> lines = new ArrayList<>();
        lines.add(message);
        if (!com.argutus.companies.logic.CompanyCharterMath.succeeded(message)) {
            if (p.dissolve()) {
                lines.add("The company was NOT dissolved - it stands exactly as it did.");
            }
            return lines;
        }
        // Success: mark additively, save, then dissolve if chosen.
        co.setCharteredFaction(p.town());
        if (p.dissolve()) {
            co.setDissolvedIntoFaction(true);
        }
        save();
        plugin.getLogger().info("SPEC 28: " + co.name() + " chartered " + p.town()
                + " as a sovereign " + p.government() + " faction"
                + (p.secede() ? " (secession)" : "")
                + (p.dissolve() ? " - dissolving into it" : " - company stands state-linked") + ".");
        if (!p.dissolve()) {
            lines.add(co.name() + " stands state-linked to the new faction.");
            return lines;
        }
        String gate = disbandByCeo(actor, co);
        lines.add(gate == null
                ? co.name() + " has dissolved into its chartered faction."
                : gate + " The company is marked dissolved-into-faction; the dissolution"
                        + " completes on the owner server.");
        return lines;
    }

    /**
     * §71 state-levy seam: withdraw an assessed amount from a
     * company's treasury, honouring ONLY the §71 rows where the
     * state moves money itself — the Collective surplus sweep and
     * the Technocracy auto-debit assessment (DonationMath's gate).
     * NPCs calls this with the policy row's government id as the
     * warrant; Companies does not decide governments, and every
     * other government (Fascist/Junta included — their assessments
     * are issued, never taken) is refused, so this can never become
     * a general debit-anyone backdoor. The withdrawn coin is the
     * caller's to land (town pool / faction treasury, per its row);
     * false ⇒ nothing moved.
     */
    public boolean stateLevy(UUID companyId, String governmentId, double amount) {
        if (crossServerDegraded()) {
            return false; // a levy moves the shared treasury: refused degraded (20.10)
        }
        Company co = byId(companyId);
        if (co == null || !DonationMath.levyAllowed(governmentId, co.treasury(), amount)) {
            return false;
        }
        if (!co.treasuryWithdraw(amount)) {
            return false;
        }
        save();
        return true;
    }
    public ClimateTable climate() { return climate; }
    public CompanyStore store() { return store; }
    public ArgutusCompanies plugin() { return plugin; }

    // ---------- persistence ----------

    public void load() {
        companies.clear();
        membership.clear();
        List<Company> localEntities = store.loadCompanies();
        if (shared != null && shared.available()) {
            // The shared book is the entity book (20.3): the local
            // entities serve ONLY as the physical-slice fallback for
            // records the migration has not sliced yet. A local-only
            // entity is NOT loaded - on the unified book it is a
            // company the peer dissolved (L7).
            loadShared(localEntities);
        } else {
            for (Company co : localEntities) {
                companies.put(co.id(), co);
                for (UUID member : co.allMembers()) {
                    membership.put(member, co.id());
                }
            }
            // shared != null but unavailable = a degraded boot (20.10):
            // the local file is the read view only; acts refuse and
            // save() writes no entity book until the mount recovers.
        }
        contracts.clear();
        contractBaselines.clear();
        publishedBoardIds.clear();
        if (shared != null && shared.available()) {
            // Section 22 (1.3.19): the board is the shared shards.
            // First boot migrates the local contracts.yml into the
            // book; every boot then reads the board from the shards.
            loadSharedContracts();
        } else {
            // Cross-server off: the local board, exactly as before.
            // Degraded (shared set but the mount is gone): the local
            // file is the read view only - contract acts refuse and
            // save() writes no board until the mount recovers (22.6).
            for (Contract ct : store.loadContracts()) {
                if (ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED) {
                    contracts.put(ct.id(), ct);
                }
            }
        }
    }

    /**
     * Section 22 boot: migrate this server's local board into the
     * shared book (ContractMigration: create-if-absent, the shard
     * wins a collision), empty the local file once nothing failed,
     * then build the in-memory board from the shards - the peer's
     * contracts included. Terminal shards stay in the book as
     * history; the live board holds OPEN + ACCEPTED, as the local
     * board always did.
     */
    private void loadSharedContracts() {
        migrateLocalContracts();
        int live = 0;
        for (UUID id : shared.recordIds(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT)) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, id);
            if (snap == null) {
                continue;
            }
            try {
                Contract ct = com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields());
                contractBaselines.put(id, snap.fields());
                if (ContractMath.isLive(ct.state())) {
                    contracts.put(id, ct);
                    publishedBoardIds.add(id);
                    live++;
                }
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed"
                        + " shared contract " + id + ": " + e.getMessage());
            }
        }
        plugin.getLogger().info("ArgutusCompanies cross-server: shared contract board loaded - "
                + live + " live contract(s) across both servers.");
    }

    /**
     * The section 22 migration step, shared by the boot load and
     * the degraded-recovery resync: install every local contracts.yml
     * entry into the shared book (create-if-absent; the shard wins a
     * collision), then empty the local file once nothing failed.
     */
    private void migrateLocalContracts() {
        List<Contract> local = store.loadContracts();
        if (local.isEmpty()) {
            return;
        }
        var result = com.argutus.companies.store.ContractMigration.migrate(
                shared, local, plugin.getLogger());
        plugin.getLogger().info("ArgutusCompanies cross-server: contract board migration - "
                + result.created() + " installed, " + result.collisions()
                + " already shared (shared record kept), " + result.failed() + " failed.");
        if (result.failed() == 0) {
            store.clearContracts();
        }
    }

    // ---------- cross-server contract board (SPEC section 22) ----------

    /** This server's cross-server id, or null when the spine is off. */
    public String serverId() {
        return shared == null ? null : shared.serverId();
    }

    /** After a successful shard write of ct: adopt the disk stamps + baseline. */
    private void primeContract(Contract ct) {
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
        if (snap != null) {
            ct.setRevision(snap.revision());
            ct.setWriter(snap.writer());
            contractBaselines.put(ct.id(), snap.fields());
        }
    }

    /** Record equality for the dirty check: everything but the spine stamps. */
    private static boolean sameContractRecord(Map<String, String> a, Map<String, String> b) {
        if (a == null || b == null) {
            return a == b;
        }
        Map<String, String> x = new java.util.TreeMap<>(a);
        Map<String, String> y = new java.util.TreeMap<>(b);
        x.remove("revision");
        x.remove("writer");
        y.remove("revision");
        y.remove("writer");
        return x.equals(y);
    }

    /**
     * Refresh one contract from its shard before an act JUDGES it
     * (spine rule 1, the refreshCompany discipline): the peer's
     * writes from seconds ago are the state this server acts on.
     * Skipped while the local copy carries an unsynced change (the
     * next save publishes it first - the N2 guard).
     */
    public void refreshContract(Contract ct) {
        if (shared == null || ct == null || crossServerDegraded()) {
            return;
        }
        Map<String, String> baseline = contractBaselines.get(ct.id());
        if (baseline != null && !sameContractRecord(
                com.argutus.companies.logic.RecordCodec.encodeContract(ct), baseline)) {
            return;
        }
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
        if (snap == null) {
            return;
        }
        try {
            ct.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields()));
            contractBaselines.put(ct.id(), snap.fields());
        } catch (IllegalArgumentException ignored) {
        }
    }

    /**
     * Refresh the whole board from the shards: absorb the peer's
     * transitions into the local copies and pick up contracts the
     * peer posted since the last refresh. Runs at board renders, at
     * the minute tick's reconciliation and at the expiry sweep.
     */
    public void refreshContracts() {
        if (shared == null || crossServerDegraded()) {
            return;
        }
        // A baseline-tracked contract whose shard is gone was
        // retracted by the peer's undo (or quarantined corrupt):
        // it leaves this board too - trading on a vanished record
        // would invent a job the book no longer holds.
        java.util.Set<UUID> shardIds = new java.util.HashSet<>(shared.recordIds(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT));
        for (UUID id : new ArrayList<>(contracts.keySet())) {
            if (contractBaselines.containsKey(id) && !shardIds.contains(id)) {
                contracts.remove(id);
                contractBaselines.remove(id);
                publishedBoardIds.remove(id);
                plugin.getLogger().info("ArgutusCompanies cross-server: contract " + id
                        + " vanished from the shared book - removed from the local board.");
            }
        }
        for (UUID id : shardIds) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, id);
            if (snap == null) {
                continue;
            }
            try {
                Contract fresh = com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields());
                Contract local = contracts.get(id);
                if (local == null) {
                    contractBaselines.put(id, snap.fields());
                    if (ContractMath.isLive(fresh.state())) {
                        contracts.put(id, fresh);
                        publishedBoardIds.add(id);
                    }
                } else {
                    Map<String, String> baseline = contractBaselines.get(id);
                    if (baseline == null || sameContractRecord(
                            com.argutus.companies.logic.RecordCodec.encodeContract(local), baseline)) {
                        local.absorbFrom(fresh);
                        contractBaselines.put(id, snap.fields());
                    }
                }
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed"
                        + " shared contract " + id + ": " + e.getMessage());
            }
        }
    }

    /** The outcome of a gated shard transition (22.3). */
    private enum Claim { WON, LOST, LOCAL }

    /**
     * Claim a state transition on the shard (22.3): under the
     * store's lock + revision gate, the FRESH record must still
     * stand in a state {@code target} can be claimed from
     * (ContractMath.transitionClaimable); the local copy's intended
     * state is written only then. WON = this server owns the
     * transition and may move the escrow money; LOST = the peer
     * moved the record first (the local copy is converged on the
     * disk truth before returning) and NO money may move; LOCAL =
     * cross-server off, the caller proceeds exactly as before.
     * Callers mutate the local copy to the intended state BEFORE
     * claiming and move money only on WON/LOCAL.
     */
    private Claim claimContract(Contract ct, Contract.State target) {
        if (shared == null) {
            return Claim.LOCAL;
        }
        if (crossServerDegraded()) {
            return Claim.LOST;
        }
        var result = shared.mutate(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id(), fields -> {
                    Contract fresh;
                    try {
                        fresh = com.argutus.companies.logic.RecordCodec.decodeContract(fields);
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                    if (!ContractMath.transitionClaimable(fresh.state(), target)) {
                        return null;
                    }
                    int freshDelivered = fresh.delivered();
                    java.util.List<Contract.TaxLot> freshLots = fresh.taxLots();
                    fresh.absorbFrom(ct);
                    fresh.mergeTaxLots(freshLots); // section 24: lots never regress
                    // Delivered counts only ever grow (applyDelivery's
                    // own merge): a peer delivery that landed after
                    // the caller's refresh must not regress.
                    fresh.setDelivered(Math.max(freshDelivered, ct.delivered()));
                    return com.argutus.companies.logic.RecordCodec.encodeContract(fresh);
                });
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
        if (snap != null) {
            try {
                ct.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields()));
                contractBaselines.put(ct.id(), snap.fields());
            } catch (IllegalArgumentException ignored) {
            }
        }
        return result == com.argutus.companies.store.SharedRecordStore.MutateResult.OK
                ? Claim.WON : Claim.LOST;
    }

    /**
     * The save() contract leg with the spine on (22.5): publish the
     * in-memory board to the shards. New records (posted here, or
     * inserted into the map by the NPCs hook) are created; changed
     * records go through the publish gate
     * (ContractMath.publishTransitionLegal) so a map-driven write
     * can never overwrite a peer's settled state; removals from the
     * map (the NPCs Director undo) delete the shard only while the
     * fresh record is still OPEN. Refused publishes converge the
     * local copy on the peer's truth and log - money never follows
     * a refused publish from this path (the hook that moved the
     * record owns its settlement, as it did per-server).
     */
    public void publishContracts() {
        if (shared == null || crossServerDegraded()) {
            return;
        }
        for (Contract ct : new ArrayList<>(contracts.values())) {
            Map<String, String> baseline = contractBaselines.get(ct.id());
            if (baseline == null) {
                if (ct.originServer() == null) {
                    ct.setOriginServer(shared.serverId());
                }
                if (shared.create(com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT,
                        ct.id(), com.argutus.companies.logic.RecordCodec.encodeContract(ct))) {
                    primeContract(ct);
                    publishedBoardIds.add(ct.id());
                    continue;
                }
                var snap = shared.readFresh(
                        com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
                if (snap == null) {
                    plugin.getLogger().warning("ArgutusCompanies cross-server: contract "
                            + ct.id() + " could not be installed into the shared book.");
                    continue;
                }
                contractBaselines.put(ct.id(), snap.fields());
                baseline = snap.fields();
            }
            if (sameContractRecord(
                    com.argutus.companies.logic.RecordCodec.encodeContract(ct), baseline)) {
                publishedBoardIds.add(ct.id());
                continue;
            }
            var result = shared.mutate(
                    com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id(), fields -> {
                        Contract fresh;
                        try {
                            fresh = com.argutus.companies.logic.RecordCodec.decodeContract(fields);
                        } catch (IllegalArgumentException e) {
                            return null;
                        }
                        if (!ContractMath.publishTransitionLegal(fresh.state(), ct.state())) {
                            return null;
                        }
                        int freshDelivered = fresh.delivered();
                        java.util.List<Contract.TaxLot> freshLots = fresh.taxLots();
                        fresh.absorbFrom(ct);
                        fresh.mergeTaxLots(freshLots); // section 24: lots never regress
                        fresh.setDelivered(Math.max(freshDelivered, ct.delivered()));
                        return com.argutus.companies.logic.RecordCodec.encodeContract(fresh);
                    });
            if (result == com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
                primeContract(ct);
            } else {
                plugin.getLogger().warning("ArgutusCompanies cross-server: contract " + ct.id()
                        + " publish refused - the shared record has moved on;"
                        + " the local copy is refreshed to the shared truth.");
                refreshContract(ct);
            }
            publishedBoardIds.add(ct.id());
        }
        for (UUID id : new ArrayList<>(publishedBoardIds)) {
            if (contracts.containsKey(id)) {
                continue;
            }
            publishedBoardIds.remove(id);
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, id);
            if (snap == null) {
                contractBaselines.remove(id);
                continue;
            }
            Contract fresh;
            try {
                fresh = com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields());
            } catch (IllegalArgumentException e) {
                contractBaselines.remove(id);
                continue;
            }
            switch (fresh.state()) {
                case OPEN -> {
                    if (shared.delete(
                            com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, id)) {
                        contractBaselines.remove(id);
                        plugin.getLogger().info("ArgutusCompanies cross-server: contract " + id
                                + " removed from the shared board (local undo).");
                    }
                }
                case ACCEPTED -> {
                    // The undo raced an acceptance on the peer: live
                    // work now, not a posting to retract.
                    contracts.put(id, fresh);
                    publishedBoardIds.add(id);
                    contractBaselines.put(id, snap.fields());
                    plugin.getLogger().warning("ArgutusCompanies cross-server: contract " + id
                            + " was accepted on the peer while a local undo was pending"
                            + " - restored to the board.");
                }
                default -> contractBaselines.remove(id); // settled history stays sharded
            }
        }
    }

    public void save() {
        if (shared == null) {
            store.saveCompanies(new ArrayList<>(companies.values()));
            store.saveContracts(new ArrayList<>(contracts.values()));
            return;
        }
        // Section 20 (1.3.16 fix wave, L1/L4/L7): with the spine on,
        // the shared book is the ONLY entity book. Local persistence
        // is the per-server meta + the physical slices + the contract
        // board - companies.yml never carries entities again, so no
        // degraded window can fork a private book (J12) and no boot
        // can resurrect a peer-dissolved company from a stale file.
        store.saveMetaOnly();
        saveLocalSlices();
        // Section 22 (1.3.19): with the spine on, contracts publish
        // to the shared shards - contracts.yml is never written
        // again, so no degraded window can fork a private board
        // (the same J12 posture as the company entities). While
        // degraded the publish leg itself refuses: the in-memory
        // board is a read view and nothing is written anywhere.
        publishContracts();
        if (!crossServerDegraded()) {
            for (Company co : new ArrayList<>(companies.values())) {
                syncSharedCompany(co);
            }
        }
    }

    /**
     * Section 20 boot: the SHARED records are the entity book. Each
     * shared company becomes the local copy; this server's physical
     * slice from companies-local.yml re-attaches to it. The boot log
     * prints the shared-record census (20.8.5).
     */
    private void loadShared(List<Company> localEntities) {
        Map<UUID, Company> localById = new HashMap<>();
        for (Company co : localEntities) {
            localById.put(co.id(), co);
        }
        Map<UUID, Map<String, String>> slices = loadLocalSlices();
        int loaded = 0;
        for (UUID id : shared.recordIds(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY)) {
            var snap = shared.readFresh(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, id);
            if (snap == null) {
                continue;
            }
            try {
                Company fresh = com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields());
                Map<String, String> slice = slices.get(id);
                if (slice != null) {
                    com.argutus.companies.logic.RecordCodec.applyLocalSlice(fresh, slice);
                } else {
                    Company local = localById.get(id);
                    if (local != null) {
                        fresh.claims().addAll(local.claims());
                        fresh.claimLandlords().putAll(local.claimLandlords());
                        fresh.evictionDeadlines().putAll(local.evictionDeadlines());
                        fresh.setHqKey(local.hqKey());
                        if (local.hasHome()) {
                            fresh.setHome(local.homeWorld(), local.homeX(), local.homeY(), local.homeZ(),
                                    local.homeYaw(), local.homePitch());
                        }
                        fresh.setStorageData(local.storageData());
                    }
                }
                companies.put(id, fresh);
                if (bookSync != null) {
                    bookSync.primeCompany(id, snap.fields());
                }
                loaded++;
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed shared company " + id);
            }
        }
        membership.clear();
        for (Company co : companies.values()) {
            for (UUID member : co.allMembers()) {
                membership.put(member, co.id());
            }
        }
        plugin.getLogger().info("ArgutusCompanies cross-server: loaded " + loaded
                + " shared company record(s) from " + shared.root());
    }

    private Map<UUID, Map<String, String>> loadLocalSlices() {
        Map<UUID, Map<String, String>> out = new HashMap<>();
        java.io.File file = new java.io.File(plugin.getDataFolder(), "companies-local.yml");
        if (!file.exists()) {
            return out;
        }
        org.bukkit.configuration.file.YamlConfiguration yml =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        org.bukkit.configuration.ConfigurationSection sec = yml.getConfigurationSection("companies");
        if (sec == null) {
            return out;
        }
        for (String key : sec.getKeys(false)) {
            org.bukkit.configuration.ConfigurationSection c = sec.getConfigurationSection(key);
            if (c == null) {
                continue;
            }
            Map<String, String> slice = new HashMap<>();
            // Deep keys, flattened back to the codec's dotted shape:
            // the writers (migration tool, saveLocalSlices) set paths
            // like home.world through the YAML path separator, so a
            // shallow read hands back a section object instead of the
            // value and the home point is silently lost (found by the
            // 1.3.16 fix wave's round-trip check).
            for (String k : c.getKeys(true)) {
                if (c.isConfigurationSection(k)) {
                    continue;
                }
                slice.put(k, c.getString(k, ""));
            }
            slice.put("id", key);
            try {
                out.put(UUID.fromString(key), slice);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return out;
    }

    /** Write this server's physical slices (20.3): the mirror of loadLocalSlices. */
    private void saveLocalSlices() {
        org.bukkit.configuration.file.YamlConfiguration yml =
                new org.bukkit.configuration.file.YamlConfiguration();
        for (Company co : companies.values()) {
            Map<String, String> slice = com.argutus.companies.logic.RecordCodec.encodeLocalSlice(co);
            String base = "companies." + co.id() + ".";
            for (Map.Entry<String, String> e : slice.entrySet()) {
                if (!e.getKey().equals("id")) {
                    yml.set(base + e.getKey(), e.getValue());
                }
            }
        }
        try {
            CompanyStore.saveAtomic(new java.io.File(plugin.getDataFolder(), "companies-local.yml"), yml);
        } catch (java.io.IOException e) {
            plugin.getLogger().warning("ArgutusCompanies: failed to save companies-local.yml: " + e.getMessage());
        }
    }

    /**
     * Reconciliation (20.10, L7), run on the minute tick: the local
     * registry converges on the shared book. Companies founded on
     * the peer appear; companies whose state changed absorb the
     * fresh record (unless this server holds unsynced changes, which
     * the next save() publishes first); companies GONE from the book
     * - dissolved on the peer - are removed locally, so a ghost is
     * neither visible nor operable here.
     */
    public void refreshSharedBooks() {
        if (shared == null || bookSync == null || crossServerDegraded()) {
            return;
        }
        // Section 22: the contract board converges on the same tick.
        refreshContracts();
        Set<UUID> bookIds = bookSync.sharedCompanyIds();
        Map<UUID, Map<String, String>> slices = null;
        for (UUID id : bookIds) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, id);
            if (snap == null) {
                continue;
            }
            Company local = companies.get(id);
            try {
                if (local == null) {
                    Company fresh = com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields());
                    if (slices == null) {
                        slices = loadLocalSlices();
                    }
                    Map<String, String> slice = slices.get(id);
                    if (slice != null) {
                        com.argutus.companies.logic.RecordCodec.applyLocalSlice(fresh, slice);
                    }
                    companies.put(id, fresh);
                    bookSync.primeCompany(id, snap.fields());
                    plugin.getLogger().info("ArgutusCompanies cross-server: picked up company "
                            + fresh.name() + " (" + id + ") from the shared book.");
                } else if (!bookSync.companyDirty(id,
                        com.argutus.companies.logic.RecordCodec.encodeCompany(local))) {
                    local.absorbEntityFrom(
                            com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields()));
                    bookSync.primeCompany(id, snap.fields());
                }
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: skipping malformed shared company " + id);
            }
        }
        for (UUID id : new ArrayList<>(companies.keySet())) {
            if (bookIds.contains(id)) {
                continue;
            }
            Company gone = companies.remove(id);
            if (gone == null) {
                continue;
            }
            for (UUID member : gone.allMembers()) {
                membership.remove(member, id);
            }
            bookSync.forgetCompany(id);
            if (plugin.market() != null) {
                plugin.market().handleDisband(gone); // the local listing ghost dies with it
            }
            plugin.getLogger().info("ArgutusCompanies cross-server: company " + gone.name()
                    + " (" + id + ") is gone from the shared book (dissolved on the peer)"
                    + " - removed locally.");
        }
        membership.clear();
        for (Company co : companies.values()) {
            for (UUID member : co.allMembers()) {
                membership.put(member, co.id());
            }
        }
    }

    /** The shared membership index (20.4.1): which company (if any) a
     *  player belongs to, judged against the SHARED records - a
     *  membership written by the other server counts here. */
    public Company sharedCompanyOf(UUID player) {
        if (shared == null || player == null) {
            return null;
        }
        for (UUID id : shared.recordIds(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY)) {
            var snap = shared.readFresh(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, id);
            if (snap == null) {
                continue;
            }
            try {
                Company co = com.argutus.companies.logic.RecordCodec.decodeCompany(snap.fields());
                if (co.isMember(player)) {
                    return co;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return null;
    }

    /** Register a founding in the shared book (20.4): this server is
     *  founding + owner until an HQ lands elsewhere; home faction is
     *  the faction owning the territory the founder stands in (20.5). */
    public void registerSharedFounding(Company co, Location founderLocation) {
        if (shared == null) {
            return;
        }
        co.setFoundingServer(shared.serverId());
        co.setOwnerServer(shared.serverId());
        co.setRevision(1);
        co.setWriter(shared.serverId());
        if (founderLocation != null && factions != null) {
            FactionsHook.FactionInfo home = factions.claimOwnerAt(founderLocation, null);
            if (home != null) {
                co.setHomeFaction(home.id());
            }
        }
        if (!co.claims().isEmpty() || co.hqKey() != null) {
            co.holdingsIndex().put(shared.serverId(),
                    new Company.HoldingsSummary(co.claims().size(), co.hqKey() != null));
        }
        shared.create(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id(),
                com.argutus.companies.logic.RecordCodec.encodeCompany(co));
        if (bookSync != null) {
            var snap = shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id());
            if (snap != null) {
                bookSync.primeCompany(co.id(), snap.fields());
            }
        }
    }

    /**
     * The structural gate (20.4): a structural act on a company owned
     * by the OTHER server is not refused - it is filed as a
     * structural intent and the owner executes it on its minute
     * tick. Returns the message to show the actor, or null when the
     * act may proceed directly here.
     */
    public String structuralGate(Player actor, Company co, String act) {
        return structuralGate(actor, co, act, Map.of());
    }

    /**
     * The gate with intent extras (1.3.16 fix wave, L5): dissolution
     * paths that are not the CEO's own disband (debt buyout, admin)
     * file with a {@code via} marker so the owner's drain executes
     * the dissolution directly instead of re-running the CEO gate;
     * HQ moves file with the landing server + home-faction candidate
     * the transfer needs. Extras override the standard intent keys.
     */
    public String structuralGate(Player actor, Company co, String act, Map<String, String> extra) {
        if (shared == null || co == null) {
            return null;
        }
        if (crossServerDegraded()) {
            return com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL;
        }
        Company fresh = freshCompany(co.id());
        String owner = fresh != null && fresh.ownerServer() != null && !fresh.ownerServer().isEmpty()
                ? fresh.ownerServer() : shared.serverId();
        if (owner.equals(shared.serverId())
                || com.argutus.companies.logic.CrossServerMath.writeClass(act)
                        != com.argutus.companies.logic.CrossServerMath.WriteClass.STRUCTURAL) {
            return null;
        }
        Map<String, String> intent = new java.util.TreeMap<>();
        intent.put("act", act);
        intent.put("company", co.id().toString());
        intent.put("actor", actor == null ? "" : actor.getUniqueId().toString());
        intent.put("actor-name", actor == null ? "console" : actor.getName());
        intent.put("owner-server", owner);
        if (extra != null) {
            intent.putAll(extra);
        }
        if (shared.writeStructuralIntent(intent) == null) {
            return com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL;
        }
        return "Filed - executes on " + owner + " within a minute.";
    }

    /** Owner-side drain of structural intents (20.4), run on the
     *  minute tick. An intent for a company that no longer exists
     *  resolves as a reported no-op; intents past the max age are
     *  reported to admins in the log, never silently dropped. */
    public void drainStructuralIntents() {
        if (shared == null) {
            return;
        }
        long maxAgeMs = plugin.getConfig().getLong("cross-server.structural-intent-max-age-hours", 72) * 3_600_000L;
        for (UUID intentId : shared.structuralIntentIds()) {
            Map<String, String> intent = shared.readStructuralIntent(intentId);
            if (intent == null) {
                continue;
            }
            long filedAt = 0;
            try {
                filedAt = Long.parseLong(intent.getOrDefault("filed-at", "0"));
            } catch (NumberFormatException ignored) {
            }
            if (filedAt > 0 && System.currentTimeMillis() - filedAt > maxAgeMs
                    && warnedAgedIntents.add(intentId)) {
                plugin.getLogger().warning("ArgutusCompanies cross-server: structural intent " + intentId
                        + " (" + intent.get("act") + " on " + intent.get("company")
                        + ") is past the max age and still pending.");
            }
            UUID companyId;
            try {
                companyId = UUID.fromString(intent.getOrDefault("company", ""));
            } catch (IllegalArgumentException e) {
                shared.deleteStructuralIntent(intentId);
                continue;
            }
            Company local = byId(companyId);
            if (local == null && shared.readFresh(
                    com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, companyId) == null) {
                plugin.getLogger().info("ArgutusCompanies cross-server: structural intent " + intentId
                        + " resolved as a no-op - company " + companyId + " no longer exists.");
                shared.deleteStructuralIntent(intentId);
                continue;
            }
            if (local == null) {
                continue; // not loaded here; the owner's copy will drain it
            }
            Company fresh = freshCompany(companyId);
            String owner = fresh != null && fresh.ownerServer() != null && !fresh.ownerServer().isEmpty()
                    ? fresh.ownerServer() : shared.serverId();
            if (!owner.equals(shared.serverId())) {
                continue; // not ours to execute
            }
            String act = intent.getOrDefault("act", "");
            String via = intent.getOrDefault("via", "");
            // The HQ-move transfer is a pure record write the OLD
            // owner executes (20.4, J2): no actor needs to be online.
            if (act.equals("hq-move")) {
                if (executeHqMoveIntent(intent, local)) {
                    shared.deleteStructuralIntent(intentId);
                }
                continue;
            }
            Player actor = null;
            try {
                actor = Bukkit.getPlayer(UUID.fromString(intent.getOrDefault("actor", "")));
            } catch (IllegalArgumentException ignored) {
            }
            // Dissolutions filed by the debt-buyout and admin paths
            // were already authorized by those paths' own gates (and
            // the buyout's money already settled): the drain executes
            // the dissolution directly, actor or no actor (L5).
            boolean actorlessDisband = act.equals("disband")
                    && (via.equals("admin") || via.equals("debt-buyout"));
            if (actor == null && !actorlessDisband) {
                continue; // execution runs through the manager path with its actor gates; waits for the actor
            }
            String error = null;
            boolean handled = true;
            if (act.equals("disband")) {
                if (actorlessDisband) {
                    disbandCompany(local, via.equals("admin")
                            ? "disbanded by an admin" : "debt bought out (filed dissolution)",
                            intent.getOrDefault("actor-name", "console"));
                } else {
                    error = disbandByCeo(actor, local);
                }
            } else if (act.equals("delist") && plugin.market() != null) {
                error = plugin.market().delistCompany(actor, local);
            } else if (act.equals("list") && plugin.market() != null) {
                error = plugin.market().listCompany(actor, local);
            } else if (act.equals("nationalize")) {
                error = nationalize(actor, local);
            } else if (act.equals("collectivize")) {
                error = collectivizeCall(actor, local);
            } else {
                handled = false; // an act this build cannot execute stays filed, never dropped
            }
            if (handled && error == null) {
                shared.deleteStructuralIntent(intentId);
                if (actor != null) {
                    msg(actor, "Your filed " + act + " for " + local.name() + " has executed on this server.");
                }
            }
        }
    }

    /**
     * Execute a filed HQ move (20.4/20.5, J2/J9): the old owner
     * rewrites owner-server to the server the anchor landed on, and
     * re-homes the company when the intent's HQ faction differs from
     * the current home faction (re-incorporation only). A pure
     * record write under the spine's lock + revision gate.
     */
    private boolean executeHqMoveIntent(Map<String, String> intent, Company local) {
        String newOwner = intent.getOrDefault("hq-server", "");
        if (newOwner.isEmpty()) {
            return true; // malformed intent: resolve as a no-op rather than spin forever
        }
        UUID newHome = null;
        try {
            String hf = intent.getOrDefault("home-faction", "");
            if (!hf.isEmpty()) {
                newHome = UUID.fromString(hf);
            }
        } catch (IllegalArgumentException ignored) {
        }
        final UUID homeFinal = newHome;
        var result = shared.mutate(
                com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, local.id(), fields -> {
                    fields.put("owner-server", newOwner);
                    UUID currentHome = null;
                    try {
                        String cur = fields.getOrDefault("home-faction", "");
                        if (!cur.isEmpty()) {
                            currentHome = UUID.fromString(cur);
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                    if (homeFinal != null
                            && com.argutus.companies.logic.CrossServerMath.hqMoveRehomes(currentHome, homeFinal)) {
                        fields.put("home-faction", homeFinal.toString());
                    }
                    return fields;
                });
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            return false;
        }
        refreshCompany(local);
        plugin.getLogger().info("ArgutusCompanies cross-server: HQ move executed for " + local.name()
                + " - ownership transferred to " + newOwner + " (J2).");
        return true;
    }

    /**
     * File an HQ-move intent for the old owner when this server's
     * physical act landed the company's HQ anchor here while the
     * record's owner is the peer (J2: the owner executes the
     * transfer). Used by the first-claim path, whose anchor cannot
     * wait for the transfer the way an explicit HQ move can.
     */
    private void fileHqMoveIfOwnerElsewhere(Company co, UUID hqLandlordId) {
        if (shared == null || crossServerDegraded()) {
            return;
        }
        Company fresh = freshCompany(co.id());
        String owner = fresh != null && fresh.ownerServer() != null && !fresh.ownerServer().isEmpty()
                ? fresh.ownerServer() : shared.serverId();
        if (owner.equals(shared.serverId())) {
            return;
        }
        Map<String, String> intent = new java.util.TreeMap<>();
        intent.put("act", "hq-move");
        intent.put("company", co.id().toString());
        intent.put("actor", "");
        intent.put("actor-name", "hq-anchor");
        intent.put("owner-server", owner);
        intent.put("hq-server", shared.serverId());
        if (hqLandlordId != null) {
            intent.put("home-faction", hqLandlordId.toString());
        }
        shared.writeStructuralIntent(intent);
    }

    /** Pending structural intents (20.10: the queue is visible). */
    public List<Map<String, String>> pendingStructuralIntents() {
        List<Map<String, String>> out = new ArrayList<>();
        if (shared == null) {
            return out;
        }
        for (UUID id : shared.structuralIntentIds()) {
            Map<String, String> intent = shared.readStructuralIntent(id);
            if (intent != null) {
                out.add(intent);
            }
        }
        return out;
    }

    // ---------- lookups ----------

    public Map<UUID, Company> companies() { return companies; }
    public Map<UUID, Contract> contracts() { return contracts; }

    public Company byId(UUID id) {
        return id == null ? null : companies.get(id);
    }

    public Company byName(String name) {
        if (name == null) {
            return null;
        }
        for (Company co : companies.values()) {
            if (co.name().equalsIgnoreCase(name)) {
                return co;
            }
        }
        return null;
    }

    /**
     * Every company a typed name could mean (20.8, J4): a bare name
     * matching two companies is ambiguous and resolution REFUSES,
     * listing both. A trailing [Hybrid]/[Vanilla] tag, or a UUID
     * (full or 8-char prefix), always resolves exactly.
     */
    public List<Company> nameMatches(String name) {
        List<Company> out = new ArrayList<>();
        if (name == null || name.isBlank()) {
            return out;
        }
        String typed = name.trim();
        String tag = null;
        java.util.regex.Matcher tm = java.util.regex.Pattern
                .compile("(?i)^(.*)\\s+\\[(hybrid|vanilla)]$").matcher(typed);
        if (tm.matches()) {
            typed = tm.group(1).trim();
            tag = tm.group(2).toLowerCase(java.util.Locale.ROOT);
        }
        for (Company co : companies.values()) {
            if (tag != null && !tag.equalsIgnoreCase(co.foundingServer() == null ? "" : co.foundingServer())) {
                continue;
            }
            boolean uuidish = typed.length() >= 8 && typed.chars()
                    .allMatch(ch -> Character.digit(ch, 16) >= 0 || ch == '-');
            if (co.name().equalsIgnoreCase(typed)
                    || (uuidish && co.id().toString().startsWith(typed.toLowerCase(java.util.Locale.ROOT)))) {
                out.add(co);
            }
        }
        return out;
    }

    public Company companyOf(UUID player) {
        UUID id = membership.get(player);
        return id == null ? null : companies.get(id);
    }

    public Company companyAt(String chunkKey) {
        for (Company co : companies.values()) {
            if (co.claims().contains(chunkKey)) {
                return co;
            }
        }
        return null;
    }

    public int tierOf(Company co) {
        return TierMath.tierOf(co.claims().size(), co.treasury(), thresholds());
    }

    public TierMath.Thresholds thresholds() {
        var cfg = plugin.getConfig();
        return new TierMath.Thresholds(
                cfg.getInt("tiers.tier2-claims", 10), cfg.getDouble("tiers.tier2-treasury", 5000),
                cfg.getInt("tiers.tier2-claim-cap-bonus", 10), cfg.getInt("tiers.tier2-bonus-points", 5),
                cfg.getInt("tiers.tier3-claims", 25), cfg.getDouble("tiers.tier3-treasury", 25000),
                cfg.getInt("tiers.tier3-claim-cap-bonus", 25), cfg.getInt("tiers.tier3-bonus-points", 10));
    }

    public int claimCap(Company co) {
        return TierMath.claimCap(plugin.getConfig().getInt("land.claim-base-cap", 10), tierOf(co), thresholds());
    }

    // ---------- messaging / money (FactionManager house style) ----------

    public static String color(String text) {
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    public void msg(Player player, String text) {
        player.sendMessage(color("&6[C] &f" + text));
    }

    public void announce(Company co, String text) {
        for (UUID member : co.allMembers()) {
            Player p = Bukkit.getPlayer(member);
            if (p != null) {
                msg(p, text);
            }
        }
        plugin.getLogger().info("[Company " + co.name() + "] " + ChatColor.stripColor(color(text)));
    }

    public static String money(double amount) {
        return String.format("%.0f", amount);
    }

    public double balance(UUID player) {
        if (economy == null) {
            return 0;
        }
        return economy.getBalance(Bukkit.getOfflinePlayer(player));
    }

    public boolean withdraw(UUID player, double amount) {
        if (economy == null || amount <= 0) {
            return false;
        }
        return economy.withdrawPlayer(Bukkit.getOfflinePlayer(player), amount).transactionSuccess();
    }

    public boolean deposit(UUID player, double amount) {
        if (economy == null || amount <= 0) {
            return false;
        }
        return economy.depositPlayer(Bukkit.getOfflinePlayer(player), amount).transactionSuccess();
    }

    public String playerName(UUID uuid) {
        OfflinePlayer op = Bukkit.getOfflinePlayer(uuid);
        if (op.getName() != null) return op.getName();
        // Naming rivals (1.3.20, Tyler's order 2026-12-10): an NPC company's
        // CEO is an NPC record, not a player — resolve the record's name via
        // ArgutusNpcs so /company list/info and the hub name the rival CEO
        // instead of an 8-char UUID stub. Reflection only; absent plugin or
        // unknown id keeps the stub.
        String npc = npcRecordName(uuid);
        return npc != null ? npc : uuid.toString().substring(0, 8);
    }

    private String npcRecordName(UUID uuid) {
        try {
            org.bukkit.plugin.Plugin npcs = Bukkit.getPluginManager().getPlugin("ArgutusNpcs");
            if (npcs == null || !npcs.isEnabled()) return null;
            Object manager = npcs.getClass().getMethod("manager").invoke(npcs);
            if (manager == null) return null;
            Object records = manager.getClass().getMethod("records").invoke(manager);
            if (!(records instanceof Iterable<?> it)) return null;
            for (Object r : it) {
                Object id = r.getClass().getMethod("id").invoke(r);
                if (uuid.equals(id)) {
                    Object name = r.getClass().getMethod("name").invoke(r);
                    return name == null || String.valueOf(name).isBlank() ? null : String.valueOf(name);
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {}
        return null;
    }

    // ---------- chunks / locations ----------

    public static String chunkKey(String world, int x, int z) {
        return world + ":" + x + ":" + z;
    }

    public static String chunkKey(Location loc) {
        return chunkKey(loc.getWorld().getName(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
    }

    /** Center-of-chunk location for a chunk key, or null if the world is not loaded. */
    public Location chunkCenter(String key) {
        String[] parts = key.split(":");
        if (parts.length != 3) {
            return null;
        }
        World world = Bukkit.getWorld(parts[0]);
        if (world == null) {
            return null;
        }
        try {
            int cx = Integer.parseInt(parts[1]);
            int cz = Integer.parseInt(parts[2]);
            return new Location(world, cx * 16 + 8, 64, cz * 16 + 8);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Government id governing a chunk (via the landlord faction), or null for wilderness. */
    public String governmentAt(String chunkKeyStr, UUID caller) {
        Location center = chunkCenter(chunkKeyStr);
        if (center == null || factions == null) {
            return null;
        }
        FactionsHook.FactionInfo owner = factions.claimOwnerAt(center, caller);
        return owner == null ? null : owner.governmentId();
    }

    /** Government of a company's HQ territory (the charter-level anchor, SPEC section 7). */
    public String hqGovernment(Company co) {
        if (co.hqKey() == null) {
            return null;
        }
        return governmentAt(co.hqKey(), null);
    }

    public ClimateTable.Climate climateOf(String govId) {
        return climate.of(govId);
    }

    /** The faction governing a company's HQ, if any. */
    public FactionsHook.FactionInfo hqFaction(Company co) {
        if (co.hqKey() == null || factions == null) {
            return null;
        }
        Location center = chunkCenter(co.hqKey());
        return center == null ? null : factions.claimOwnerAt(center, null);
    }

    // ---------- SPEC 26: route all sinks (no burned money) ----------

    /**
     * The jurisdiction that receives a company's routed charges: the HQ
     * faction, else the home-faction anchor (cross-server: the HQ claim
     * may sit on the peer, the anchor travels with the record). Null =
     * truly no jurisdiction (wilderness company).
     */
    public FactionsHook.FactionInfo jurisdictionOf(Company co) {
        if (co == null || factions == null) {
            return null;
        }
        FactionsHook.FactionInfo hq = hqFaction(co);
        if (hq != null) {
            return hq;
        }
        return co.homeFaction() == null ? null : factions.byId(co.homeFaction(), null);
    }

    /**
     * Credit a routed charge to the company's HQ jurisdiction treasury;
     * with no jurisdiction (or a failed deposit) it lands in the
     * company's endowment/public-works fund instead. Never destroyed.
     * Returns the recipient label for announcements.
     */
    public String creditJurisdictionOrEndowment(Company co, double amount, String what) {
        if (amount <= 0) {
            return "no recipient (zero charge)";
        }
        FactionsHook.FactionInfo jurisdiction = jurisdictionOf(co);
        if (jurisdiction != null && factions.treasuryDeposit(jurisdiction.id(), amount)) {
            return jurisdiction.name() + " treasury";
        }
        if (jurisdiction != null) {
            plugin.getLogger().warning("SPEC 26: " + what + " deposit of " + money(amount) + " to "
                    + jurisdiction.name() + " failed - credited to " + co.name()
                    + "'s endowment fund instead (never burned).");
        }
        co.creditEndowment(amount);
        return co.name() + "'s endowment fund";
    }

    /** Credit one tracked debt creditor; false = credit failed (caller refunds/queues). */
    private boolean creditCreditor(Company debtor, String key, double amount) {
        if (amount <= 0) {
            return true;
        }
        if (com.argutus.companies.logic.RouteAllSinksMath.ENDOWMENT_KEY.equals(key)) {
            debtor.creditEndowment(amount);
            return true;
        }
        int colon = key.indexOf(':');
        if (colon < 0) {
            return false;
        }
        String kind = key.substring(0, colon);
        UUID id;
        try {
            id = UUID.fromString(key.substring(colon + 1));
        } catch (IllegalArgumentException e) {
            return false;
        }
        return switch (kind) {
            case "faction" -> factions != null && factions.treasuryDeposit(id, amount);
            case "company" -> {
                Company creditor = byId(id);
                yield creditor != null && creditor.treasuryDeposit(amount);
            }
            case "player" -> deposit(id, amount);
            default -> false;
        };
    }

    /** Player-facing label for a debt-creditor key. */
    private String creditorLabel(Company debtor, String key) {
        if (com.argutus.companies.logic.RouteAllSinksMath.ENDOWMENT_KEY.equals(key)) {
            return debtor.name() + "'s endowment fund";
        }
        int colon = key.indexOf(':');
        if (colon < 0) {
            return "the creditor";
        }
        try {
            UUID id = UUID.fromString(key.substring(colon + 1));
            return switch (key.substring(0, colon)) {
                case "faction" -> {
                    FactionsHook.FactionInfo f = factions == null ? null : factions.byId(id, null);
                    yield (f == null ? "the landlord faction" : f.name()) + " treasury";
                }
                case "company" -> {
                    Company c = byId(id);
                    yield (c == null ? "the lender company" : c.name()) + " treasury";
                }
                case "player" -> playerName(id);
                default -> "the creditor";
            };
        } catch (IllegalArgumentException e) {
            return "the creditor";
        }
    }

    /**
     * Pay {@code total} of a company's debt to its tracked creditors
     * pro-rata (SPEC 26). Legacy debt with no tracked creditors pays
     * the HQ jurisdiction, else the endowment fund. A failed credit
     * refunds the debtor treasury and keeps that creditor balance
     * (queued) when {@code refundOnFailure}; otherwise the failed
     * slice queues in the debtor's endowment fund (buyout: the payer
     * is a third party and the debt dies either way). Returns the
     * amount actually credited to creditors/endowment and announces
     * every recipient.
     */
    private double payDebtCreditors(Company co, double total, boolean refundOnFailure) {
        Map<String, Double> owed = new java.util.HashMap<>(co.debtCreditors());
        owed.values().removeIf(v -> v == null || v <= 0);
        if (owed.isEmpty()) {
            // Legacy untracked debt: HQ jurisdiction, else endowment.
            FactionsHook.FactionInfo jurisdiction = jurisdictionOf(co);
            String key = jurisdiction == null
                    ? com.argutus.companies.logic.RouteAllSinksMath.ENDOWMENT_KEY
                    : com.argutus.companies.logic.RouteAllSinksMath.factionKey(jurisdiction.id());
            owed.put(key, total);
        }
        Map<String, Double> slices = com.argutus.companies.logic.RouteAllSinksMath
                .allocateProRata(owed, total);
        double credited = 0;
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (Map.Entry<String, Double> e : slices.entrySet()) {
            double slice = e.getValue();
            if (creditCreditor(co, e.getKey(), slice)) {
                credited += slice;
                parts.add(money(slice) + " to " + creditorLabel(co, e.getKey()));
                double left = co.debtCreditors().getOrDefault(e.getKey(), 0.0) - slice;
                if (left <= 1e-9) {
                    co.debtCreditors().remove(e.getKey());
                } else {
                    co.debtCreditors().put(e.getKey(), left);
                }
            } else if (refundOnFailure) {
                co.treasuryDeposit(slice);
                plugin.getLogger().warning("SPEC 26: debt credit of " + money(slice) + " to "
                        + creditorLabel(co, e.getKey()) + " failed - refunded to " + co.name()
                        + ", creditor balance kept (queued).");
                parts.add(money(slice) + " REFUNDED (credit to " + creditorLabel(co, e.getKey()) + " failed)");
            } else {
                co.creditEndowment(slice);
                credited += slice;
                plugin.getLogger().warning("SPEC 26: debt credit of " + money(slice) + " to "
                        + creditorLabel(co, e.getKey()) + " failed - queued in " + co.name()
                        + "'s endowment fund (never burned).");
                parts.add(money(slice) + " queued in " + co.name() + "'s endowment fund (credit to "
                        + creditorLabel(co, e.getKey()) + " failed)");
                co.debtCreditors().remove(e.getKey());
            }
        }
        if (!parts.isEmpty()) {
            announce(co, "Debt paid to creditors: " + String.join(", ", parts) + ".");
        }
        return credited;
    }

    // ---------- HQ placement law (SPEC section 21) ----------

    public com.argutus.companies.logic.HqLawTable hqLaw() { return hqLaw; }

    /**
     * Section 21: the company's relation to a territory faction.
     * STATE - the faction's own company: anchored in its home faction
     * and led by no player account (NPC/state-led; the state chartered
     * it into being at founding, section 25.8 in NPCs). MEMBER - the
     * CEO belongs to the faction. FOREIGN - neither.
     */
    public com.argutus.companies.logic.HqLawMath.Relation relationOf(Company co, UUID landlordId) {
        if (co == null || landlordId == null) return com.argutus.companies.logic.HqLawMath.Relation.FOREIGN;
        if (landlordId.equals(co.homeFaction()) && factions != null
                && factions.factionOf(co.ceo()) == null
                && !org.bukkit.Bukkit.getOfflinePlayer(co.ceo()).hasPlayedBefore()) {
            return com.argutus.companies.logic.HqLawMath.Relation.STATE;
        }
        if (factions != null) {
            FactionsHook.FactionInfo mine = factions.factionOf(co.ceo());
            if (mine != null && landlordId.equals(mine.id())) {
                return com.argutus.companies.logic.HqLawMath.Relation.MEMBER;
            }
        }
        return com.argutus.companies.logic.HqLawMath.Relation.FOREIGN;
    }

    /**
     * Section 21: judge one HQ designation (incorporation claim or
     * relocation) in a landlord's territory. Returns null when lawful,
     * else the player-facing refusal naming the missing instrument.
     * Wilderness (no landlord) is always lawful. Existing companies
     * are never judged retroactively - this runs only at the moment
     * of designation (section 21 grandfathering).
     */
    public String hqDesignationRefusal(Company co, FactionsHook.FactionInfo landlord) {
        if (co == null || landlord == null) return null;
        var verdict = hqLaw.verdict(landlord.governmentId(), relationOf(co, landlord.id()),
                co.charters().contains(landlord.id()), co.tenancyGrants().contains(landlord.id()));
        if (verdict.lawful()) return null;
        if ("charter".equals(verdict.missing())) {
            return landlord.name() + " (" + landlord.governmentId() + ") requires a charter before an HQ "
                    + "may sit in its territory. Their leadership: /company charter grant " + co.name();
        }
        return landlord.name() + " (" + landlord.governmentId() + ") requires its tenancy permission before an HQ "
                + "may sit in its territory. Their leadership: /company tenancy grant " + co.name();
    }

    /**
     * Section 21: the standing verdict over a company's CURRENT HQ,
     * for cross-plugin gates (NPCs industry sites). Returns null when
     * the HQ is lawful (or sits in the wilderness), else the refusal.
     * A company with no HQ claim is judged on its home-faction anchor
     * (the NPC-company posture); a company with neither has no HQ and
     * is refused - an HQ must exist before a site may be built.
     */
    public String hqLawVerdict(UUID companyId) {
        Company co = byId(companyId);
        if (co == null) return "Company not found.";
        if (co.hqKey() != null) {
            UUID landlordId = co.claimLandlords().get(co.hqKey());
            if (landlordId == null) return null; // wilderness HQ: no state to answer to
            if (factions == null) return null; // no Factions read: fail-soft, like the other seams
            return hqDesignationRefusal(co, factions.byId(landlordId, null));
        }
        if (co.homeFaction() != null && factions != null) {
            return hqDesignationRefusal(co, factions.byId(co.homeFaction(), null));
        }
        return co.name() + " has no HQ - designate one before building an industry site.";
    }

    // ---------- founding / membership (SPEC section 1) ----------

    public String createCompany(Player founder, String name) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // founding writes the shared book: refused degraded (20.10, L4)
        }
        if (companyOf(founder.getUniqueId()) != null) {
            return "You already belong to a company. Leave it first.";
        }
        String trimmed = name == null ? "" : name.trim();
        int max = plugin.getConfig().getInt("company.name-max-length", 24);
        if (trimmed.length() < 3 || trimmed.length() > max) {
            return "Company names must be 3-" + max + " characters.";
        }
        if (byName(trimmed) != null) {
            return "A company with that name already exists.";
        }
        if (sharedCompanyOf(founder.getUniqueId()) != null) {
            // Section 20.4.1: the one-company rule is judged against the
            // SHARED records - and BEFORE the fee is charged, so a
            // refused founding never takes money it cannot refund.
            return "You already belong to a company (on the unified book). Leave it first.";
        }
        double cost = plugin.getConfig().getDouble("company.founding-cost", 250);
        if (cost > 0 && !withdraw(founder.getUniqueId(), cost)) {
            return "Founding a company costs " + money(cost) + " - you cannot afford it.";
        }
        Company co = new Company(UUID.randomUUID(), trimmed, founder.getUniqueId(), System.currentTimeMillis());
        companies.put(co.id(), co);
        membership.put(founder.getUniqueId(), co.id());
        registerSharedFounding(co, founder.getLocation());
        save();
        CompanyEvents.founded(plugin, co, founder.getName());
        return null;
    }

    /** Admin/RCON founding for an offline or console-driven flow (no cost, no founder Player needed). */
    public String createCompanyOffline(UUID founder, String name) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        if (companyOf(founder) != null) {
            return playerName(founder) + " already belongs to a company.";
        }
        String trimmed = name == null ? "" : name.trim();
        int max = plugin.getConfig().getInt("company.name-max-length", 24);
        if (trimmed.length() < 3 || trimmed.length() > max) {
            return "Company names must be 3-" + max + " characters.";
        }
        if (byName(trimmed) != null) {
            return "A company with that name already exists.";
        }
        if (sharedCompanyOf(founder) != null) {
            return playerName(founder) + " already belongs to a company (on the unified book).";
        }
        Company co = new Company(UUID.randomUUID(), trimmed, founder, System.currentTimeMillis());
        companies.put(co.id(), co);
        membership.put(founder, co.id());
        registerSharedFounding(co, null);
        save();
        CompanyEvents.founded(plugin, co, playerName(founder));
        return null;
    }

    public void disbandCompany(Company co, String how, String actorName) {
        // SPEC 27 dissolution notice FIRST, before any mutation or
        // removal: NPCs converts the company's town(s) (purse to the
        // town pool, never destroyed) and may still read
        // companyTownFacts while the record stands. SPEC 28 (Tyler
        // 2026-12-11 15:20): the notice carries hqFactionId — the
        // faction owning the HQ location inherits the town
        // automatically; "" (HQ in the wilderness) falls back to the
        // town's host / independence NPCs-side. The one exception is
        // a company dissolving INTO its own chartered faction: its
        // town is a capital, so no notice is sent at all. Absent or
        // pre-SPEC-27 NPCs logs once in the hook and returns false —
        // it never blocks dissolution and never moves money here.
        if (npcs != null && !co.dissolvedIntoFaction()) {
            try {
                String hqFactionId = hqFactionId(co);
                if (npcs.companyDissolved(co.id(), co.name(), hqFactionId)) {
                    plugin.getLogger().info("SPEC 27/28: dissolution notice for " + co.name()
                            + " delivered to ArgutusNPCs - its company town(s) pass to "
                            + (hqFactionId.isEmpty() ? "their host / independence (HQ in the wilderness)."
                                    : "the HQ jurisdiction faction " + hqFactionId + "."));
                }
            } catch (RuntimeException e) {
                plugin.getLogger().warning("SPEC 27: dissolution notice for " + co.name()
                        + " failed (" + e.getMessage() + ") - dissolution proceeds.");
            }
        }
        for (UUID member : co.allMembers()) {
            membership.remove(member);
            Player p = Bukkit.getPlayer(member);
            if (p != null) {
                msg(p, "Your company " + co.name() + " has been dissolved (" + how + ").");
            }
        }
        // Contracts accepted by this company fall back to refunded escrow.
        for (Contract ct : new ArrayList<>(contracts.values())) {
            refreshContract(ct); // judged on the fresh record (22.3)
            if (co.id().equals(ct.acceptorCompany()) && ct.state() == Contract.State.ACCEPTED) {
                ct.setState(Contract.State.CANCELLED);
                if (claimContract(ct, Contract.State.CANCELLED) != Claim.LOST) {
                    refundEscrow(ct);
                }
            } else if (ct.posterType() == Contract.PosterType.COMPANY && co.id().equals(ct.posterId())
                    && ct.state() == Contract.State.OPEN) {
                ct.setState(Contract.State.CANCELLED); // its escrow dies with the company treasury
                claimContract(ct, Contract.State.CANCELLED);
            }
        }
        // SPEC 26: the endowment fund sweeps to the CEO on dissolution
        // (the Factions disband-to-leader pattern) - never stranded.
        if (co.endowmentFund() > 0) {
            deposit(co.ceo(), co.endowmentFund());
            plugin.getLogger().info("SPEC 26: " + co.name() + " endowment fund " + money(co.endowmentFund())
                    + " swept to CEO on dissolution (" + how + ").");
            co.setEndowmentFund(0);
        }
        store.moles().values().removeIf(v -> v.equals(co.id()));
        store.moles().keySet().removeIf(k -> co.isMember(k));
        openStorages.remove(co.id());
        if (plugin.market() != null) {
            plugin.market().handleDisband(co); // the equity registry entry dies with the company (19.2)
        }
        companies.remove(co.id());
        if (shared != null) {
            // Dissolution is structural and executes on the owner: the
            // shared records die with the company (20.4).
            shared.delete(com.argutus.companies.store.SharedRecordStore.Kind.LISTING, co.id());
            shared.delete(com.argutus.companies.store.SharedRecordStore.Kind.COMPANY, co.id());
            if (bookSync != null) {
                bookSync.forgetCompany(co.id());
            }
        }
        save();
        CompanyEvents.dissolved(plugin, co, actorName, how);
    }

    /**
     * Admin dissolution (1.3.16 fix wave, L5): the admin path is a
     * structural act like every other dissolution - on a company
     * owned by the other server it FILES (via=admin, so the owner's
     * drain executes it directly, console actors included) instead
     * of dissolving a cached local copy the peer would resurrect.
     */
    public String disbandByAdmin(Player actor, Company co, String actorName) {
        Map<String, String> extra = new java.util.TreeMap<>();
        extra.put("via", "admin");
        extra.put("actor-name", actorName == null ? "console" : actorName);
        String gate = structuralGate(actor, co, "disband", extra);
        if (gate != null) {
            return gate;
        }
        disbandCompany(co, "disbanded by an admin", actorName == null ? "console" : actorName);
        return null;
    }

    /**
     * The player-facing disband (pre-deploy NEW-1): the CEO gate the
     * text leg enforces at execution lives here, so every leg that
     * dissolves a company at a player's hand passes it at the act —
     * a role change between a screen rendering and its confirm is
     * honoured. Internal dissolutions (nationalize, debt buyout,
     * admin) call disbandCompany directly and are gated by their own
     * paths. Returns an error string, or null once disbanded.
     */
    public String disbandByCeo(Player actor, Company co) {
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO can disband the company.";
        }
        String gate = structuralGate(actor, co, "disband");
        if (gate != null) {
            return gate;
        }
        disbandCompany(co, "disbanded by its CEO", actor.getName());
        return null;
    }

    public Map<UUID, Invite> invites() {
        return invites;
    }

    public String invite(Player inviter, Company co, Player target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        Role role = co.roleOf(inviter.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can hire.";
        }
        if (companyOf(target.getUniqueId()) != null) {
            return target.getName() + " already belongs to a company.";
        }
        if (sharedCompanyOf(target.getUniqueId()) != null) {
            // 20.4.1: the one-company rule is judged against the SHARED
            // records - a membership written by the other server counts.
            return target.getName() + " already belongs to a company (on the unified book).";
        }
        Long cooldown = co.rejoinCooldowns().get(target.getUniqueId());
        if (cooldown != null && cooldown > System.currentTimeMillis()) {
            return target.getName() + " cannot rejoin " + co.name() + " yet (fired-striker cooldown).";
        }
        invites.put(target.getUniqueId(), new Invite(co.id(), System.currentTimeMillis() + 300_000));
        msg(target, inviter.getName() + " invited you to join " + co.name() + ". /company accept to join.");
        return null;
    }

    public String acceptInvite(Player player) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        Invite invite = invites.remove(player.getUniqueId());
        if (invite == null || invite.expires < System.currentTimeMillis()) {
            return "You have no pending company invite.";
        }
        Company co = byId(invite.companyId);
        if (co == null) {
            return "That company no longer exists.";
        }
        refreshCompany(co);
        if (companyOf(player.getUniqueId()) != null) {
            return "You already belong to a company.";
        }
        Company sharedCo = sharedCompanyOf(player.getUniqueId());
        if (sharedCo != null && !sharedCo.id().equals(co.id())) {
            // 20.4.1 (L1): hired on the other server since this server
            // last reconciled - the shared book wins the judgment.
            return "You already belong to a company (on the unified book). Leave it first.";
        }
        if (sharedCo != null) {
            // Already a member of THIS company on the book (hired from
            // the other server): mirror it locally and be done.
            membership.put(player.getUniqueId(), co.id());
            return "You are already a member of " + co.name() + " (joined on the other server).";
        }
        co.employees().put(player.getUniqueId(), System.currentTimeMillis());
        membership.put(player.getUniqueId(), co.id());
        announce(co, player.getName() + " joined the company.");
        save();
        return null;
    }

    public String leave(Player player) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        Company co = companyOf(player.getUniqueId());
        if (co == null) {
            return "You do not belong to a company.";
        }
        if (co.roleOf(player.getUniqueId()) == Role.CEO) {
            return "The CEO cannot leave - appoint a successor via pushout or disband the company.";
        }
        removeMember(co, player.getUniqueId());
        announce(co, player.getName() + " left the company.");
        save();
        return null;
    }

    public void removeMember(Company co, UUID member) {
        co.board().remove(member);
        co.employees().remove(member);
        co.pushoutVotes().remove(member);
        co.strikeVotes().remove(member);
        co.strikers().remove(member);
        membership.remove(member);
        store.moles().remove(member);
    }

    public String fire(Player actor, Company co, Player target) {
        return fire(actor, co, target.getUniqueId());
    }

    /**
     * Fire by record (GUI-flow fix wave 1.3.10, audit L2): the act
     * never needed the target online — it reads roles and rewrites
     * membership records — so the GUI member screen can fire an
     * OFFLINE member through this overload instead of silently
     * no-opping on an online-only dispatch. NAMED CHOICE: offline
     * member actions ACT on the record (the safer direction is not
     * refusal — a CEO who cannot fire an absent employee has no
     * management path at all, and the record is the whole state).
     */
    public String fire(Player actor, Company co, UUID targetId) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        Role role = co.roleOf(actor.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can fire.";
        }
        Role targetRole = co.roleOf(targetId);
        if (targetRole == null) {
            return playerName(targetId) + " is not in your company.";
        }
        if (targetRole == Role.CEO) {
            return "The CEO cannot be fired - that's what a board pushout is for.";
        }
        if (targetRole == Role.BOARD && role != Role.CEO) {
            return "Only the CEO can fire a board member.";
        }
        boolean wasStriker = co.strikers().contains(targetId);
        removeMember(co, targetId);
        if (wasStriker) {
            long days = plugin.getConfig().getLong("strike.rejoin-cooldown-days", 7);
            co.rejoinCooldowns().put(targetId, System.currentTimeMillis() + days * 86_400_000L);
        }
        announce(co, playerName(targetId) + " was fired from the company.");
        save();
        return null;
    }

    public String boardAdd(Player actor, Company co, Player target) {
        return boardAdd(actor, co, target.getUniqueId());
    }

    /** Appoint to the board by record (1.3.10, audit L2) — see fire's note. */
    public String boardAdd(Player actor, Company co, UUID targetId) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO appoints the board.";
        }
        if (!co.employees().containsKey(targetId)) {
            return playerName(targetId) + " must be an employee of the company first.";
        }
        int cap = plugin.getConfig().getInt("company.board-cap", 5);
        if (co.board().size() >= cap) {
            return "The board is full (" + cap + " seats).";
        }
        co.employees().remove(targetId);
        co.board().add(targetId);
        announce(co, playerName(targetId) + " was appointed to the board.");
        save();
        return null;
    }

    public String boardRemove(Player actor, Company co, Player target) {
        return boardRemove(actor, co, target.getUniqueId());
    }

    /** Remove from the board by record (1.3.10, audit L2) — see fire's note. */
    public String boardRemove(Player actor, Company co, UUID targetId) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO can remove board members.";
        }
        if (!co.board().remove(targetId)) {
            return playerName(targetId) + " is not on the board.";
        }
        co.employees().put(targetId, System.currentTimeMillis());
        announce(co, playerName(targetId) + " was removed from the board.");
        save();
        return null;
    }

    // ---------- treasury moves ----------

    public String depositToTreasury(Player player, Company co, double amount) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // before the wallet is touched (20.10)
        }
        if (!withdraw(player.getUniqueId(), amount)) {
            return "You cannot afford " + money(amount) + ".";
        }
        co.treasuryDeposit(amount);
        if (plugin.market() != null) {
            plugin.market().noteCapitalFlow(co.id(), amount); // owner cash in is capital, not earnings (19.5)
        }
        save();
        return null;
    }

    public String withdrawFromTreasury(Player player, Company co, double amount) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        Role role = co.roleOf(player.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can withdraw from the treasury.";
        }
        if (!co.treasuryWithdraw(amount)) {
            return "The treasury cannot cover " + money(amount) + ".";
        }
        deposit(player.getUniqueId(), amount);
        if (plugin.market() != null) {
            plugin.market().noteCapitalFlow(co.id(), -amount); // owner cash out is capital, not an operating loss (19.5)
        }
        save();
        return null;
    }

    // ---------- land & tenancy (SPEC sections 2, 3) ----------

    public String claim(Player player, Company co) {
        refreshCompany(co);
        Role role = co.roleOf(player.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can claim land.";
        }
        if (co.inDebt()) {
            return "The company is in debt - claims are frozen until the debt is paid.";
        }
        if (co.expansionFrozen()) {
            return "Expansion is frozen (failed Technocracy audit).";
        }
        String key = chunkKey(player.getLocation());
        Company existing = companyAt(key);
        if (existing != null) {
            return existing == co ? "Your company already claims this chunk." : "This chunk is claimed by " + existing.name() + ".";
        }
        if (co.claims().size() >= claimCap(co)) {
            return "Claim cap reached (" + claimCap(co) + " at tier " + tierOf(co) + ").";
        }
        // Territory rules.
        FactionsHook.FactionInfo landlord = factions == null ? null
                : factions.claimOwnerAt(player.getLocation(), player.getUniqueId());
        UUID landlordId = landlord == null ? null : landlord.id();
        String landlordGov = landlord == null ? null : landlord.governmentId();
        boolean isFirstClaim = co.claims().isEmpty();
        if (landlord != null) {
            boolean anarchist = "anarchist".equalsIgnoreCase(landlordGov);
            if (!anarchist && !co.tenancyGrants().contains(landlordId)) {
                return "This land belongs to " + landlord.name() + " - you need their tenancy permission first "
                        + "(their leadership: /company tenancy grant " + co.name() + ").";
            }
            // Monopoly: a rival of your industry holding this faction's monopoly blocks you.
            for (Company other : companies.values()) {
                if (other != co && other.monopolyFaction() != null && other.monopolyFaction().equals(landlordId)
                        && other.monopolyExpiresAt() > System.currentTimeMillis()
                        && co.industry() != null && co.industry().equals(other.monopolyIndustry())) {
                    return other.name() + " holds " + landlord.name() + "'s monopoly for your industry here.";
                }
            }
            // Section 21: the first claim IS the incorporation - the HQ
            // designation is judged on the government x relation matrix
            // (this supersedes the old climate charter-only check, whose
            // Fascist/Monarchy rows the matrix reproduces, and adds the
            // STATE exemption + the tenancy-instrument governments).
            if (isFirstClaim) {
                String hqRefusal = hqDesignationRefusal(co, landlord);
                if (hqRefusal != null) {
                    return hqRefusal;
                }
            }
        }
        double cost = plugin.getConfig().getDouble("land.claim-cost", 25);
        if (landlord != null && co.vassalOf() != null && co.vassalOf().equals(landlordId)) {
            cost *= climateOf(landlordGov).claimCostFactor(); // Feudal land grant for vassals
        }
        if (cost > 0 && crossServerDegraded()) {
            // The claim itself is local-physical (20.4) and may run
            // degraded - but its price is a charge on the SHARED
            // treasury, and that charge is refused degraded (20.10).
            return com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL;
        }
        if (cost > 0 && !co.treasuryWithdraw(cost)) {
            return "The treasury cannot cover the claim cost (" + money(cost) + ").";
        }
        if (cost > 0 && landlord != null) {
            // SPEC 25: the claim price on a landlord's land goes to
            // the landlord; failed deposit refunds the company.
            if (factions == null || !factions.treasuryDeposit(landlordId, cost)) {
                co.treasuryDeposit(cost);
                plugin.getLogger().warning("Claim-cost deposit of " + money(cost) + " to landlord "
                        + landlord.name() + " failed - refunded to " + co.name() + " (SPEC 25).");
            } else {
                announce(co, "Claim cost " + money(cost) + " paid to " + landlord.name() + " treasury.");
            }
        } else if (cost > 0) {
            // SPEC 26: a wilderness claim has no landlord - the price
            // goes to the HQ jurisdiction if the company has one, else
            // endows the company's public-works fund. Never burned.
            String recipient = creditJurisdictionOrEndowment(co, cost, "wilderness claim cost");
            announce(co, "Wilderness claim cost " + money(cost) + " paid to " + recipient + ".");
        }
        co.claims().add(key);
        if (landlordId != null) {
            co.claimLandlords().put(key, landlordId);
        }
        if (isFirstClaim) {
            co.setHqKey(key);
            Location loc = player.getLocation();
            co.setHome(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
            announce(co, "HQ established. The company is incorporated"
                    + (landlord != null ? " in the territory of " + landlord.name() : " in the wilderness") + ".");
        } else {
            announce(co, "Claimed a new chunk of company land (" + co.claims().size() + " total).");
        }
        save();
        if (isFirstClaim) {
            // J2: the anchor landed HERE - if the record's owner is
            // the peer, file the transfer for the old owner to execute.
            fileHqMoveIfOwnerElsewhere(co, landlordId);
        }
        return null;
    }

    public String unclaim(Player player, Company co) {
        Role role = co.roleOf(player.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can unclaim land.";
        }
        String key = chunkKey(player.getLocation());
        if (!co.claims().remove(key)) {
            return "Your company does not claim this chunk.";
        }
        co.claimLandlords().remove(key);
        co.evictionDeadlines().remove(key);
        if (key.equals(co.hqKey())) {
            String next = co.claims().isEmpty() ? null : co.claims().iterator().next();
            co.setHqKey(next);
            if (next == null) {
                co.clearHome();
            }
            announce(co, "The HQ claim was released" + (next == null ? " - the company has no HQ." : " - HQ moved to another claim."));
        } else {
            announce(co, "Released a chunk of company land (" + co.claims().size() + " remain).");
        }
        save();
        return null;
    }

    public String setHq(Player player, Company co) {
        // N1: an HQ move is a shared-record act (J2/J9 re-home) - in
        // degraded mode it refuses like its sibling acts instead of
        // landing on the local copy and being silently converged
        // away by resyncAfterRecovery.
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(player.getUniqueId()) != Role.CEO) {
            return "Only the CEO can move the HQ (re-incorporating is a CEO decision).";
        }
        String key = chunkKey(player.getLocation());
        if (!co.claims().contains(key)) {
            return "Stand in one of your company's claims to make it the HQ.";
        }
        UUID landlordId = co.claimLandlords().get(key);
        if (landlordId != null && factions != null) {
            // Section 21: relocation is a fresh designation - judged on
            // the same government x relation matrix as incorporation.
            FactionsHook.FactionInfo landlord = factions.byId(landlordId, player.getUniqueId());
            String hqRefusal = hqDesignationRefusal(co, landlord);
            if (hqRefusal != null) {
                return hqRefusal;
            }
        }
        if (shared != null) {
            // J2 (20.4): an HQ move is structural - the transfer is a
            // write the OLD owner executes before the anchor lands.
            // Owned by the peer: file it (with the re-homing
            // candidate) and land nothing yet.
            Company fresh = freshCompany(co.id());
            String owner = fresh != null && fresh.ownerServer() != null && !fresh.ownerServer().isEmpty()
                    ? fresh.ownerServer() : shared.serverId();
            if (!owner.equals(shared.serverId())) {
                Map<String, String> extra = new java.util.TreeMap<>();
                extra.put("hq-server", shared.serverId());
                if (landlordId != null) {
                    extra.put("home-faction", landlordId.toString());
                }
                String gate = structuralGate(player, co, "hq-move", extra);
                if (gate != null) {
                    return gate;
                }
            }
        }
        co.setHqKey(key);
        Location loc = player.getLocation();
        co.setHome(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
        if (shared != null
                && com.argutus.companies.logic.CrossServerMath.hqMoveRehomes(co.homeFaction(), landlordId)) {
            // J9 (20.5): re-incorporation - an HQ move into a DIFFERENT
            // faction's territory rewrites the home faction. Same
            // faction and wilderness moves never do.
            co.setHomeFaction(landlordId);
        }
        announce(co, "The HQ has moved. The company now answers to "
                + (landlordId == null ? "no state (wilderness)" : "the government of its new home territory") + ".");
        save();
        return null;
    }

    public String setHome(Player player, Company co) {
        if (co.roleOf(player.getUniqueId()) != Role.CEO) {
            return "Only the CEO sets the company home.";
        }
        if (co.hqKey() == null || !co.hqKey().equals(chunkKey(player.getLocation()))) {
            return "Stand in the HQ claim to set the company home.";
        }
        Location loc = player.getLocation();
        co.setHome(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
        save();
        return null;
    }

    public String homeTeleport(Player player, Company co) {
        if (!co.hasHome()) {
            return "Your company has no home set (the CEO sets it at the HQ).";
        }
        long cooldownMs = plugin.getConfig().getLong("perks.home-cooldown-seconds", 60) * 1000L;
        Long last = homeCooldowns.get(player.getUniqueId());
        long now = System.currentTimeMillis();
        if (last != null && now - last < cooldownMs) {
            return "Company home is on cooldown (" + ((cooldownMs - (now - last)) / 1000) + "s).";
        }
        World world = Bukkit.getWorld(co.homeWorld());
        if (world == null) {
            return "The HQ world is not loaded.";
        }
        player.teleport(new Location(world, co.homeX(), co.homeY(), co.homeZ(), co.homeYaw(), co.homePitch()));
        homeCooldowns.put(player.getUniqueId(), now);
        return null;
    }

    /** Faction leadership grants tenancy: companies may hold land in their territory. */
    public String tenancyGrant(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo mine = factions == null ? null : factions.factionOf(actor.getUniqueId());
        if (mine == null) {
            return "You are not in a faction.";
        }
        if (mine.rankLevelOfCaller() < 2) {
            return "Only faction leadership (Officer+) can grant tenancy.";
        }
        if (!target.tenancyGrants().add(mine.id())) {
            return target.name() + " already has your tenancy permission.";
        }
        // A fresh grant also clears any running eviction under this faction.
        target.evictionDeadlines().entrySet().removeIf(e -> mine.id().equals(target.claimLandlords().get(e.getKey())));
        save();
        announce(target, mine.name() + " granted your company tenancy permission in its territory.");
        return null;
    }

    public String tenancyRevoke(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo mine = factions == null ? null : factions.factionOf(actor.getUniqueId());
        if (mine == null) {
            return "You are not in a faction.";
        }
        if (mine.rankLevelOfCaller() < 2) {
            return "Only faction leadership (Officer+) can revoke tenancy.";
        }
        if (!target.tenancyGrants().remove(mine.id())) {
            return target.name() + " does not hold your tenancy permission.";
        }
        long graceMs = plugin.getConfig().getLong("tenancy.grace-days", 7) * 86_400_000L;
        long deadline = System.currentTimeMillis() + graceMs;
        int affected = 0;
        for (Map.Entry<String, UUID> e : target.claimLandlords().entrySet()) {
            if (mine.id().equals(e.getValue())) {
                target.evictionDeadlines().put(e.getKey(), deadline);
                affected++;
            }
        }
        save();
        if (affected > 0) {
            announce(target, mine.name() + " revoked your tenancy - " + affected
                    + " claim(s) must wind down within the grace period.");
            CompanyEvents.evicted(plugin, target, mine.name());
        }
        return null;
    }

    /**
     * Minute-tick land maintenance: eviction deadlines lapse claims, and
     * territory changing hands resets tenancy deals (SPEC section 3).
     */
    public void landTick() {
        long now = System.currentTimeMillis();
        boolean dirty = false;
        for (Company co : new ArrayList<>(companies.values())) {
            // Territory transfer poll.
            if (factions != null) {
                for (String key : new ArrayList<>(co.claims())) {
                    UUID recorded = co.claimLandlords().get(key);
                    Location center = chunkCenter(key);
                    if (center == null) {
                        continue;
                    }
                    FactionsHook.FactionInfo current = factions.claimOwnerAt(center, null);
                    UUID currentId = current == null ? null : current.id();
                    if (recorded == null && currentId == null) {
                        continue;
                    }
                    if (recorded != null && recorded.equals(currentId)) {
                        continue;
                    }
                    // Ownership changed under this claim.
                    if (currentId == null) {
                        co.claimLandlords().remove(key);
                        co.evictionDeadlines().remove(key);
                        dirty = true;
                    } else if (co.tenancyGrants().contains(currentId)
                            || "anarchist".equalsIgnoreCase(current.governmentId())) {
                        co.claimLandlords().put(key, currentId);
                        co.evictionDeadlines().remove(key);
                        dirty = true;
                    } else {
                        co.claimLandlords().put(key, currentId);
                        long graceMs = plugin.getConfig().getLong("tenancy.grace-days", 7) * 86_400_000L;
                        co.evictionDeadlines().put(key, now + graceMs);
                        announce(co, "The territory under one of your claims changed hands - "
                                + "the new owner has not granted tenancy. Grace period running.");
                        dirty = true;
                    }
                }
            }
            // Eviction deadlines.
            for (Map.Entry<String, Long> e : new ArrayList<>(co.evictionDeadlines().entrySet())) {
                if (e.getValue() <= now && co.claims().remove(e.getKey())) {
                    co.claimLandlords().remove(e.getKey());
                    co.evictionDeadlines().remove(e.getKey());
                    if (e.getKey().equals(co.hqKey())) {
                        String next = co.claims().isEmpty() ? null : co.claims().iterator().next();
                        co.setHqKey(next);
                        if (next == null) {
                            co.clearHome();
                        }
                    }
                    announce(co, "An evicted claim has lapsed back to its landlord.");
                    dirty = true;
                }
            }
            // Monopoly expiry.
            if (co.monopolyFaction() != null && co.monopolyExpiresAt() <= now) {
                co.clearMonopoly();
                announce(co, "Your trade monopoly has expired.");
                dirty = true;
            }
        }
        if (dirty) {
            save();
        }
    }

    // ---------- daily upkeep & payday (SPEC sections 2, 8, 12) ----------

    public ZoneId zone() {
        return ZoneId.of(plugin.getConfig().getString("timezone", "America/Detroit"));
    }

    /** Called every minute by the main class; fires the daily upkeep once per Detroit date after upkeep-time. */
    public void dailyTick() {
        if (crossServerDegraded()) {
            // 20.10: the cycles charge the shared treasury - degraded
            // they WAIT (the stamps stay untouched, so both cycles
            // run on recovery). Nothing is written to a local book.
            return;
        }
        ZonedDateTime now = ZonedDateTime.now(zone());
        LocalTime upkeepTime = LocalTime.parse(plugin.getConfig().getString("upkeep-time", "04:00"));
        String today = LocalDate.now(zone()).toString();
        if (now.toLocalTime().isAfter(upkeepTime) && !today.equals(store.lastUpkeepDate())) {
            store.setLastUpkeepDate(today);
            runUpkeep();
            save();
        }
        long intervalMs = plugin.getConfig().getLong("payday.interval-hours", 24) * 3_600_000L;
        if (System.currentTimeMillis() - store.lastPaydayAt() >= intervalMs) {
            store.setLastPaydayAt(System.currentTimeMillis());
            runPayday();
            save();
        }
    }

    public void runUpkeep() {
        double perChunk = plugin.getConfig().getDouble("land.upkeep-per-chunk", 2);
        for (Company co : companies.values()) {
            // J15 (20.7): claim upkeep is run by the server HOLDING
            // the claims, for its own claims only. co.claims() is
            // this server's physical slice, so a company with no
            // claims here is charged nothing here - the peer charges
            // for ITS claims against the same shared treasury, and
            // the write-through in save() lands both on the one book.
            if (shared != null && co.claims().isEmpty()) {
                continue;
            }
            double due = 0;
            // SPEC 25 (no burned money): upkeep + tribute owed on a
            // landlord's land is paid TO that landlord. SPEC 26: the
            // wilderness slice routes to the HQ jurisdiction, else the
            // company's endowment fund - no slice is burned.
            Map<UUID, Double> owedToLandlord = new HashMap<>();
            double wildernessDue = 0;
            Map<UUID, Integer> claimsPerLandlord = new HashMap<>();
            // 1.3.13 (quality pass): a landlord's government is resolved
            // ONCE per company per upkeep run, not once per claim plus
            // once more for tribute. factions.byId is a reflective call
            // into ArgutusFactions that also builds a FactionInfo per
            // call; a government cannot change mid-run (single main
            // thread), so the cached value is the value every repeated
            // call would have returned. Null govs are cached too
            // (containsKey distinguishes "resolved to null" from
            // "not resolved yet").
            Map<UUID, String> govByLandlord = new HashMap<>();
            for (String key : co.claims()) {
                UUID landlordId = co.claimLandlords().get(key);
                String gov = null;
                if (landlordId != null && factions != null) {
                    if (!govByLandlord.containsKey(landlordId)) {
                        FactionsHook.FactionInfo landlord = factions.byId(landlordId, null);
                        govByLandlord.put(landlordId, landlord == null ? null : landlord.governmentId());
                    }
                    gov = govByLandlord.get(landlordId);
                    claimsPerLandlord.merge(landlordId, 1, Integer::sum);
                }
                double claimDue = UpkeepMath.claimUpkeep(perChunk, climateOf(gov).upkeepSubsidy());
                due += claimDue;
                if (landlordId != null) {
                    owedToLandlord.merge(landlordId, claimDue, Double::sum);
                } else {
                    wildernessDue += claimDue;
                }
            }
            for (Map.Entry<UUID, Integer> e : claimsPerLandlord.entrySet()) {
                double tribute = UpkeepMath.tribute(e.getValue(),
                        climateOf(govByLandlord.get(e.getKey())).tributePerClaim());
                due += tribute;
                owedToLandlord.merge(e.getKey(), tribute, Double::sum);
            }
            due = UpkeepMath.totalDue(due, 0);
            if (due <= 0) {
                continue;
            }
            double paid = Math.min(due, co.treasury());
            // SPEC 26: every slice names its creditor key up front -
            // landlords by faction, the wilderness slice by HQ
            // jurisdiction (or the endowment fund with no jurisdiction).
            Map<String, Double> owedByCreditor = new HashMap<>();
            owedToLandlord.forEach((id, amt) -> owedByCreditor.merge(
                    com.argutus.companies.logic.RouteAllSinksMath.factionKey(id), amt, Double::sum));
            if (wildernessDue > 0) {
                FactionsHook.FactionInfo jurisdiction = jurisdictionOf(co);
                String key = jurisdiction == null
                        ? com.argutus.companies.logic.RouteAllSinksMath.ENDOWMENT_KEY
                        : com.argutus.companies.logic.RouteAllSinksMath.factionKey(jurisdiction.id());
                owedByCreditor.merge(key, wildernessDue, Double::sum);
            }
            if (co.treasuryCanAfford(due)) {
                co.treasuryWithdraw(due);
            } else {
                double shortfall = due - co.treasury();
                co.setTreasury(0);
                boolean newly = !co.inDebt();
                co.setDebt(co.debt() + shortfall);
                if (newly) {
                    co.setDebtSince(System.currentTimeMillis());
                }
                // SPEC 26: the unpaid slice is owed TO the same
                // creditors, tracked additively for repayment/buyout.
                com.argutus.companies.logic.RouteAllSinksMath.allocateProRata(owedByCreditor, shortfall)
                        .forEach((k, v) -> co.debtCreditors().merge(k, v, Double::sum));
                announce(co, "Upkeep of " + money(due) + " could not be fully paid - the company is now "
                        + money(co.debt()) + " in debt (owed to its landlords/jurisdiction). "
                        + "Claims are frozen; a rival may buy the debt.");
            }
            // Creditor slices of what was actually paid (exact pro-rata
            // on shortfall, debit == credits); a failed deposit refunds
            // the company, never destroyed (SPEC 25/26, LOW-6 pattern).
            if (paid > 0 && due > 0) {
                java.util.List<String> parts = new java.util.ArrayList<>();
                for (Map.Entry<String, Double> e : com.argutus.companies.logic.RouteAllSinksMath
                        .allocateProRata(owedByCreditor, paid).entrySet()) {
                    double slice = e.getValue();
                    if (!creditCreditor(co, e.getKey(), slice)) {
                        co.treasuryDeposit(slice);
                        plugin.getLogger().warning("Upkeep/tribute credit of " + money(slice)
                                + " to " + creditorLabel(co, e.getKey()) + " failed - refunded to "
                                + co.name() + " (SPEC 26).");
                        continue;
                    }
                    parts.add(money(slice) + " to " + creditorLabel(co, e.getKey()));
                }
                if (!parts.isEmpty()) {
                    announce(co, "Upkeep/tribute paid: " + String.join(", ", parts) + ".");
                }
            }
        }
    }

    public void runPayday() {
        long intervalMs = plugin.getConfig().getLong("payday.interval-hours", 24) * 3_600_000L;
        for (Company co : companies.values()) {
            if (shared != null) {
                // J15 (20.7, L3): payday is OWNER-run per company -
                // the peer runs payday for ITS companies, never this
                // one twice. The record's own last-payday stamp is
                // the second lock: even if ownership moved between
                // the two servers' gates, a company paid inside the
                // interval is not paid again.
                if (!ownsCycle(co)) {
                    continue;
                }
                if (!com.argutus.companies.logic.CrossServerMath.paydayDue(
                        co.lastPaydayAt(), System.currentTimeMillis(), intervalMs)) {
                    continue;
                }
            }
            if (co.wage() <= 0) {
                continue;
            }
            if (co.striking()) {
                continue; // wages are the strikers' leverage; settlement resolves pay
            }
            Set<UUID> members = co.allMembers();
            double total = co.wage() * members.size();
            if (co.treasuryCanAfford(total)) {
                co.treasuryWithdraw(total);
                for (UUID member : members) {
                    deposit(member, co.wage());
                    // Court-ordered wage garnishment (SPEC 18.6, R10 floor):
                    // the wage lands first, then the court's share is drawn.
                    if (bank != null) {
                        bank.applyGarnishment(member, co.wage());
                    }
                }
                if (co.unpaidWages()) {
                    co.setUnpaidWages(false);
                }
                co.setLastPaydayAt(System.currentTimeMillis());
                // Mole intel: employees secretly loyal elsewhere leak a snapshot.
                if (plugin.getConfig().getBoolean("espionage.mole-intel-paydays", true)) {
                    for (UUID employee : co.employees().keySet()) {
                        UUID home = store.moles().get(employee);
                        Company homeCo = home == null ? null : byId(home);
                        if (homeCo != null) {
                            Player ceo = Bukkit.getPlayer(homeCo.ceo());
                            if (ceo != null) {
                                msg(ceo, "Your mole inside " + co.name() + " reports: treasury "
                                        + money(co.treasury()) + ", claims " + co.claims().size()
                                        + ", members " + co.memberCount() + ".");
                            }
                        }
                    }
                }
            } else {
                if (!co.unpaidWages()) {
                    co.setUnpaidWages(true);
                    announce(co, "Payday failed - the treasury cannot cover wages. The crew may call a strike.");
                }
            }
        }
    }

    // ---------- board pushout (SPEC section 4) ----------

    public String pushoutCall(Player caller, Company co, Player candidate) {
        return pushoutCall(caller, co, candidate.getUniqueId());
    }

    /** Call a pushout by record (1.3.10, audit L2) — see fire's note. */
    public String pushoutCall(Player caller, Company co, UUID candidateId) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(caller.getUniqueId()) != Role.BOARD) {
            return "Only board members can call a pushout.";
        }
        if (co.pushoutActive()) {
            return "A pushout vote is already running.";
        }
        long cooldownMs = plugin.getConfig().getLong("pushout.cooldown-days", 7) * 86_400_000L;
        if (System.currentTimeMillis() - co.lastPushoutAt() < cooldownMs) {
            return "Pushout votes are on cooldown for this company.";
        }
        if (!co.board().contains(candidateId)) {
            return "The successor must be a board member.";
        }
        long hours = plugin.getConfig().getLong("pushout.vote-hours", 24);
        co.setPushoutCandidate(candidateId);
        co.pushoutVotes().clear();
        co.pushoutVotes().add(caller.getUniqueId());
        co.setPushoutEndsAt(System.currentTimeMillis() + hours * 3_600_000L);
        announce(co, "A board pushout has been called: " + playerName(candidateId)
                + " to replace the CEO. Board members: /company pushout vote");
        save();
        checkPushout(co);
        return null;
    }

    public String pushoutVote(Player voter, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (!co.pushoutActive()) {
            return "No pushout vote is running.";
        }
        if (co.roleOf(voter.getUniqueId()) != Role.BOARD) {
            return "Only board members vote in a pushout.";
        }
        co.pushoutVotes().add(voter.getUniqueId());
        announce(co, voter.getName() + " voted in the pushout (" + co.pushoutVotes().size()
                + "/" + VoteMath.majorityOf(co.board().size()) + " needed).");
        save();
        checkPushout(co);
        return null;
    }

    /** Resolve the pushout if it has passed or expired. Called from votes and the minute tick. */
    public void checkPushout(Company co) {
        if (crossServerDegraded()) {
            return; // installing a CEO is a book write (J3): it waits out degraded mode
        }
        if (!co.pushoutActive()) {
            return;
        }
        boolean passed = VoteMath.passes(co.pushoutVotes().size(), co.board().size());
        boolean expired = System.currentTimeMillis() >= co.pushoutEndsAt();
        boolean allIn = co.pushoutVotes().size() >= co.board().size();
        if (!passed && !expired && !allIn) {
            return;
        }
        UUID candidate = co.pushoutCandidate();
        co.setPushoutCandidate(null);
        co.pushoutVotes().clear();
        co.setPushoutEndsAt(0);
        co.setLastPushoutAt(System.currentTimeMillis());
        if (passed && candidate != null && co.board().contains(candidate)) {
            UUID oldCeo = co.ceo();
            co.board().remove(candidate);
            co.setCeo(candidate);
            co.employees().put(oldCeo, System.currentTimeMillis());
            membership.put(candidate, co.id());
            membership.put(oldCeo, co.id());
            announce(co, "The pushout passed: " + playerName(candidate) + " is the new CEO. "
                    + playerName(oldCeo) + " drops to employee.");
            CompanyEvents.pushout(plugin, co, playerName(candidate));
        } else {
            announce(co, "The pushout failed - the CEO keeps the chair.");
        }
        save();
    }

    // ---------- strikes (SPEC section 9) ----------

    public double strikeDemand(Company co) {
        double base = Math.max(co.wage(), 25);
        int mult = plugin.getConfig().getInt("strike.settlement-wages", 3);
        return base * Math.max(1, co.strikers().size()) * mult;
    }

    public String strikeCall(Player caller, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(caller.getUniqueId()) != Role.EMPLOYEE) {
            return "Only employees (not board, not the CEO) can call a strike.";
        }
        if (co.striking()) {
            return "Your company is already on strike.";
        }
        if (!co.unpaidWages() && co.wage() > 0) {
            return "Wages are being paid - a strike needs a grievance (missed payday). "
                    + "If the CEO set no wage at all, that's the grievance: /company strike call works when wage is 0 too.";
        }
        co.strikeVotes().add(caller.getUniqueId());
        int employees = co.employees().size();
        if (VoteMath.passes(co.strikeVotes().size(), employees)) {
            co.setStriking(true);
            co.strikers().clear();
            co.strikers().addAll(co.strikeVotes());
            co.strikeVotes().clear();
            long hours = plugin.getConfig().getLong("strike.duration-hours", 48);
            co.setStrikeEndsAt(System.currentTimeMillis() + hours * 3_600_000L);
            announce(co, "The employees are ON STRIKE. Demand: " + money(strikeDemand(co))
                    + ". CEO/board: /company strike settle - or fire the strikers.");
            CompanyEvents.strikeStart(plugin, co);
        } else {
            announce(co, caller.getName() + " voted to strike (" + co.strikeVotes().size()
                    + "/" + VoteMath.majorityOf(employees) + " employees needed).");
        }
        save();
        return null;
    }

    public String strikeSettle(Player actor, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        Role role = co.roleOf(actor.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can settle a strike.";
        }
        if (!co.striking()) {
            return "No strike is running.";
        }
        double demand = strikeDemand(co);
        if (!co.treasuryWithdraw(demand)) {
            return "The treasury cannot cover the settlement (" + money(demand) + ").";
        }
        double each = co.strikers().isEmpty() ? 0 : demand / co.strikers().size();
        for (UUID striker : co.strikers()) {
            deposit(striker, each);
        }
        endStrike(co, "settled for " + money(demand));
        save();
        return null;
    }

    public String strikeFire(Player actor, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO can fire the strikers.";
        }
        if (!co.striking()) {
            return "No strike is running.";
        }
        List<UUID> fired = new ArrayList<>(co.strikers());
        long days = plugin.getConfig().getLong("strike.rejoin-cooldown-days", 7);
        for (UUID striker : fired) {
            removeMember(co, striker);
            co.rejoinCooldowns().put(striker, System.currentTimeMillis() + days * 86_400_000L);
            Player p = Bukkit.getPlayer(striker);
            if (p != null) {
                msg(p, "You were fired for striking. You cannot rejoin " + co.name() + " for " + days + " days.");
            }
        }
        endStrike(co, "strikers fired (" + fired.size() + ")");
        save();
        return null;
    }

    private void endStrike(Company co, String how) {
        co.setStriking(false);
        co.strikers().clear();
        co.strikeVotes().clear();
        co.setStrikeEndsAt(0);
        co.setUnpaidWages(false);
        announce(co, "The strike is over: " + how + ".");
        CompanyEvents.strikeEnd(plugin, co, how);
    }

    /** Minute tick: strike expiry = collapse. */
    public void strikeTick() {
        if (crossServerDegraded()) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Company co : companies.values()) {
            if (shared != null && !ownsCycle(co)) {
                continue; // strike timers are owner-run (20.7, J15)
            }
            if (co.striking() && co.strikeEndsAt() > 0 && now >= co.strikeEndsAt()) {
                endStrike(co, "collapsed - the demand was never met");
                save();
            }
        }
    }

    // ---------- debt & hostile takeover (SPEC section 8) ----------

    public String debtPay(Player player, Company co, double amount) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        Role role = co.roleOf(player.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board manage company debt.";
        }
        if (!co.inDebt()) {
            return "The company has no debt.";
        }
        double pay = Math.min(amount, co.debt());
        if (!co.treasuryWithdraw(pay)) {
            return "The treasury cannot cover " + money(pay) + " - deposit funds first.";
        }
        // SPEC 26: repayment goes TO the tracked creditors (landlords /
        // lender / jurisdiction / endowment), never burned. A failed
        // credit refunds the treasury and that debt slice stands.
        double credited = payDebtCreditors(co, pay, true);
        co.setDebt(Math.max(0, co.debt() - credited));
        if (!co.inDebt()) {
            co.debtCreditors().clear();
        }
        if (!co.inDebt()) {
            co.setDebtSince(0);
            announce(co, "The company debt is paid off - claims and bonuses are restored.");
        } else {
            announce(co, "Paid " + money(credited) + " of company debt (" + money(co.debt()) + " remains).");
        }
        save();
        return null;
    }

    /**
     * Buy a debtor company's debt. mode "seize" installs the named
     * appointee as CEO (subsidiary); mode "dissolve" winds it up and
     * transfers remaining assets to the buyer.
     */
    public String debtBuyout(Player buyer, Company target, String mode, Player appointee) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        if (!target.inDebt()) {
            return target.name() + " is not in debt.";
        }
        Company buyerCo = companyOf(buyer.getUniqueId());
        if (buyerCo != null) {
            refreshCompany(buyerCo);
        }
        FactionsHook.FactionInfo buyerFaction = factions == null ? null : factions.factionOf(buyer.getUniqueId());
        boolean viaCompany = buyerCo != null && buyerCo != target && buyerCo.roleOf(buyer.getUniqueId()) == Role.CEO;
        boolean viaFaction = buyerFaction != null && buyer.getUniqueId().equals(buyerFaction.leader())
                && target.claimLandlords().containsValue(buyerFaction.id());
        boolean viaWallet = buyerCo == null && buyerFaction == null;
        if (!viaCompany && !viaFaction && !viaWallet) {
            return "You must act as a rival company's CEO, the landlord faction's leader, or an independent buyer.";
        }
        // Validate the seize appointee BEFORE any money moves.
        if ("seize".equalsIgnoreCase(mode)) {
            if (appointee == null) {
                return "Name an appointee to install as CEO: /company debt buyout " + target.name() + " seize <player>";
            }
            Company appointeeCo = companyOf(appointee.getUniqueId());
            if (appointeeCo != null && appointeeCo != target) {
                return appointee.getName() + " already belongs to another company.";
            }
            Company appointeeShared = sharedCompanyOf(appointee.getUniqueId());
            if (appointeeShared != null && !appointeeShared.id().equals(target.id())) {
                return appointee.getName() + " already belongs to another company (on the unified book).";
            }
        }
        double price = target.debt();
        if (viaCompany) {
            if (!buyerCo.treasuryWithdraw(price)) {
                return "Your company's treasury cannot cover the debt (" + money(price) + ").";
            }
        } else if (viaFaction) {
            if (!factions.treasuryWithdraw(buyerFaction.id(), price)) {
                return "Your faction's treasury cannot cover the debt (" + money(price) + ").";
            }
        } else if (!withdraw(buyer.getUniqueId(), price)) {
            return "You cannot cover the debt (" + money(price) + ").";
        }
        String buyerLabel = viaCompany ? buyerCo.name() : viaFaction ? buyerFaction.name() : buyer.getName();
        // SPEC 26: the buyout price settles the debt WITH its tracked
        // creditors (landlords/lender/jurisdiction/endowment) - the
        // buyer pays them, the debt dies. A failed credit queues in
        // the target's endowment fund, never burned.
        payDebtCreditors(target, price, false);
        target.debtCreditors().clear();
        target.setDebt(0);
        target.setDebtSince(0);
        if ("dissolve".equalsIgnoreCase(mode)) {
            double assets = target.treasury();
            target.setTreasury(0);
            if (viaCompany) {
                buyerCo.treasuryDeposit(assets);
            } else if (viaFaction) {
                factions.treasuryDeposit(buyerFaction.id(), assets);
            } else {
                deposit(buyer.getUniqueId(), assets);
            }
            CompanyEvents.debtBuyout(plugin, target, buyerLabel);
            // The dissolution leg is STRUCTURAL (20.4, L5): the money
            // legs above are transactional and settle on the unified
            // book either way, but the dissolution itself executes on
            // the owner - on the peer's company it files (via marker,
            // so the drain dissolves directly; the buyout already
            // authorized it) instead of dissolving a cached copy.
            Map<String, String> extra = new java.util.TreeMap<>();
            extra.put("via", "debt-buyout");
            String gate = structuralGate(buyer, target, "disband", extra);
            if (gate != null) {
                save(); // publish the settled money legs
                return gate + " The buyout is paid; the dissolution is filed.";
            }
            disbandCompany(target, "debt bought out by " + buyerLabel + " and dissolved", buyer.getName());
            return null;
        }
        // seize (appointee already validated above)
        UUID oldCeo = target.ceo();
        target.employees().remove(appointee.getUniqueId());
        target.board().remove(appointee.getUniqueId());
        target.setCeo(appointee.getUniqueId());
        target.employees().put(oldCeo, System.currentTimeMillis());
        membership.put(appointee.getUniqueId(), target.id());
        membership.put(oldCeo, target.id());
        if (viaCompany) {
            target.setParentCompany(buyerCo.id());
        } else if (viaFaction) {
            target.setOwnerFaction(buyerFaction.id());
        }
        announce(target, "Debt bought out by " + buyerLabel + ": " + appointee.getName()
                + " is installed as CEO. The company survives as a subsidiary.");
        CompanyEvents.debtBuyout(plugin, target, buyerLabel);
        CompanyEvents.takeover(plugin, target, buyerLabel);
        save();
        return null;
    }

    // ---------- industry (SPEC section 5) ----------

    public String setIndustry(Player actor, Company co, String jobId) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO sets the company's industry.";
        }
        if (!Industries.valid(jobId)) {
            return "Unknown industry. Options: miner, woodcutter, digger, farmer, fisher, hunter, banking.";
        }
        long cooldownMs = plugin.getConfig().getLong("industry.change-cooldown-days", 7) * 86_400_000L;
        if (co.industry() != null && System.currentTimeMillis() - co.industryChangedAt() < cooldownMs) {
            return "Industry changes are on cooldown for this company.";
        }
        co.setIndustry(jobId.toLowerCase());
        co.setIndustryChangedAt(System.currentTimeMillis());
        announce(co, "The company's industry is now " + Industries.byId(jobId).display() + ".");
        save();
        return null;
    }

    // ---------- contracts (SPEC section 6) ----------

    public Contract contractByShortId(String shortId) {
        for (Contract ct : contracts.values()) {
            if (ct.id().toString().startsWith(shortId.toLowerCase())) {
                return ct;
            }
        }
        return null;
    }

    public String postContract(Player poster, Contract.PosterType type, Contract.Kind kind,
                               String item, int amount, String description, double reward,
                               boolean openToIndividuals, long expiryHours) {
        // 1.3.15 guard rail: a DELIVERY contract for an item id that
        // cannot resolve to a real Bukkit material (e.g. "WOOL") could
        // never be delivered - refuse BEFORE any escrow moves, loudly:
        // the poster gets this error string (command + GUI both surface
        // postContract's return) and the refusal is logged naming the
        // item. The Contract constructor enforces the same rule as a
        // backstop for creation paths that bypass this method (the
        // NPCs reflective hook), so no record is created either way.
        if (kind == Contract.Kind.DELIVERY && !Contract.deliverableItem(item)) {
            plugin.getLogger().warning("Contract posting refused for "
                    + poster.getName() + ": " + Contract.unknownItemMessage(item));
            return Contract.unknownItemMessage(item) + " Contract not posted.";
        }
        if (reward <= 0) {
            return "The reward must be positive.";
        }
        if (crossServerDegraded()) {
            // Section 22: with the spine on, EVERY posting creates a
            // shared shard (before 1.3.19 only company postings
            // refused degraded, when the board was local and only
            // their escrow touched the shared book). A local-only
            // post would fork the unified board - refused (20.10).
            return com.argutus.companies.logic.CrossServerMath.DEGRADED_REFUSAL;
        }
        // One shared description limit for the GUI wizard and the text
        // post (SPEC 6 parity) — enforced here so no surface can exceed it.
        description = ContractMath.normalizeDescription(description);
        UUID posterId;
        String posterName;
        String posterGov = null;
        double fee = ContractMath.escrowFee(reward, plugin.getConfig().getDouble("contracts.escrow-fee-percent", 0));
        // SPEC 25: the escrow fee goes to the poster-jurisdiction
        // faction treasury (player: own faction; company: HQ faction;
        // faction poster: itself). No jurisdiction = fee waived,
        // never burned.
        FactionsHook.FactionInfo feeJurisdiction = null;
        if (fee > 0 && factions != null) {
            feeJurisdiction = switch (type) {
                case PLAYER -> factions.factionOf(poster.getUniqueId());
                case COMPANY -> {
                    Company pc = companyOf(poster.getUniqueId());
                    yield pc == null ? null : hqFaction(pc);
                }
                case FACTION -> factions.factionOf(poster.getUniqueId());
            };
            if (feeJurisdiction == null) {
                fee = 0;
            }
        } else if (fee > 0) {
            fee = 0;
        }
        switch (type) {
            case PLAYER -> {
                if (!withdraw(poster.getUniqueId(), reward + fee)) {
                    return "You cannot afford the escrow (" + money(reward + fee) + ").";
                }
                posterId = poster.getUniqueId();
                posterName = poster.getName();
            }
            case COMPANY -> {
                Company co = companyOf(poster.getUniqueId());
                if (co == null || co.roleOf(poster.getUniqueId()) != Role.CEO) {
                    return "Only a CEO can post a contract from the company treasury.";
                }
                if (!co.treasuryWithdraw(reward + fee)) {
                    return "The company treasury cannot cover the escrow.";
                }
                posterId = co.id();
                posterName = co.name();
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = factions == null ? null : factions.factionOf(poster.getUniqueId());
                if (f == null || !poster.getUniqueId().equals(f.leader())) {
                    return "Only a faction leader can post a state contract from the faction treasury.";
                }
                if (!factions.treasuryWithdraw(f.id(), reward + fee)) {
                    return "The faction treasury cannot cover the escrow.";
                }
                posterId = f.id();
                posterName = f.name();
                posterGov = f.governmentId();
            }
            default -> {
                return "Unknown poster type.";
            }
        }
        long hours = expiryHours > 0 ? expiryHours
                : plugin.getConfig().getLong("contracts.default-expiry-hours", 72);
        Contract ct = new Contract(UUID.randomUUID(), type, posterId, posterName, posterGov, kind,
                item, amount, description, reward, openToIndividuals,
                System.currentTimeMillis(), System.currentTimeMillis() + hours * 3_600_000L);
        contracts.put(ct.id(), ct);
        if (shared != null) {
            // Section 22: the posting IS the shard create - stamped
            // with this server as the origin (delivery is physical:
            // the designated chest lives here). A failed create
            // refunds the escrow in full and refuses: no shard, no
            // contract, no held money.
            ct.setOriginServer(shared.serverId());
            if (!shared.create(com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT,
                    ct.id(), com.argutus.companies.logic.RecordCodec.encodeContract(ct))) {
                contracts.remove(ct.id());
                refundEscrow(ct);
                plugin.getLogger().severe("ArgutusCompanies cross-server: contract " + ct.id()
                        + " could not be installed into the shared book - posting refused,"
                        + " escrow refunded.");
                return "The shared contract board is unavailable - contract not posted,"
                        + " escrow refunded.";
            }
            primeContract(ct);
            publishedBoardIds.add(ct.id());
        }
        if (fee > 0 && feeJurisdiction != null
                && !factions.treasuryDeposit(feeJurisdiction.id(), fee)) {
            // Failed collection refunds the poster, never destroyed.
            switch (type) {
                case PLAYER -> deposit(poster.getUniqueId(), fee);
                case COMPANY -> {
                    Company pc = companyOf(poster.getUniqueId());
                    if (pc != null) {
                        pc.treasuryDeposit(fee);
                    }
                }
                case FACTION -> factions.treasuryDeposit(feeJurisdiction.id(), fee);
            }
            plugin.getLogger().warning("Escrow-fee deposit of " + money(fee) + " to "
                    + feeJurisdiction.name() + " failed - refunded to poster (SPEC 25).");
        }
        save();
        return null;
    }

    private void refundEscrow(Contract ct) {
        switch (ct.posterType()) {
            case PLAYER -> deposit(ct.posterId(), ct.reward());
            case COMPANY -> {
                Company co = byId(ct.posterId());
                if (co != null) {
                    co.treasuryDeposit(ct.reward());
                }
            }
            case FACTION -> {
                if (factions != null) {
                    factions.treasuryDeposit(ct.posterId(), ct.reward());
                }
            }
        }
    }

    public String acceptContract(Player actor, Contract ct) {
        return acceptContract(actor, ct, false);
    }

    /**
     * §71 contract gift-flag (1.3.14): with asGift, the acceptance
     * declares the contract a GIFT — faction-posted contracts only,
     * performing company only, its CEO only, declared here at
     * acceptance and irrevocable (DonationMath.giftDeclarationAllowed
     * is the pure gate). On completion the escrow refunds to the
     * poster's treasury instead of paying the company, and the
     * waived payout books as a gift (see completeContract).
     */
    public String acceptContract(Player actor, Contract ct, boolean asGift) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // acceptance claims a shard transition: refused degraded (22.6)
        }
        refreshContract(ct); // judged on the fresh record, not the cached copy (22.3)
        if (asGift) {
            Company giftCo = companyOf(actor.getUniqueId());
            boolean ceo = giftCo != null && giftCo.roleOf(actor.getUniqueId()) == Role.CEO;
            if (!DonationMath.giftDeclarationAllowed(ct.posterType().name(), giftCo != null, ceo)) {
                if (ct.posterType() != Contract.PosterType.FACTION) {
                    return "Only a faction-posted contract can be accepted as a gift (§71).";
                }
                if (giftCo == null) {
                    return "Only a company can accept a contract as a gift (§71).";
                }
                return "Only the CEO can declare a contract a gift (§71).";
            }
        }
        if (ct.state() != Contract.State.OPEN) {
            return "That contract is not open.";
        }
        // 1.3.15: a pre-existing DELIVERY record with an unresolvable
        // item (posted before the guard, or inserted by an old hook)
        // must not silently trap an acceptor - refuse, naming the item.
        // (New bad records cannot be created: see Contract's guard.)
        if (ct.kind() == Contract.Kind.DELIVERY && !Contract.deliverableItem(ct.item())) {
            return Contract.unknownItemMessage(ct.item())
                    + " This contract can never be delivered and cannot be accepted.";
        }
        Company co = companyOf(actor.getUniqueId());
        if (co != null) {
            refreshCompany(co); // suspension/charter standing is judged on the fresh record
        }
        boolean asCompany = co != null && co.roleOf(actor.getUniqueId()).atLeast(Role.BOARD);
        if (!asCompany && !ct.openToIndividuals()) {
            return "This contract is for companies only (CEO/board accept).";
        }
        if (asCompany) {
            if (co.tradeSuspended() && ct.posterType() == Contract.PosterType.FACTION
                    && co.suspendedBy() != null && co.suspendedBy().equals(ct.posterId())) {
                return "Your company's trade is suspended by that state.";
            }
            // State-contract first window: chartered companies first (Fascist/Monarchy climates).
            if (ct.stateContract()) {
                ClimateTable.Climate pc = climateOf(ct.posterGov());
                long windowMs = pc.firstWindowMin() * 60_000L;
                if (windowMs > 0 && System.currentTimeMillis() - ct.createdAt() < windowMs
                        && !charterPrivileged(co, ct.posterId())) {
                    return "State contract: chartered companies have first call for another "
                            + ((windowMs - (System.currentTimeMillis() - ct.createdAt())) / 60_000) + " minutes.";
                }
            }
            ct.setAcceptorCompany(co.id());
        } else {
            ct.setAcceptorPlayer(actor.getUniqueId());
        }
        ct.setState(Contract.State.ACCEPTED);
        ct.setAcceptedAt(System.currentTimeMillis());
        if (asGift) {
            ct.setGiftDeclared(true);
        }
        if (claimContract(ct, Contract.State.ACCEPTED) == Claim.LOST) {
            // The peer accepted it in the window since the refresh:
            // exactly one winner (22.3) - the local copy already
            // shows the winner's stamp.
            return "That contract was just taken - it is no longer open.";
        }
        save();
        return null;
    }

    public String deliverContract(Player actor, Contract ct) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // completion pays the shared book: refused degraded (20.10)
        }
        refreshContract(ct); // the quota tally is judged on the fresh record (22.3)
        if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.DELIVERY) {
            return "That contract is not an accepted delivery contract.";
        }
        if (!isAcceptor(actor, ct)) {
            return "Your company did not accept this contract.";
        }
        Material mat = Material.matchMaterial(ct.item() == null ? "" : ct.item());
        if (mat == null) {
            // 1.3.15: name the offending id - "Unknown contract
            // material." alone left the hauler guessing which record
            // was broken and why (the WOOL defect surfaced here).
            return Contract.unknownItemMessage(ct.item())
                    + " This contract can never be delivered.";
        }
        int remaining = ct.amount() - ct.delivered();
        int have = 0;
        for (ItemStack stack : actor.getInventory().getContents()) {
            if (stack != null && stack.getType() == mat) {
                have += stack.getAmount();
            }
        }
        int give = Math.min(remaining, have);
        if (give <= 0) {
            return "You carry no " + mat.name() + " to deliver.";
        }
        int toRemove = give;
        for (ItemStack stack : actor.getInventory().getContents()) {
            if (toRemove <= 0) {
                break;
            }
            if (stack != null && stack.getType() == mat) {
                int take = Math.min(toRemove, stack.getAmount());
                stack.setAmount(stack.getAmount() - take);
                toRemove -= take;
            }
        }
        int credited = applyDelivery(ct, give, depositJurisdiction(ct));
        if (credited < give) {
            // The tally moved under us (22.3): the un-credited part
            // goes back into the hauler's hands - items never vanish
            // into a quota the peer already filled.
            int back = give - credited;
            var leftover = actor.getInventory().addItem(new ItemStack(mat, back));
            leftover.values().forEach(it -> actor.getWorld().dropItemNaturally(actor.getLocation(), it));
        }
        if (credited <= 0) {
            return "That contract was just settled on the other server - your items were returned.";
        }
        return null;
    }

    /**
     * Shared delivery tail: credit the quota; meeting it pays out
     * (command and chest paths alike). Returns the count actually
     * credited. With the spine on (22.3) the count merges onto the
     * FRESH shard under the revision gate - two haulers on two
     * servers add to one tally, and only the write that crosses the
     * quota flips the record to COMPLETED, so only that server pays
     * out. A lost race credits 0 and the caller refunds the items.
     */
    private int applyDelivery(Contract ct, int give, Contract.TaxLot jurisdiction) {
        if (shared == null) {
            ct.setDelivered(ct.delivered() + give);
            // Section 24: only actually-credited units create a tax lot.
            ct.addTaxLot(jurisdiction.factionId(), jurisdiction.governmentId(), give);
            if (ct.delivered() >= ct.amount()) {
                completeContract(ct);
                // Audit-fix SMALL-3: a gift-declared completion was NOT
                // paid out (completeContract already announced the
                // waiver) — the paid-out line fires only for non-gift
                // deliveries, exactly as before. The contract's
                // giftDeclared flag is still readable here; no money
                // behaviour changes.
                if (DonationMath.deliveryPaidOutApplies(ct.giftDeclared())) {
                    announceAcceptor(ct, "Delivery complete - contract paid out.");
                }
            }
            save();
            return give;
        }
        java.util.concurrent.atomic.AtomicInteger credited =
                new java.util.concurrent.atomic.AtomicInteger(0);
        java.util.concurrent.atomic.AtomicBoolean crossed =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        var result = shared.mutate(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id(), fields -> {
                    credited.set(0);
                    crossed.set(false);
                    Contract fresh;
                    try {
                        fresh = com.argutus.companies.logic.RecordCodec.decodeContract(fields);
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                    if (fresh.state() != Contract.State.ACCEPTED) {
                        return null;
                    }
                    int add = ContractMath.mergedDelivered(
                            fresh.delivered(), give, fresh.amount()) - fresh.delivered();
                    if (add <= 0) {
                        return null;
                    }
                    fresh.setDelivered(fresh.delivered() + add);
                    // Section 24: the lot rides the same gated write as
                    // the tally - a race loser credits 0 and lots nothing.
                    fresh.addTaxLot(jurisdiction.factionId(), jurisdiction.governmentId(), add);
                    credited.set(add);
                    if (fresh.delivered() >= fresh.amount()) {
                        fresh.setState(Contract.State.COMPLETED);
                        crossed.set(true);
                    }
                    return com.argutus.companies.logic.RecordCodec.encodeContract(fresh);
                });
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
        if (snap != null) {
            try {
                ct.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields()));
                contractBaselines.put(ct.id(), snap.fields());
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK) {
            return 0; // settled or filled by the peer first - nothing credited here
        }
        if (crossed.get()) {
            completeContract(ct);
            if (DonationMath.deliveryPaidOutApplies(ct.giftDeclared())) {
                announceAcceptor(ct, "Delivery complete - contract paid out.");
            }
        }
        save();
        return credited.get();
    }

    /**
     * The accepted DELIVERY contract whose stamped delivery point
     * (1.3.4) is this exact block and whose acceptor is this player —
     * individual accept, or their company at board rank, the same test
     * deliverContract runs — else null. The deposit-only chest guard
     * keys on this; because it reads live contract state, the access
     * ends the moment the contract completes, is cancelled, or expires.
     */
    public Contract deliveryContractFor(Player player, Location loc) {
        if (loc == null || loc.getWorld() == null) {
            return null;
        }
        for (Contract ct : contracts.values()) {
            if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.DELIVERY) {
                continue;
            }
            // Section 22: the designated chest is a physical block on
            // the ORIGIN server - a same-named world at the same
            // coords on the peer is a different chest, and deposits
            // there must not credit this contract. The acceptor
            // travels to the origin server to deliver into it.
            if (shared != null && ct.originServer() != null
                    && !ct.originServer().equals(shared.serverId())) {
                continue;
            }
            String[] p = ct.pointParts();
            if (p == null || !p[0].equals(loc.getWorld().getName())) {
                continue;
            }
            if (Integer.parseInt(p[1]) != loc.getBlockX()
                    || Integer.parseInt(p[2]) != loc.getBlockY()
                    || Integer.parseInt(p[3]) != loc.getBlockZ()) {
                continue;
            }
            if (isAcceptor(player, ct)) {
                return ct;
            }
        }
        return null;
    }

    /**
     * Credit a physical deposit into the designated chest (1.3.4): the
     * same delivered counter, quota and completion payout as
     * deliverContract — the chest and the command are two doors into
     * one verification, and neither invents its own tally.
     */
    // ---------- deposit-jurisdiction tax (SPEC section 24, 1.3.22) ----------

    private static Contract.TaxLot lotOf(FactionsHook.FactionInfo f) {
        return f == null ? new Contract.TaxLot(null, null, 0)
                : new Contract.TaxLot(f.id(), f.governmentId(), 0);
    }

    /** Tax jurisdiction of a physical location: its claim owner, else wilderness. */
    private Contract.TaxLot jurisdictionAt(Location loc) {
        if (loc == null || loc.getWorld() == null || factions == null) {
            return new Contract.TaxLot(null, null, 0);
        }
        return lotOf(factions.claimOwnerAt(loc, null));
    }

    /**
     * Jurisdiction of the contract's designated delivery chest, or
     * null when there is no stamped point this server can judge
     * (unstamped, world not loaded, or the chest sits on the peer
     * server - a same-named world here is a different chest in
     * different claims, section 22). A stamped chest in wilderness
     * returns the wilderness lot, not null: no collector is a
     * judgement, not an absence of one.
     */
    private Contract.TaxLot stampedJurisdiction(Contract ct) {
        String[] p = ct.pointParts();
        if (p == null) {
            return null;
        }
        if (shared != null && ct.originServer() != null
                && !ct.originServer().equals(shared.serverId())) {
            return null;
        }
        World world = Bukkit.getWorld(p[0]);
        if (world == null) {
            return null;
        }
        return jurisdictionAt(new Location(world,
                Integer.parseInt(p[1]), Integer.parseInt(p[2]), Integer.parseInt(p[3])));
    }

    /**
     * Poster jurisdiction for an unstamped contract (no chest for
     * the materials to land in): a faction poster is its own
     * jurisdiction, a company poster judges by its HQ faction, a
     * player poster by their faction. Null when none resolves.
     */
    private Contract.TaxLot posterJurisdiction(Contract ct) {
        if (factions == null) {
            return null;
        }
        FactionsHook.FactionInfo f = switch (ct.posterType()) {
            case FACTION -> factions.byId(ct.posterId(), null);
            case COMPANY -> {
                Company pc = byId(ct.posterId());
                yield pc == null ? null : hqFaction(pc);
            }
            case PLAYER -> factions.factionOf(ct.posterId());
        };
        if (f != null) {
            return lotOf(f);
        }
        // A faction poster whose record no longer resolves still
        // names its government on the contract stamp.
        if (ct.posterType() == Contract.PosterType.FACTION && ct.posterGov() != null) {
            return new Contract.TaxLot(ct.posterId(), ct.posterGov(), 0);
        }
        return null;
    }

    /** Acceptor company's HQ jurisdiction, or null (player acceptor / homeless). */
    private Contract.TaxLot acceptorHqJurisdiction(Contract ct) {
        if (ct.acceptorCompany() == null) {
            return null;
        }
        Company co = byId(ct.acceptorCompany());
        FactionsHook.FactionInfo hq = co == null ? null : hqFaction(co);
        return hq == null ? null : lotOf(hq);
    }

    /**
     * THE deposit jurisdiction (Tyler's ruling, 2026-12-11): taxes
     * are collected depending on where the materials are deposited,
     * and command/GUI are only interfaces - the materials land in
     * the contract's designated delivery chest, so every door
     * (physical chest, command, GUI) judges jurisdiction at that
     * chest. The actor's location is NEVER the jurisdiction.
     * Unstamped contracts have no chest: poster jurisdiction, else
     * acceptor HQ, else wilderness (no collector).
     */
    private Contract.TaxLot depositJurisdiction(Contract ct) {
        Contract.TaxLot stamped = stampedJurisdiction(ct);
        if (stamped != null) {
            return stamped;
        }
        Contract.TaxLot poster = posterJurisdiction(ct);
        if (poster != null) {
            return poster;
        }
        Contract.TaxLot hq = acceptorHqJurisdiction(ct);
        return hq != null ? hq : new Contract.TaxLot(null, null, 0);
    }

    /**
     * NPC-director jurisdiction: the same chest-first rule; the
     * materials come out of company storage, so an unstamped (or
     * peer-server-stamped) contract falls back to the acceptor HQ,
     * else wilderness. Documented fallback, section 24.
     */
    private Contract.TaxLot npcJurisdiction(Contract ct) {
        Contract.TaxLot stamped = stampedJurisdiction(ct);
        if (stamped != null) {
            return stamped;
        }
        Contract.TaxLot hq = acceptorHqJurisdiction(ct);
        return hq != null ? hq : new Contract.TaxLot(null, null, 0);
    }

    /**
     * Legacy-share jurisdiction (units delivered before 1.3.22, no
     * lots): the stamped chest if present, else acceptor HQ, else
     * wilderness - no tax escape, no repricing of completed work.
     */
    private Contract.TaxLot legacyJurisdiction(Contract ct) {
        return npcJurisdiction(ct);
    }

    /**
     * Deposit feedback naming the jurisdiction and rate, shared by
     * the command, GUI and chest doors so the surfaces cannot drift.
     */
    public String depositJurisdictionLine(Contract ct) {
        return depositJurisdictionLine(depositJurisdiction(ct));
    }

    private String depositJurisdictionLine(Contract.TaxLot j) {
        if (j.factionId() == null) {
            return "Deposit jurisdiction: wilderness - no state tax on this delivery.";
        }
        double rate = climateOf(j.governmentId()).taxRate();
        String name = factions == null ? null
                : java.util.Optional.ofNullable(factions.byId(j.factionId(), null))
                        .map(FactionsHook.FactionInfo::name).orElse(null);
        return "Deposit jurisdiction: " + (name == null ? "the collecting faction" : name)
                + " (" + Math.round(rate * 100) + "% tax at completion).";
    }

    /**
     * NPC completion API (section 24, 1.3.22): the ArgutusNPCs
     * director settles an accepted DELIVERY contract through
     * Companies' real completion - deposit-jurisdiction tax,
     * premium funding and discount refund all apply, where the old
     * reflective seam paid the full reward untouched. Guarded on
     * the LIVE record (refresh first): ACCEPTED, DELIVERY, acceptor
     * company exactly {@code companyId}; amounts are the record's
     * own. Exactly-once: with the spine on, the COMPLETED flip is
     * claimed on the shard under the revision gate and only the
     * winner settles; degraded mode refuses (no money moves on a
     * guess). The remaining units lot at the NPC jurisdiction
     * (stamped chest, else acceptor HQ).
     */
    public boolean npcCompleteDelivery(UUID contractId, UUID companyId) {
        if (contractId == null || companyId == null || sharedRefusalOrNull() != null) {
            return false;
        }
        Contract ct = contracts.get(contractId);
        if (ct == null) {
            return false;
        }
        refreshContract(ct);
        if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.DELIVERY
                || !companyId.equals(ct.acceptorCompany())) {
            return false;
        }
        Contract.TaxLot jurisdiction = npcJurisdiction(ct);
        if (shared == null) {
            int remaining = Math.max(0, ct.amount() - ct.delivered());
            ct.setDelivered(ct.amount());
            ct.addTaxLot(jurisdiction.factionId(), jurisdiction.governmentId(), remaining);
            completeContract(ct);
            save();
            return true;
        }
        java.util.concurrent.atomic.AtomicBoolean won =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        var result = shared.mutate(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id(), fields -> {
                    won.set(false);
                    Contract fresh;
                    try {
                        fresh = com.argutus.companies.logic.RecordCodec.decodeContract(fields);
                    } catch (IllegalArgumentException e) {
                        return null;
                    }
                    if (fresh.state() != Contract.State.ACCEPTED
                            || fresh.kind() != Contract.Kind.DELIVERY
                            || !companyId.equals(fresh.acceptorCompany())) {
                        return null;
                    }
                    int remaining = Math.max(0, fresh.amount() - fresh.delivered());
                    fresh.setDelivered(fresh.amount());
                    fresh.addTaxLot(jurisdiction.factionId(), jurisdiction.governmentId(), remaining);
                    fresh.setState(Contract.State.COMPLETED);
                    won.set(true);
                    return com.argutus.companies.logic.RecordCodec.encodeContract(fresh);
                });
        var snap = shared.readFresh(
                com.argutus.companies.store.SharedRecordStore.Kind.CONTRACT, ct.id());
        if (snap != null) {
            try {
                ct.absorbFrom(com.argutus.companies.logic.RecordCodec.decodeContract(snap.fields()));
                contractBaselines.put(ct.id(), snap.fields());
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (result != com.argutus.companies.store.SharedRecordStore.MutateResult.OK || !won.get()) {
            return false; // settled by the peer first - no money moves here
        }
        completeContract(ct);
        save();
        return true;
    }

    public String creditChestDelivery(Player actor, Contract ct, int count, Location chestLoc) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshContract(ct); // the quota tally is judged on the fresh record (22.3)
        if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.DELIVERY) {
            return "That contract is not an accepted delivery contract.";
        }
        if (!isAcceptor(actor, ct)) {
            return "Your company did not accept this contract.";
        }
        int give = Math.min(count, ct.amount() - ct.delivered());
        if (give <= 0) {
            return "The contract quota is already met.";
        }
        // Section 24: jurisdiction is the chest block itself.
        Contract.TaxLot jurisdiction = chestLoc != null
                ? jurisdictionAt(chestLoc) : depositJurisdiction(ct);
        if (applyDelivery(ct, give, jurisdiction) <= 0) {
            // The tally was settled by the peer in the window; the
            // deposited items stay in the chest, as they always did
            // when a quota filled first.
            return "That contract was just settled on the other server.";
        }
        msg(actor, depositJurisdictionLine(jurisdiction));
        return null;
    }

    /** Pre-1.3.22 signature: jurisdiction resolves from the stamped chest. */
    public String creditChestDelivery(Player actor, Contract ct, int count) {
        return creditChestDelivery(actor, ct, count, null);
    }

    public String requestCompletion(Player actor, Contract ct) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // the flag is a shard write: refused degraded (22.6)
        }
        refreshContract(ct);
        if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.SERVICE) {
            return "That contract is not an accepted service contract.";
        }
        if (!isAcceptor(actor, ct)) {
            return "Your company did not accept this contract.";
        }
        ct.setCompletionRequested(true);
        save();
        if (shared != null && (ct.state() != Contract.State.ACCEPTED || !ct.completionRequested())) {
            // The publish was refused: the peer settled it first.
            return "That contract was just settled on the other server.";
        }
        return null;
    }

    public String confirmContract(Player actor, Contract ct) {
        refreshContract(ct); // judged on the fresh record (22.3)
        if (ct.state() != Contract.State.ACCEPTED || !ct.completionRequested()) {
            return "That contract is not awaiting confirmation.";
        }
        if (!isPoster(actor, ct)) {
            return "Only the poster can confirm completion.";
        }
        // M6 hardening (Mmo SPEC section M6): a SERVICE contract
        // carrying the module's reserved quest prefix settles ONLY
        // on the module's verdict - the module sets the state
        // COMPLETED itself when its objective is met. Poster
        // confirmation is refused here, on the one path both the
        // text and GUI legs route through, so an unmet quest
        // objective can no longer be pushed through by its poster
        // to pay the escrow out without the module ever ruling.
        if (ContractMath.moduleVerdictRequired(ct.kind(), ct.description())) {
            return "That contract is a module quest - it settles on the quest module's verdict, "
                    + "not on poster confirmation.";
        }
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        ct.setState(Contract.State.COMPLETED);
        if (claimContract(ct, Contract.State.COMPLETED) == Claim.LOST) {
            return "That contract was just settled on the other server.";
        }
        // The claim owns the state flip; the settlement pays out on
        // the strength of the won claim (22.3).
        completeContract(ct);
        save();
        return null;
    }

    public String cancelContract(Player actor, Contract ct) {
        refreshContract(ct); // judged on the fresh record (22.3)
        if (!isPoster(actor, ct)) {
            return "Only the poster can cancel this contract.";
        }
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // the escrow refund may repay a company treasury (20.10)
        }
        if (ct.state() == Contract.State.ACCEPTED) {
            // Republic rule: escrow enforcement - an accepted contract cannot be cancelled by the poster.
            if ("republic".equalsIgnoreCase(ct.posterGov())) {
                return "Republic law: an accepted contract's escrow is enforced - it cannot be cancelled.";
            }
        }
        if (ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED) {
            boolean wasAccepted = ct.state() == Contract.State.ACCEPTED;
            ct.setState(Contract.State.CANCELLED);
            if (claimContract(ct, Contract.State.CANCELLED) == Claim.LOST) {
                return "That contract has already been settled.";
            }
            if (wasAccepted) {
                announceAcceptor(ct, "The poster cancelled your contract; escrow refunded to the poster.");
            }
            refundEscrow(ct);
            save();
        }
        return null;
    }

    private boolean isAcceptor(Player actor, Contract ct) {
        if (ct.acceptorPlayer() != null) {
            return ct.acceptorPlayer().equals(actor.getUniqueId());
        }
        Company co = companyOf(actor.getUniqueId());
        return co != null && co.id().equals(ct.acceptorCompany())
                && co.roleOf(actor.getUniqueId()).atLeast(Role.BOARD);
    }

    /**
     * The poster test the contract manager itself enforces at
     * execution, exposed for the GUI's render gate (GUI-flow fix
     * wave 1.3.10, audit S3): the contract detail screen renders
     * Confirm-completion / Cancel only for a viewer this returns
     * true for, instead of walking every viewer through a confirm
     * dialog to a refusal.
     */
    public boolean isContractPoster(Player actor, Contract ct) {
        return isPoster(actor, ct);
    }

    private boolean isPoster(Player actor, Contract ct) {
        return switch (ct.posterType()) {
            case PLAYER -> ct.posterId().equals(actor.getUniqueId());
            case COMPANY -> {
                Company co = companyOf(actor.getUniqueId());
                yield co != null && co.id().equals(ct.posterId()) && co.roleOf(actor.getUniqueId()) == Role.CEO;
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = factions == null ? null : factions.factionOf(actor.getUniqueId());
                yield f != null && f.id().equals(ct.posterId()) && actor.getUniqueId().equals(f.leader());
            }
        };
    }

    private void announceAcceptor(Contract ct, String text) {
        if (ct.acceptorPlayer() != null) {
            Player p = Bukkit.getPlayer(ct.acceptorPlayer());
            if (p != null) {
                msg(p, text);
            }
        } else if (ct.acceptorCompany() != null) {
            Company co = byId(ct.acceptorCompany());
            if (co != null) {
                announce(co, text);
            }
        }
    }

    private void completeContract(Contract ct) {
        ct.setState(Contract.State.COMPLETED);
        // §71 waiver (1.3.14): a gift-declared contract pays the
        // company NOTHING — the escrowed payout refunds in full to
        // the poster's treasury, and the waived amount books as a
        // gift through the NPCs record seam (fail-soft: the refund
        // lands even when no honour books).
        if (ct.giftDeclared() && ct.acceptorCompany() != null
                && ct.posterType() == Contract.PosterType.FACTION) {
            refundEscrow(ct);
            boolean booked = bookCompanyGift(ct.posterId(), ct.acceptorCompany(),
                    ct.reward(), DonationMath.FORM_WAIVER);
            Company giver = byId(ct.acceptorCompany());
            if (giver != null) {
                announce(giver, "Contract complete as a GIFT (§71): the " + money(ct.reward())
                        + " payout was waived and refunded to " + ct.posterName()
                        + (booked ? "." : " (NPCs unavailable - no honour booked)."));
            }
            return;
        }
        ClimateTable.Climate posterClimate = climateOf(ct.posterGov());
        double premium = ContractMath.premiumOwed(ct.reward(), ct.stateContract(), posterClimate.contractRate());
        double discount = ContractMath.discountKept(ct.reward(), ct.stateContract(), posterClimate.contractRate());
        // Audit A-2: the premium withdraw FUNDS the above-escrow slice
        // of the gross - it is never paid on top of it. If the state
        // cannot fund its premium, base pay (the escrowed reward)
        // stands, exactly.
        boolean premiumFunded = false;
        if (premium > 0 && ct.posterType() == Contract.PosterType.FACTION && factions != null) {
            premiumFunded = factions.treasuryWithdraw(ct.posterId(), premium);
        }
        if (discount > 0) {
            // Refund the kept-back share of escrow to the poster.
            Contract refund = ct;
            switch (refund.posterType()) {
                case PLAYER -> deposit(refund.posterId(), discount);
                case COMPANY -> {
                    Company pc = byId(refund.posterId());
                    if (pc != null) {
                        pc.treasuryDeposit(discount);
                    }
                }
                case FACTION -> {
                    if (factions != null) {
                        factions.treasuryDeposit(refund.posterId(), discount);
                    }
                }
            }
        }
        double total = ContractMath.fundedTotal(ct.reward(), ct.stateContract(),
                posterClimate.contractRate(), premiumFunded);
        // Section 24 (1.3.22): DELIVERY tax follows the deposit
        // jurisdiction lots (the chest the materials landed in, every
        // door alike), apportioned per credited unit, for company
        // and player acceptors alike. Section 29 (1.3.27, Tyler's
        // uniform-rate doctrine): SERVICE is taxed too, at the one
        // climate rate of its jurisdiction - a company acceptor
        // (player-led or NPC-led, no distinction) at its HQ faction,
        // a player acceptor at the poster jurisdiction (faction
        // poster = itself, company poster = its HQ faction, player
        // poster = their faction; no poster faction = wilderness,
        // no collector). Gift waiver returned above: a waived payout
        // is no income, so no tax.
        com.argutus.companies.logic.DepositTaxMath.Result tax;
        if (ct.kind() == Contract.Kind.DELIVERY) {
            java.util.List<com.argutus.companies.logic.DepositTaxMath.Lot> lots =
                    new java.util.ArrayList<>();
            for (Contract.TaxLot lot : ct.taxLots()) {
                lots.add(new com.argutus.companies.logic.DepositTaxMath.Lot(
                        lot.factionId(), lot.governmentId(), lot.units()));
            }
            Contract.TaxLot legacy = legacyJurisdiction(ct);
            tax = com.argutus.companies.logic.DepositTaxMath.apportion(total, ct.amount(), lots,
                    new com.argutus.companies.logic.DepositTaxMath.Lot(
                            legacy.factionId(), legacy.governmentId(), 0),
                    gov -> climateOf(gov).taxRate());
        } else {
            Contract.TaxLot jurisdiction = ct.acceptorCompany() != null
                    ? acceptorHqJurisdiction(ct) : posterJurisdiction(ct);
            tax = com.argutus.companies.logic.DepositTaxMath.singleJurisdiction(total,
                    jurisdiction == null ? null
                            : new com.argutus.companies.logic.DepositTaxMath.Lot(
                                    jurisdiction.factionId(), jurisdiction.governmentId(), 1),
                    gov -> climateOf(gov).taxRate());
        }
        double net = tax.net();
        if (ct.acceptorCompany() != null) {
            Company co = byId(ct.acceptorCompany());
            if (co != null) {
                co.treasuryDeposit(net);
                if (plugin.market() != null) {
                    // Related-party exclusion (19.5): a commonly-controlled
                    // poster's money never counts as the acceptor's earnings.
                    com.argutus.companies.model.Loan.PartyType pt = switch (ct.posterType()) {
                        case PLAYER -> com.argutus.companies.model.Loan.PartyType.PLAYER;
                        case COMPANY -> com.argutus.companies.model.Loan.PartyType.COMPANY;
                        case FACTION -> com.argutus.companies.model.Loan.PartyType.FACTION;
                    };
                    if (plugin.market().relatedParties(pt, ct.posterId(), co)) {
                        plugin.market().noteRelatedPartyInflow(co.id(), net);
                    }
                }
                String collected = payTaxSlices(ct, tax, slice -> co.treasuryDeposit(slice));
                announce(co, "Contract complete: " + money(net) + " paid to the treasury"
                        + collected + ".");
            }
        } else if (ct.acceptorPlayer() != null) {
            deposit(ct.acceptorPlayer(), net);
            String collected = payTaxSlices(ct, tax,
                    slice -> deposit(ct.acceptorPlayer(), slice));
            Player p = Bukkit.getPlayer(ct.acceptorPlayer());
            if (p != null) {
                msg(p, "Contract complete: " + money(net) + " paid" + collected + ".");
            }
        }
    }

    /**
     * Pay each jurisdiction its tax slice into its faction treasury.
     * LOW-6 pattern (exchange precedent): a slice whose treasury
     * deposit fails is refunded to the payer, never destroyed, and
     * is not announced as collected. Returns the announce segment
     * naming the tax and collecting faction(s), or "" when no tax
     * was collected.
     */
    private String payTaxSlices(Contract ct,
                                com.argutus.companies.logic.DepositTaxMath.Result tax,
                                java.util.function.DoubleConsumer refundToPayer) {
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (com.argutus.companies.logic.DepositTaxMath.Slice slice : tax.slices()) {
            if (slice.amount() <= 0 || slice.factionId() == null) {
                continue;
            }
            // SPEC 30: an active tax farm splits the slice (kept share
            // to the farmer, remainder remitted); null = nothing landed.
            String credited = creditTaxWithFarm(slice.factionId(), slice.amount(),
                    ct.kind() == Contract.Kind.DELIVERY ? "deposit tax" : "service tax");
            if (credited == null) {
                refundToPayer.accept(slice.amount());
                plugin.getLogger().warning("Contract tax deposit of " + money(slice.amount())
                        + " to faction " + slice.factionId() + " failed - refunded to the payer"
                        + " (section 24, LOW-6).");
                continue;
            }
            parts.add(money(slice.amount()) + " (" + ratePercent(slice.governmentId())
                    + ") " + credited);
        }
        if (parts.isEmpty()) {
            return "";
        }
        String label = ct.kind() == Contract.Kind.DELIVERY ? "deposit tax" : "state tax";
        return " (" + label + ": " + String.join(", ", parts) + ")";
    }

    /** Climate tax rate as a display percent (section 29 announce). */
    private String ratePercent(String governmentId) {
        double pct = climateOf(governmentId).taxRate() * 100.0;
        return (pct == Math.rint(pct) ? String.valueOf((long) pct)
                : String.format(java.util.Locale.ROOT, "%.2f", pct).replaceAll("0+$", "").replaceAll("\\.$", ""))
                + "%";
    }

    /** Minute tick: expire stale contracts and refund their escrow. */
    public void contractTick() {
        if (crossServerDegraded()) {
            return; // expiry refunds escrow into treasuries: waits out degraded mode
        }
        refreshContracts(); // the sweep judges the shared board, not the cached one (22.3)
        long now = System.currentTimeMillis();
        boolean dirty = false;
        for (Contract ct : contracts.values()) {
            if ((ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED)
                    && ct.expiresAt() <= now) {
                ct.setState(Contract.State.EXPIRED);
                if (claimContract(ct, Contract.State.EXPIRED) == Claim.LOST) {
                    continue; // the peer settled it - its escrow already moved there (22.3)
                }
                refundEscrow(ct);
                announceAcceptor(ct, "A contract you accepted has expired; escrow refunded to the poster.");
                dirty = true;
            }
        }
        if (dirty) {
            save();
        }
    }

    // ---------- company exchange (market-rate perk, SPEC section 12) ----------

    /**
     * Sell all industry goods in the player's inventory at the configured
     * base prices + the market-rate bonus. This is the company exchange -
     * DivinityEconomy exposes no market API to hook, so the perk is
     * delivered through this counter at Divinity-style base prices.
     * Income is taxed by the government of the chunk the seller stands in.
     *
     * Audit A-1, as REDIRECTED by Tyler's realism directive
     * (2026-11-27 23:37 EST: "fix the bugs, keep it as realistic as
     * possible"): the exchange is a real purchase, funded by the
     * COMPANY's own treasury - the 1.3.1 Jobs-counter routing is
     * removed. No money is created: the seller's gain is the
     * company's expense, and the state tax slice is taken out of
     * the funded gross (seller gets gross - tax, the faction
     * treasury gets the tax), so the sale is transfers only and
     * conserves money to the cent. When the treasury cannot cover
     * the full sale the fill is PARTIAL - only as many items as
     * the treasury covers are bought, and the result says so
     * explicitly (partial fills are reported, never silent). When
     * the treasury covers nothing, the sale fails cleanly and
     * consumes nothing.
     */
    public String sellIndustryGoods(Player player, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal; // the exchange is treasury-funded (20.10)
        }
        refreshCompany(co);
        if (co.industry() == null) {
            return "Your company has no industry - the CEO sets one first.";
        }
        if (co.striking()) {
            return "Company perks are paused during the strike.";
        }
        if (co.tradeSuspended()) {
            return "Your company's trade is suspended by " + "a state that declared your industry unholy.";
        }
        var prices = plugin.getConfig().getConfigurationSection("market.prices");
        if (prices == null) {
            return "The exchange price table is not configured.";
        }
        double rate = 1.0 + plugin.getConfig().getDouble("market.rate-percent", 5) / 100.0;
        if (co.blessedBy() != null) {
            rate += climateOf("theocracy").faithPremium();
        }
        // Price the sale WITHOUT consuming anything yet: the
        // treasury decides how much of it can be bought before a
        // single item moves.
        int items = 0;
        java.util.List<ItemStack> stacks = new java.util.ArrayList<>();
        java.util.List<Double> unitPrices = new java.util.ArrayList<>();
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack == null) {
                continue;
            }
            String mat = stack.getType().name();
            if (!prices.contains(mat)) {
                continue;
            }
            if (!Industries.isWorkBlock(co.industry(), mat)
                    && !("fisher".equals(co.industry()) && (mat.equals("COD") || mat.equals("SALMON")))
                    && !("hunter".equals(co.industry()) && Set.of("ROTTEN_FLESH", "BONE", "STRING", "GUNPOWDER", "SPIDER_EYE", "ENDER_PEARL").contains(mat))) {
                continue;
            }
            double unit = prices.getDouble(mat) * rate;
            for (int i = 0; i < stack.getAmount(); i++) {
                unitPrices.add(unit);
            }
            items += stack.getAmount();
            stacks.add(stack);
        }
        if (items == 0) {
            return "You carry no " + Industries.byId(co.industry()).display() + " goods the exchange buys.";
        }
        String govHere = governmentAt(chunkKey(player.getLocation()), player.getUniqueId());
        com.argutus.companies.logic.ExchangeMath.FundedFill fill =
                com.argutus.companies.logic.ExchangeMath.fundedFill(
                        unitPrices, co.treasury(), climateOf(govHere).taxRate());
        if (fill.itemsFilled() <= 0 || !co.treasuryCanAfford(fill.treasurySpent())) {
            return co.name() + "'s treasury cannot buy any of your goods right now - "
                    + "the exchange buys with the company's own money and the treasury is empty. "
                    + "Nothing was sold.";
        }
        if (!co.treasuryWithdraw(fill.treasurySpent())) {
            return "The exchange payment could not be drawn from " + co.name()
                    + "'s treasury - nothing was sold.";
        }
        // Consume exactly the filled items, in inventory order.
        int remaining = fill.itemsFilled();
        for (ItemStack stack : stacks) {
            if (remaining <= 0) {
                break;
            }
            int take = Math.min(stack.getAmount(), remaining);
            stack.setAmount(stack.getAmount() - take);
            remaining -= take;
        }
        if (fill.playerNet() > 0) {
            deposit(player.getUniqueId(), fill.playerNet());
        }
        String taxNote = "";
        if (fill.stateTax() > 0) {
            FactionsHook.FactionInfo owner = factions == null ? null
                    : factions.claimOwnerAt(player.getLocation(), player.getUniqueId());
            String credited = owner == null ? null
                    : creditTaxWithFarm(owner.id(), fill.stateTax(), "exchange tax");
            if (credited != null) {
                // Section 29: announce the one climate rate + collector;
                // SPEC 30: a tax farm names its split in the same breath.
                taxNote = " (" + money(fill.stateTax()) + " taken in state tax at "
                        + ratePercent(govHere) + " " + credited + ")";
            } else {
                // Audit LOW-6: the tax slice was already withdrawn from
                // the company treasury as part of treasurySpent - a
                // failed (or collector-less) deposit must not destroy
                // it. Refund the slice to the company treasury (seller
                // and sale stay whole; the fundedFill invariant held
                // on the success legs), and do not announce a tax that
                // was not collected.
                co.treasuryDeposit(fill.stateTax());
                plugin.getLogger().warning("State tax deposit of " + money(fill.stateTax())
                        + " failed or had no collector - refunded to " + co.name()
                        + "'s treasury (audit LOW-6, section 29).");
            }
        }
        save();
        if (fill.itemsFilled() < items) {
            return "PARTIAL SALE: " + co.name() + "'s treasury could only fund part of the sale - sold "
                    + fill.itemsFilled() + " of " + items + " item(s) for " + money(fill.playerNet())
                    + taxNote
                    + ", paid from the company treasury. The remaining " + (items - fill.itemsFilled())
                    + " item(s) stay in your inventory.";
        }
        return "Sold " + items + " item(s) for " + money(fill.playerNet())
                + taxNote
                + ", paid from " + co.name() + "'s treasury.";
    }

    // ---------- government actions (SPEC section 7) ----------

    private boolean govCooldownReady(UUID factionId, String action, long cooldownMs) {
        Long last = store.govStamps().get(factionId + ":" + action);
        return last == null || System.currentTimeMillis() - last >= cooldownMs;
    }

    private void govStamp(UUID factionId, String action) {
        store.govStamps().put(factionId + ":" + action, System.currentTimeMillis());
    }

    /** The actor's faction, requiring leadership; error text or null via holder. */
    private FactionsHook.FactionInfo actorFaction(Player actor, boolean leaderOnly) {
        if (factions == null) {
            return null;
        }
        FactionsHook.FactionInfo f = factions.factionOf(actor.getUniqueId());
        if (f == null) {
            return null;
        }
        if (leaderOnly ? !actor.getUniqueId().equals(f.leader()) : f.rankLevelOfCaller() < 2) {
            return null;
        }
        return f;
    }

    // ---------- SPEC 30 charter history: rent, renewal, tax farming (1.3.28) ----------
    // Tyler 2026-12-11: renewal negotiation + tax farming are things,
    // rent is FOR SURE (mandatory, periodic, company treasury ->
    // sovereign faction treasury, never burned), the symbolic token
    // form is optional config, default off. Pure numbers live in
    // CharterHistoryMath (DESIGN DEFAULTS, charter-history.* config).

    private long charterRentPeriodMs() {
        return Math.max(1, plugin.getConfig().getLong("charter-history.rent-period-days",
                com.argutus.companies.logic.CharterHistoryMath.DEFAULT_RENT_PERIOD_DAYS))
                * com.argutus.companies.logic.CharterHistoryMath.DAY_MS;
    }

    private long charterRenewalPeriodMs() {
        return Math.max(1, plugin.getConfig().getLong("charter-history.renewal-period-days",
                com.argutus.companies.logic.CharterHistoryMath.DEFAULT_RENEWAL_PERIOD_DAYS))
                * com.argutus.companies.logic.CharterHistoryMath.DAY_MS;
    }

    /** Periodic rent for a government: charter-history.rent.<gov> over the DESIGN DEFAULT. */
    public double charterRentFor(String governmentId) {
        if (governmentId == null) {
            return 0;
        }
        double fallback = com.argutus.companies.logic.CharterHistoryMath.defaultRent(governmentId);
        return Math.max(0, plugin.getConfig().getDouble(
                "charter-history.rent." + governmentId.toLowerCase(), fallback));
    }

    public boolean charterTokenRentEnabled() {
        return plugin.getConfig().getBoolean("charter-history.token-rent.enabled", false);
    }

    /** Token flavour for a government (config item/count over the DESIGN DEFAULT). */
    public com.argutus.companies.logic.CharterHistoryMath.Token charterTokenFor(String governmentId) {
        var fallback = com.argutus.companies.logic.CharterHistoryMath.defaultToken(governmentId);
        if (governmentId == null) {
            return fallback;
        }
        String gov = governmentId.toLowerCase();
        String item = plugin.getConfig().getString(
                "charter-history.token-rent.item." + gov, fallback.material());
        int count = plugin.getConfig().getInt(
                "charter-history.token-rent.count." + gov, fallback.count());
        return new com.argutus.companies.logic.CharterHistoryMath.Token(
                item == null || item.isBlank() ? fallback.material() : item.toUpperCase(),
                Math.max(1, count));
    }

    /**
     * Migrate pre-SPEC-30 charters: terms created now, first rent due
     * ONE PERIOD OUT - no retroactive rent for the years before rent
     * existed. Owner-cycle only on the shared book, so the two
     * servers never mint two different due dates. Returns the terms
     * created (the tick announces them); prunes orphan terms.
     */
    public List<com.argutus.companies.model.CharterTerms> ensureCharterTerms(Company co) {
        List<com.argutus.companies.model.CharterTerms> migrated = new ArrayList<>();
        if (co == null) {
            return migrated;
        }
        co.charterTerms().keySet().removeIf(id -> !co.charters().contains(id));
        if (!ownsCycle(co)) {
            return migrated;
        }
        long now = System.currentTimeMillis();
        for (UUID factionId : co.charters()) {
            if (co.charterTerms().containsKey(factionId)) {
                continue;
            }
            FactionsHook.FactionInfo f = factions == null ? null : factions.byId(factionId, null);
            String gov = f == null ? null : f.governmentId();
            var t = new com.argutus.companies.model.CharterTerms(factionId, gov,
                    charterRentFor(gov), now, now + charterRentPeriodMs(),
                    now + charterRenewalPeriodMs());
            co.charterTerms().put(factionId, t);
            migrated.add(t);
        }
        return migrated;
    }

    /** Charter privileges (first window, monopoly, farm) live only outside VIOLATION. */
    public boolean charterPrivileged(Company co, UUID factionId) {
        if (co == null || factionId == null || !co.charters().contains(factionId)) {
            return false;
        }
        var t = co.charterTerms().get(factionId);
        return t == null || t.state() != com.argutus.companies.model.CharterTerms.State.VIOLATION;
    }

    private String factionName(UUID factionId) {
        FactionsHook.FactionInfo f = factions == null ? null : factions.byId(factionId, null);
        return f == null ? "the sovereign faction" : f.name();
    }

    /**
     * Move coin company treasury -> faction treasury exact, refunding
     * the company when the faction credit fails (never burned).
     * Returns an error string, or null when the money landed.
     */
    private String paySovereign(Company co, UUID factionId, double amount, String what) {
        if (amount <= 0) {
            return null;
        }
        if (!co.treasuryCanAfford(amount)) {
            return co.name() + "'s treasury cannot cover " + what + " (" + money(amount)
                    + " owed to " + factionName(factionId) + "; treasury "
                    + money(co.treasury()) + ").";
        }
        co.treasuryWithdraw(amount);
        if (factions == null || !factions.treasuryDeposit(factionId, amount)) {
            co.treasuryDeposit(amount);
            plugin.getLogger().warning("SPEC 30: " + what + " credit of " + money(amount)
                    + " to " + factionName(factionId) + " failed - refunded to "
                    + co.name() + " (never burned).");
            return "The credit to " + factionName(factionId) + " treasury failed - "
                    + money(amount) + " was refunded to " + co.name() + ", nothing was paid.";
        }
        return null;
    }

    /** Arrears/queued remit left behind when a charter ends become tracked debt. */
    private void settleTermsOnEnd(Company co, com.argutus.companies.model.CharterTerms t) {
        double owed = com.argutus.companies.logic.CharterHistoryMath.roundCents(
                t.arrears() + t.farmQueuedRemit());
        if (owed > 0) {
            co.setDebt(co.debt() + owed);
            if (co.debtSince() == 0) {
                co.setDebtSince(System.currentTimeMillis());
            }
            co.debtCreditors().merge(
                    com.argutus.companies.logic.RouteAllSinksMath.factionKey(t.factionId()),
                    owed, Double::sum);
            announce(co, "Charter arrears of " + money(owed) + " to " + factionName(t.factionId())
                    + " remain as company debt owed to that faction treasury.");
            t.setArrears(0);
            t.setFarmQueuedRemit(0);
        }
    }

    private void endCharter(Company co, UUID factionId, boolean evictionGrace) {
        var t = co.charterTerms().remove(factionId);
        if (t != null) {
            settleTermsOnEnd(co, t);
        }
        co.charters().remove(factionId);
        UUID hqLandlord = co.hqKey() == null ? null : co.claimLandlords().get(co.hqKey());
        if (evictionGrace && factionId.equals(hqLandlord)) {
            long graceMs = plugin.getConfig().getLong("tenancy.grace-days", 7) * 86_400_000L;
            co.evictionDeadlines().put(co.hqKey(), System.currentTimeMillis() + graceMs);
        }
    }

    public String charterGrant(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership (Officer+) can grant a charter.";
        }
        if (com.argutus.companies.logic.CharterHistoryMath.charterless(f.governmentId())) {
            return "A " + f.governmentId() + " grants no charter (SPEC 30): "
                    + ("anarchist".equalsIgnoreCase(f.governmentId())
                            ? "there is no state to charter under."
                            : "the companies already rule - tenancy is the instrument.");
        }
        if (target.charters().contains(f.id())) {
            return target.name() + " already holds your charter.";
        }
        // Rent is mandatory and the FIRST period is due at grant: a
        // company that cannot pay gets no charter - no free charter.
        double rent = charterRentFor(f.governmentId());
        String err = paySovereign(target, f.id(), rent, "the first charter rent");
        if (err != null) {
            return "Charter refused: " + err;
        }
        long now = System.currentTimeMillis();
        target.charters().add(f.id());
        target.charterTerms().put(f.id(), new com.argutus.companies.model.CharterTerms(
                f.id(), f.governmentId(), rent, now, now + charterRentPeriodMs(),
                now + charterRenewalPeriodMs()));
        save();
        announce(target, f.name() + " granted your company a charter. First rent "
                + money(rent) + " paid to " + f.name() + " treasury; rent of " + money(rent)
                + " falls due every " + (charterRentPeriodMs()
                        / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                + " days, renewal negotiation in " + (charterRenewalPeriodMs()
                        / com.argutus.companies.logic.CharterHistoryMath.DAY_MS) + " days.");
        return null;
    }

    public String charterRevoke(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership (Officer+) can revoke a charter.";
        }
        if (!target.charters().contains(f.id())) {
            return target.name() + " does not hold your charter.";
        }
        if (com.argutus.companies.logic.CharterHistoryMath.irrevocable(f.governmentId())) {
            return "A republic charter is irrevocable (SPEC 30) - " + target.name()
                    + " keeps it while rent is paid; renewal is rent-only.";
        }
        boolean farmEnded = target.charterTerms().containsKey(f.id())
                && target.charterTerms().get(f.id()).farmSharePercent() > 0;
        endCharter(target, f.id(), true);
        UUID hqLandlord = target.hqKey() == null ? null : target.claimLandlords().get(target.hqKey());
        announce(target, f.name() + " revoked your charter"
                + (farmEnded ? " and its tax farm" : "")
                + (f.id().equals(hqLandlord)
                        ? " - the HQ must move within the grace period." : "."));
        CompanyEvents.charterRevoked(plugin, target, f.name());
        save();
        return null;
    }

    /** The terms a rent payment should settle first: arrears, else earliest due. */
    private com.argutus.companies.model.CharterTerms rentTarget(Company co, UUID factionId) {
        if (factionId != null) {
            return co.charterTerms().get(factionId);
        }
        com.argutus.companies.model.CharterTerms best = null;
        for (var t : co.charterTerms().values()) {
            if (best == null
                    || (t.arrears() > 0 && best.arrears() <= 0)
                    || (t.arrears() > 0) == (best.arrears() > 0)
                            && t.rentDueAt() < best.rentDueAt()) {
                best = t;
            }
        }
        return best;
    }

    /**
     * Pay charter rent (arrears first, else the next period early).
     * Coin from the company treasury always works; the symbolic token
     * form works only when charter-history.token-rent.enabled and the
     * paying CEO carries the token items. Returns a message either way.
     */
    public String payCharterRentFor(Player actor, Company co, UUID factionId, boolean token) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        ensureCharterTerms(co);
        var t = rentTarget(co, factionId);
        if (t == null) {
            return co.name() + " holds no charter with rent terms.";
        }
        double amount = t.arrears() > 0 ? t.arrears() : t.rentAmount();
        if (amount <= 0) {
            return "No charter rent is owed to " + factionName(t.factionId()) + ".";
        }
        boolean curing = t.arrears() > 0;
        if (token) {
            if (!charterTokenRentEnabled()) {
                return "Token rent is disabled on this server "
                        + "(charter-history.token-rent.enabled) - rent is coin only.";
            }
            if (actor == null) {
                return "Token rent is paid from the CEO's inventory - a player must pay it.";
            }
            var tok = charterTokenFor(t.governmentId());
            Material mat = Material.matchMaterial(tok.material());
            if (mat == null) {
                return "The configured token item " + tok.material() + " is not a real item.";
            }
            int sets = curing && t.rentAmount() > 0
                    ? (int) Math.ceil(t.arrears() / t.rentAmount()) : 1;
            int need = tok.count() * sets;
            int have = 0;
            for (ItemStack stack : actor.getInventory().getContents()) {
                if (stack != null && stack.getType() == mat) {
                    have += stack.getAmount();
                }
            }
            if (have < need) {
                return "Token rent to " + factionName(t.factionId()) + " is " + need + "x "
                        + mat.name() + " - you carry " + have + ". Coin rent is always accepted.";
            }
            int toRemove = need;
            for (ItemStack stack : actor.getInventory().getContents()) {
                if (toRemove <= 0) {
                    break;
                }
                if (stack != null && stack.getType() == mat) {
                    int take = Math.min(toRemove, stack.getAmount());
                    stack.setAmount(stack.getAmount() - take);
                    toRemove -= take;
                }
            }
            announce(co, "Charter rent paid in token tribute: " + need + "x " + mat.name()
                    + " to " + factionName(t.factionId()) + " (in place of " + money(amount)
                    + " coin).");
        } else {
            String err = paySovereign(co, t.factionId(), amount,
                    curing ? "charter rent arrears" : "charter rent");
            if (err != null) {
                return err;
            }
            announce(co, "Charter rent " + money(amount) + " paid to "
                    + factionName(t.factionId()) + " treasury"
                    + (curing ? " - arrears cured." : "."));
        }
        if (curing) {
            t.setArrears(0);
            if (t.farmQueuedRemit() <= 0
                    && t.state() == com.argutus.companies.model.CharterTerms.State.VIOLATION) {
                t.setState(com.argutus.companies.logic.CharterHistoryMath.curedState(t));
                announce(co, "Charter standing with " + factionName(t.factionId())
                        + " restored - privileges live again.");
            }
        } else {
            t.setRentDueAt(t.rentDueAt() + charterRentPeriodMs());
        }
        save();
        return "Charter rent settled with " + factionName(t.factionId()) + ": "
                + money(amount) + (token ? " in token tribute" : " coin")
                + "; next rent due in " + Math.max(0,
                        (t.rentDueAt() - System.currentTimeMillis())
                                / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                + " day(s), state " + t.state() + ".";
    }

    /** Generate (once) the sovereign demand when a renewal falls due. */
    private void openRenewalDemand(Company co, com.argutus.companies.model.CharterTerms t, long now) {
        if (t.demandOpen()
                || com.argutus.companies.logic.CharterHistoryMath.rentOnlyRenewal(t.governmentId())) {
            return;
        }
        var demand = com.argutus.companies.logic.CharterHistoryMath.demand(
                t.governmentId(), t.rentAmount());
        t.setDemandRentMultiplier(demand.rentMultiplier());
        t.setDemandFee(demand.fee());
        t.setDemandMonopolyScope(demand.monopolyScope());
        t.setDemandConditions(demand.conditions());
        t.setDemandGeneratedAt(now);
        t.setCounterUsed(false);
        if (t.state() == com.argutus.companies.model.CharterTerms.State.ACTIVE) {
            t.setState(com.argutus.companies.model.CharterTerms.State.DUE);
        }
        announce(co, "Charter renewal due with " + factionName(t.factionId())
                + ": the sovereign demands rent x" + demand.rentMultiplier()
                + " (new rent " + money(com.argutus.companies.logic.CharterHistoryMath
                        .renewedRent(t.rentAmount(), demand.rentMultiplier()))
                + "), a fee of " + money(demand.fee()) + " to " + factionName(t.factionId())
                + " treasury"
                + (demand.monopolyScope() ? ", and exclusive monopoly scope" : "")
                + " - " + demand.conditions()
                + ". The CEO may accept, counter, or relocate "
                + "(/company charter renew accept|counter|relocate).");
    }

    /**
     * Renewal negotiation stance for one charter. Accept pays the
     * demand fee + first rent at the new rate; counter tables a small
     * fee for a bounded chance to halve the concessions (fail = the
     * demand stands); relocate ends the charter with HQ grace.
     */
    public String renewCharterFor(Company co, UUID factionId, String stance) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(co);
        ensureCharterTerms(co);
        var t = factionId != null ? co.charterTerms().get(factionId) : null;
        if (t == null) {
            // Earliest open/due renewal wins.
            for (var cand : co.charterTerms().values()) {
                if ((cand.demandOpen() || com.argutus.companies.logic.CharterHistoryMath
                        .renewalDue(cand, System.currentTimeMillis()))
                        && (t == null || cand.renewalDueAt() < t.renewalDueAt())) {
                    t = cand;
                }
            }
        }
        if (t == null) {
            return co.name() + " has no charter renewal due.";
        }
        String act = stance == null ? "" : stance.trim().toLowerCase();
        long now = System.currentTimeMillis();
        if (com.argutus.companies.logic.CharterHistoryMath.rentOnlyRenewal(t.governmentId())) {
            if (!com.argutus.companies.logic.CharterHistoryMath.renewalDue(t, now)) {
                return "The " + t.governmentId() + " charter with " + factionName(t.factionId())
                        + " is not due for renewal; when it is, renewal is rent-only - "
                        + "no concessions can be demanded.";
            }
            while (t.renewalDueAt() <= now) {
                t.setRenewalDueAt(t.renewalDueAt() + charterRenewalPeriodMs());
            }
            save();
            announce(co, "Charter with " + factionName(t.factionId())
                    + " renewed rent-only at " + money(t.rentAmount())
                    + " per period - no concessions demanded.");
            return "Renewed rent-only with " + factionName(t.factionId()) + ".";
        }
        if (!t.demandOpen()) {
            if (!com.argutus.companies.logic.CharterHistoryMath.renewalDue(t, now)) {
                return "No charter renewal is due with " + factionName(t.factionId()) + " yet.";
            }
            openRenewalDemand(co, t, now);
            save();
        }
        switch (act) {
            case "accept" -> {
                double newRent = com.argutus.companies.logic.CharterHistoryMath
                        .renewedRent(t.rentAmount(), t.demandRentMultiplier());
                double total = com.argutus.companies.logic.CharterHistoryMath
                        .roundCents(t.demandFee() + newRent);
                String err = paySovereign(co, t.factionId(), total,
                        "the charter renewal fee and first rent");
                if (err != null) {
                    return "Renewal refused: " + err + " The demand stands.";
                }
                t.setRentAmount(newRent);
                t.setMonopolyScope(t.demandMonopolyScope());
                t.clearDemand();
                t.setRenewalDueAt(now + charterRenewalPeriodMs());
                t.setRentDueAt(now + charterRentPeriodMs());
                if (t.arrears() <= 0 && t.farmQueuedRemit() <= 0) {
                    t.setState(com.argutus.companies.model.CharterTerms.State.ACTIVE);
                }
                save();
                announce(co, "Charter renewed with " + factionName(t.factionId()) + ": "
                        + money(total) + " paid to " + factionName(t.factionId())
                        + " treasury (fee + first rent); rent is now " + money(newRent)
                        + " per period"
                        + (t.monopolyScope() ? ", exclusive monopoly scope granted" : "") + ".");
                return "Charter renewed with " + factionName(t.factionId())
                        + " at rent " + money(newRent) + ".";
            }
            case "counter" -> {
                if (t.counterUsed()) {
                    return "A counter was already tabled on this renewal - accept the "
                            + "standing demand or relocate.";
                }
                double fee = com.argutus.companies.logic.CharterHistoryMath
                        .counterFee(t.rentAmount());
                String err = paySovereign(co, t.factionId(), fee, "the counter fee");
                if (err != null) {
                    return "Counter refused: " + err;
                }
                t.setCounterUsed(true);
                int standing = com.argutus.companies.logic.CharterHistoryMath.standing(
                        co.treasury(), t.rentAmount(), co.memberCount(), t.violations());
                int chance = com.argutus.companies.logic.CharterHistoryMath
                        .counterChancePercent(t.governmentId(), standing, t.violations());
                boolean landed = com.argutus.companies.logic.CharterHistoryMath
                        .counterSucceeds(random.nextInt(100), chance);
                if (landed) {
                    var softened = com.argutus.companies.logic.CharterHistoryMath.countered(
                            new com.argutus.companies.logic.CharterHistoryMath.Demand(
                                    t.demandRentMultiplier(), t.demandFee(),
                                    t.demandMonopolyScope(), t.demandConditions()));
                    t.setDemandRentMultiplier(softened.rentMultiplier());
                    t.setDemandFee(softened.fee());
                    t.setDemandMonopolyScope(softened.monopolyScope());
                    t.setDemandConditions(softened.conditions());
                }
                save();
                announce(co, "Counter to " + factionName(t.factionId()) + " "
                        + (landed ? "LANDED" : "failed") + " (fee " + money(fee) + " paid to "
                        + factionName(t.factionId()) + " treasury; standing " + standing
                        + ", chance " + chance + "%). Standing demand: rent x"
                        + t.demandRentMultiplier() + ", fee " + money(t.demandFee())
                        + (t.demandMonopolyScope() ? ", monopoly scope" : "") + ".");
                return landed
                        ? "Counter landed - concessions halved. Accept to renew on the softer terms."
                        : "Counter failed - the demand stands. Accept or relocate.";
            }
            case "relocate" -> {
                String name = factionName(t.factionId());
                UUID fid = t.factionId();
                endCharter(co, fid, true);
                save();
                announce(co, "The company relocates: its charter with " + name
                        + " ends. An HQ in " + name + " land must move within the "
                        + plugin.getConfig().getLong("tenancy.grace-days", 7)
                        + "-day grace period (existing HQ relocation path).");
                return "Charter with " + name + " ended by relocation; HQ grace running "
                        + "where the HQ sits in its land.";
            }
            default -> {
                return "Stance must be accept, counter, or relocate.";
            }
        }
    }

    // ---------- tax farming ----------

    /** The company farming a faction's taxes right now, or null. One farm per faction. */
    public Company taxFarmHolder(UUID factionId, long now) {
        if (factionId == null) {
            return null;
        }
        for (Company co : companies.values()) {
            var t = co.charterTerms().get(factionId);
            if (t != null && t.farmContracted(now)) {
                return co;
            }
        }
        return null;
    }

    public String taxFarmGrant(Player actor, Company target, Double sharePercent) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership (Officer+) can grant a tax farm.";
        }
        ensureCharterTerms(target);
        var t = target.charterTerms().get(f.id());
        if (t == null || !target.charters().contains(f.id())) {
            return target.name() + " must hold your charter before it can farm your taxes.";
        }
        if (!charterPrivileged(target, f.id())) {
            return target.name() + "'s charter is in VIOLATION - cure the arrears first.";
        }
        long now = System.currentTimeMillis();
        Company holder = taxFarmHolder(f.id(), now);
        if (holder != null && holder != target) {
            return holder.name() + " already farms " + f.name()
                    + "'s taxes - one farm per faction.";
        }
        double share = sharePercent == null
                ? com.argutus.companies.logic.CharterHistoryMath.clampFarmShare(
                        plugin.getConfig().getDouble("charter-history.farm.default-share-percent",
                                com.argutus.companies.logic.CharterHistoryMath
                                        .DEFAULT_FARM_SHARE_PERCENT))
                : sharePercent;
        if (!com.argutus.companies.logic.CharterHistoryMath.farmShareInBounds(share)) {
            return "Farm share must be between "
                    + com.argutus.companies.logic.CharterHistoryMath.FARM_SHARE_MIN_PERCENT
                    + "% and "
                    + com.argutus.companies.logic.CharterHistoryMath.FARM_SHARE_MAX_PERCENT + "%.";
        }
        t.setFarmSharePercent(share);
        t.setFarmTerritory(f.name());
        t.setFarmExpiresAt(now + charterRenewalPeriodMs());
        t.setFarmSuspended(false);
        save();
        announce(target, f.name() + " granted your company the tax farm of " + f.name()
                + ": keep " + share + "% of taxes collected through company paths, remit "
                + "the rest to " + f.name() + " treasury, for "
                + (charterRenewalPeriodMs()
                        / com.argutus.companies.logic.CharterHistoryMath.DAY_MS) + " days.");
        return null;
    }

    public String taxFarmRevoke(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        boolean ownCeo = target.roleOf(actor.getUniqueId()) == Role.CEO;
        UUID factionId = f != null ? f.id() : null;
        if (factionId == null && ownCeo) {
            // The CEO surrenders the company's (single) farm.
            for (var t : target.charterTerms().values()) {
                if (t.farmSharePercent() > 0) {
                    factionId = t.factionId();
                    break;
                }
            }
        }
        if (factionId == null) {
            return "Only faction leadership (Officer+) or the farming CEO can end a tax farm.";
        }
        var t = target.charterTerms().get(factionId);
        if (t == null || t.farmSharePercent() <= 0) {
            return target.name() + " holds no tax farm from " + factionName(factionId) + ".";
        }
        String territory = t.farmTerritory();
        t.clearFarm();
        save();
        announce(target, "The tax farm of " + territory + " has ended. Ledger: collected "
                + money(t.farmCollected()) + ", kept " + money(t.farmKept()) + ", remitted "
                + money(t.farmRemitted()) + " to " + factionName(factionId) + " treasury"
                + (t.farmQueuedRemit() > 0
                        ? ", " + money(t.farmQueuedRemit()) + " still queued to remit" : "")
                + ".");
        return null;
    }

    /**
     * Credit one collected tax to its sovereign, splitting through an
     * active tax farm when one holds the faction: kept share to the
     * farmer's treasury, remainder remitted to the faction treasury,
     * exact to the cent, ledger updated. A failed remit queues on the
     * farm record, suspends the farm, and records a charter
     * VIOLATION (legitimacy interlock) - the kept share is not clawed
     * back and no cent is burned. Returns the announce segment, or
     * null when nothing could be credited (caller refunds the payer).
     */
    private String creditTaxWithFarm(UUID factionId, double amount, String source) {
        if (factionId == null || amount <= 0) {
            return null;
        }
        long now = System.currentTimeMillis();
        Company farmer = taxFarmHolder(factionId, now);
        var t = farmer == null ? null : farmer.charterTerms().get(factionId);
        if (farmer == null || t == null || !t.farmActive(now)) {
            if (factions != null && factions.treasuryDeposit(factionId, amount)) {
                return "to " + factionName(factionId) + " treasury";
            }
            return null;
        }
        var split = com.argutus.companies.logic.CharterHistoryMath
                .farmSplit(amount, t.farmSharePercent());
        farmer.treasuryDeposit(split.kept());
        t.setFarmCollected(com.argutus.companies.logic.CharterHistoryMath
                .roundCents(t.farmCollected() + amount));
        t.setFarmKept(com.argutus.companies.logic.CharterHistoryMath
                .roundCents(t.farmKept() + split.kept()));
        boolean remitted = split.remit() <= 0
                || (factions != null && factions.treasuryDeposit(factionId, split.remit()));
        if (remitted) {
            t.setFarmRemitted(com.argutus.companies.logic.CharterHistoryMath
                    .roundCents(t.farmRemitted() + split.remit()));
        } else {
            t.setFarmQueuedRemit(com.argutus.companies.logic.CharterHistoryMath
                    .roundCents(t.farmQueuedRemit() + split.remit()));
            t.setFarmSuspended(true);
            t.setViolations(t.violations() + 1);
            t.setState(com.argutus.companies.model.CharterTerms.State.VIOLATION);
            plugin.getLogger().warning("SPEC 30: tax-farm remit of " + money(split.remit())
                    + " (" + source + ") to " + factionName(factionId) + " failed - queued on "
                    + farmer.name() + "'s farm record, farm suspended, charter VIOLATION.");
            announce(farmer, "Tax-farm remit of " + money(split.remit()) + " to "
                    + factionName(factionId) + " treasury FAILED - queued for retry, the farm "
                    + "is suspended and the charter is in VIOLATION until it lands.");
            save();
        }
        return "split by tax farm: " + money(split.kept()) + " kept by " + farmer.name()
                + " (" + t.farmSharePercent() + "% farm share), " + money(split.remit())
                + (remitted ? " remitted to " : " queued to remit to ")
                + factionName(factionId) + " treasury";
    }

    // ---------- charter beat (minute tick via govTick; owner-cycle) ----------

    /**
     * Rent due dates, renewal demands, farm expiry and queued-remit
     * retries. A missed rent retries the auto-debit once at the due
     * beat, then records arrears + a VIOLATION (privileges suspended)
     * until the CEO/NPC pays arrears to cure.
     */
    public void charterTick() {
        if (crossServerDegraded()) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean dirty = false;
        for (Company co : new ArrayList<>(companies.values())) {
            if (!ownsCycle(co)) {
                continue;
            }
            for (var t : ensureCharterTerms(co)) {
                dirty = true;
                announce(co, "Charter rent terms recorded with " + factionName(t.factionId())
                        + ": rent " + money(t.rentAmount()) + " every "
                        + (charterRentPeriodMs()
                                / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                        + " days, first due one period out - no retroactive rent.");
            }
            for (var t : new ArrayList<>(co.charterTerms().values())) {
                // Queued farm remit retry (legitimacy interlock cure).
                if (t.farmQueuedRemit() > 0 && factions != null
                        && factions.treasuryDeposit(t.factionId(), t.farmQueuedRemit())) {
                    double queued = t.farmQueuedRemit();
                    t.setFarmQueuedRemit(0);
                    t.setFarmRemitted(com.argutus.companies.logic.CharterHistoryMath
                            .roundCents(t.farmRemitted() + queued));
                    t.setFarmSuspended(false);
                    if (t.arrears() <= 0
                            && t.state() == com.argutus.companies.model.CharterTerms.State.VIOLATION) {
                        t.setState(com.argutus.companies.logic.CharterHistoryMath.curedState(t));
                    }
                    dirty = true;
                    announce(co, "Queued tax-farm remit of " + money(queued) + " landed in "
                            + factionName(t.factionId()) + " treasury - farm suspension lifted.");
                }
                // Farm expiry.
                if (t.farmSharePercent() > 0 && t.farmExpiresAt() > 0
                        && t.farmExpiresAt() <= now) {
                    String territory = t.farmTerritory();
                    t.clearFarm();
                    dirty = true;
                    announce(co, "The tax farm of " + territory + " has expired. Ledger: "
                            + "collected " + money(t.farmCollected()) + ", kept "
                            + money(t.farmKept()) + ", remitted " + money(t.farmRemitted())
                            + " to " + factionName(t.factionId()) + " treasury.");
                }
                // Renewal.
                if (com.argutus.companies.logic.CharterHistoryMath.renewalDue(t, now)) {
                    if (com.argutus.companies.logic.CharterHistoryMath
                            .rentOnlyRenewal(t.governmentId())) {
                        while (t.renewalDueAt() <= now) {
                            t.setRenewalDueAt(t.renewalDueAt() + charterRenewalPeriodMs());
                        }
                        dirty = true;
                        announce(co, "Charter with " + factionName(t.factionId())
                                + " renewed rent-only at " + money(t.rentAmount())
                                + " per period - no concessions demanded.");
                    } else if (!t.demandOpen()) {
                        openRenewalDemand(co, t, now);
                        dirty = true;
                    }
                }
                // Rent due: auto-debit, one retry, then VIOLATION.
                int guard = 0;
                while (com.argutus.companies.logic.CharterHistoryMath.rentDue(t, now)
                        && guard++ < 12) {
                    double rent = t.rentAmount();
                    String err = paySovereign(co, t.factionId(), rent, "charter rent");
                    if (err != null) {
                        err = paySovereign(co, t.factionId(), rent, "charter rent (retry)");
                    }
                    t.setRentDueAt(t.rentDueAt() + charterRentPeriodMs());
                    dirty = true;
                    if (err == null) {
                        announce(co, "Charter rent " + money(rent) + " paid to "
                                + factionName(t.factionId()) + " treasury.");
                    } else {
                        t.setArrears(com.argutus.companies.logic.CharterHistoryMath
                                .roundCents(t.arrears() + rent));
                        t.setViolations(t.violations() + 1);
                        t.setState(com.argutus.companies.model.CharterTerms.State.VIOLATION);
                        if (t.farmSharePercent() > 0) {
                            t.setFarmSuspended(true);
                        }
                        announce(co, "Charter rent of " + money(rent) + " to "
                                + factionName(t.factionId()) + " MISSED - arrears now "
                                + money(t.arrears()) + ", charter in VIOLATION ("
                                + t.violations() + " total): first-window, monopoly and "
                                + "tax-farm privileges are suspended until arrears are paid "
                                + "(/company charter rent).");
                    }
                }
            }
        }
        if (dirty) {
            save();
        }
    }

    /** Human terms lines for command/GUI (amounts + recipients named). */
    public List<String> charterTermsLines(Company co) {
        ensureCharterTerms(co);
        List<String> lines = new ArrayList<>();
        long now = System.currentTimeMillis();
        if (co.charters().isEmpty()) {
            lines.add(co.name() + " holds no charter.");
            return lines;
        }
        for (UUID factionId : co.charters()) {
            var t = co.charterTerms().get(factionId);
            if (t == null) {
                lines.add("Charter: " + factionName(factionId) + " (terms migrate on the owner server).");
                continue;
            }
            lines.add("Charter: " + factionName(factionId) + " (" + t.governmentId() + ") - "
                    + t.state() + ", rent " + money(t.rentAmount()) + " to "
                    + factionName(factionId) + " treasury every "
                    + (charterRentPeriodMs()
                            / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                    + "d, next due in " + Math.max(0, (t.rentDueAt() - now)
                            / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                    + "d, renewal in " + Math.max(0, (t.renewalDueAt() - now)
                            / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                    + "d, violations " + t.violations()
                    + (t.arrears() > 0 ? ", ARREARS " + money(t.arrears()) : "")
                    + (t.monopolyScope() ? ", monopoly scope" : "") + ".");
            if (t.demandOpen()) {
                lines.add("  Renewal demand: rent x" + t.demandRentMultiplier() + " (new rent "
                        + money(com.argutus.companies.logic.CharterHistoryMath
                                .renewedRent(t.rentAmount(), t.demandRentMultiplier()))
                        + "), fee " + money(t.demandFee()) + " to " + factionName(factionId)
                        + " treasury" + (t.demandMonopolyScope() ? ", monopoly scope" : "")
                        + " - " + t.demandConditions()
                        + ". /company charter renew accept|counter|relocate");
            }
            if (t.farmSharePercent() > 0) {
                lines.add("  Tax farm of " + t.farmTerritory() + ": keep "
                        + t.farmSharePercent() + "%, remit the rest to "
                        + factionName(factionId) + " treasury"
                        + (t.farmSuspended() ? " (SUSPENDED)" : "")
                        + ", expires in " + Math.max(0, (t.farmExpiresAt() - now)
                                / com.argutus.companies.logic.CharterHistoryMath.DAY_MS)
                        + "d. Ledger: collected " + money(t.farmCollected()) + ", kept "
                        + money(t.farmKept()) + ", remitted " + money(t.farmRemitted())
                        + (t.farmQueuedRemit() > 0
                                ? ", queued " + money(t.farmQueuedRemit()) : "") + ".");
            }
        }
        return lines;
    }

    // ---------- SPEC 30 public API (NPCs reflective surface) ----------

    /**
     * Charter terms for a company as plain maps/lists/numbers/strings
     * (reflective-safe). Top-level keys mirror the earliest-due
     * charter; "charters" carries every charter's full terms.
     */
    public Map<String, Object> charterTerms(UUID companyId) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        Company co = byId(companyId);
        out.put("present", co != null);
        out.put("company-id", companyId == null ? null : companyId.toString());
        if (co == null) {
            out.put("charters", List.of());
            return out;
        }
        refreshCompany(co);
        if (!ensureCharterTerms(co).isEmpty()) {
            save();
        }
        List<Map<String, Object>> all = new ArrayList<>();
        com.argutus.companies.model.CharterTerms first = rentTarget(co, null);
        for (var t : co.charterTerms().values()) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("faction-id", t.factionId().toString());
            m.put("faction-name", factionName(t.factionId()));
            m.put("government-id", t.governmentId());
            m.put("rent-amount", t.rentAmount());
            m.put("granted-at", t.grantedAt());
            m.put("rent-due-at", t.rentDueAt());
            m.put("renewal-due-at", t.renewalDueAt());
            m.put("state", t.state().name());
            m.put("monopoly-scope", t.monopolyScope());
            m.put("violations", t.violations());
            m.put("arrears", t.arrears());
            m.put("demand-open", t.demandOpen());
            m.put("demand-rent-multiplier", t.demandRentMultiplier());
            m.put("demand-fee", t.demandFee());
            m.put("demand-monopoly-scope", t.demandMonopolyScope());
            m.put("demand-conditions", t.demandConditions());
            m.put("farm-share-percent", t.farmSharePercent() > 0 ? t.farmSharePercent() : null);
            m.put("farm-territory", t.farmTerritory());
            m.put("farm-expires-at", t.farmExpiresAt());
            m.put("farm-suspended", t.farmSuspended());
            m.put("farm-collected", t.farmCollected());
            m.put("farm-remitted", t.farmRemitted());
            m.put("farm-kept", t.farmKept());
            m.put("farm-queued-remit", t.farmQueuedRemit());
            all.add(m);
        }
        out.put("charters", all);
        out.put("faction-id", first == null ? null : first.factionId().toString());
        out.put("government-id", first == null ? null : first.governmentId());
        out.put("rent-amount", first == null ? 0.0 : first.rentAmount());
        out.put("rent-due-at", first == null ? 0L : first.rentDueAt());
        out.put("renewal-due-at", first == null ? 0L : first.renewalDueAt());
        out.put("state", first == null ? "NONE" : first.state().name());
        out.put("violations", first == null ? 0 : first.violations());
        out.put("arrears", first == null ? 0.0 : first.arrears());
        out.put("token-rent-enabled", charterTokenRentEnabled());
        return out;
    }

    /** NPC stance: pay arrears / next rent in coin from the treasury. */
    public boolean payCharterRent(UUID companyId) {
        Company co = byId(companyId);
        if (co == null) {
            return false;
        }
        String result = payCharterRentFor(null, co, null, false);
        return result != null && result.startsWith("Charter rent settled");
    }

    /** NPC stance: accept|counter|relocate the earliest due renewal. */
    public String renewCharter(UUID companyId, String stance) {
        Company co = byId(companyId);
        if (co == null) {
            return "No such company.";
        }
        return renewCharterFor(co, null, stance);
    }

    /** The farm on a faction: company-id + share-percent, or nulls when none. */
    public Map<String, Object> taxFarmTerms(UUID factionId) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        long now = System.currentTimeMillis();
        Company holder = taxFarmHolder(factionId, now);
        var t = holder == null ? null : holder.charterTerms().get(factionId);
        out.put("faction-id", factionId == null ? null : factionId.toString());
        out.put("company-id", holder == null ? null : holder.id().toString());
        out.put("company-name", holder == null ? null : holder.name());
        out.put("share-percent", t == null ? null : t.farmSharePercent());
        out.put("territory", t == null ? null : t.farmTerritory());
        out.put("expires-at", t == null ? 0L : t.farmExpiresAt());
        out.put("suspended", t != null && (t.farmSuspended() || !t.farmActive(now)));
        out.put("collected", t == null ? 0.0 : t.farmCollected());
        out.put("remitted", t == null ? 0.0 : t.farmRemitted());
        out.put("kept", t == null ? 0.0 : t.farmKept());
        out.put("queued-remit", t == null ? 0.0 : t.farmQueuedRemit());
        return out;
    }

    /**
     * NPCs-side tax collection seam: credit the farming company's
     * contracted share of a tax NPCs collected for its sovereign.
     * The amount is the share itself (NPCs remits the rest); the
     * ledger books it as collected+kept under the named source.
     */
    public boolean creditTaxFarmShare(UUID companyId, double amount, String source) {
        Company co = byId(companyId);
        if (co == null || amount <= 0 || crossServerDegraded()) {
            return false;
        }
        refreshCompany(co);
        long now = System.currentTimeMillis();
        for (var t : co.charterTerms().values()) {
            if (t.farmActive(now)) {
                double credit = com.argutus.companies.logic.CharterHistoryMath.roundCents(amount);
                co.treasuryDeposit(credit);
                t.setFarmCollected(com.argutus.companies.logic.CharterHistoryMath
                        .roundCents(t.farmCollected() + credit));
                t.setFarmKept(com.argutus.companies.logic.CharterHistoryMath
                        .roundCents(t.farmKept() + credit));
                announce(co, "Tax-farm share " + money(credit) + " credited to the treasury"
                        + " (farm of " + t.farmTerritory() + ", "
                        + (source == null || source.isBlank() ? "NPC tax collection" : source)
                        + ").");
                save();
                return true;
            }
        }
        return false;
    }


    public String monopolyGrant(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, true);
        if (f == null) {
            return "Only the faction leader can grant a monopoly.";
        }
        if (!"monarchy".equalsIgnoreCase(f.governmentId())) {
            return "Only a Monarchy grants trade monopolies.";
        }
        if (target.industry() == null) {
            return target.name() + " has no industry to monopolize.";
        }
        if (!target.charters().contains(f.id())) {
            return target.name() + " must hold your charter first.";
        }
        if (!charterPrivileged(target, f.id())) {
            return target.name() + "'s charter is in VIOLATION - no monopoly until arrears are cured.";
        }
        // One active monopoly per good per crown (balance note).
        for (Company other : companies.values()) {
            if (other.monopolyFaction() != null && other.monopolyFaction().equals(f.id())
                    && other.monopolyExpiresAt() > System.currentTimeMillis()
                    && target.industry().equals(other.monopolyIndustry())) {
                return "Your crown already granted the " + target.industry() + " monopoly to " + other.name() + ".";
            }
        }
        long days = plugin.getConfig().getLong("government-actions.monopoly-days", 14);
        target.setMonopoly(f.id(), target.industry(), System.currentTimeMillis() + days * 86_400_000L);
        announce(target, f.name() + " granted your company the " + target.industry() + " monopoly for " + days + " days.");
        save();
        return null;
    }

    public String bless(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership can bless a company.";
        }
        if (!"theocracy".equalsIgnoreCase(f.governmentId())) {
            return "Only a Theocracy blesses companies.";
        }
        target.setBlessedBy(f.id());
        announce(target, f.name() + " blessed your company - the faith premium applies to your exchange sales.");
        save();
        return null;
    }

    public String declareUnholy(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, true);
        if (f == null) {
            return "Only the faction leader can declare a trade unholy.";
        }
        if (!"theocracy".equalsIgnoreCase(f.governmentId())) {
            return "Only a Theocracy declares trades unholy.";
        }
        boolean operates = target.claimLandlords().containsValue(f.id());
        if (!operates) {
            return target.name() + " does not operate in your territory.";
        }
        target.setTradeSuspended(!target.tradeSuspended());
        target.setSuspendedBy(target.tradeSuspended() ? f.id() : null);
        announce(target, target.tradeSuspended()
                ? f.name() + " declared your industry UNHOLY - your trade is suspended."
                : f.name() + " lifted the unholy declaration on your company.");
        save();
        return null;
    }

    public String vassalGrant(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership can take a vassal company.";
        }
        if (!"feudal".equalsIgnoreCase(f.governmentId())) {
            return "Only a Feudal lord takes vassal companies.";
        }
        target.setVassalOf(f.id());
        announce(target, f.name() + " took your company as a vassal - land grants (cheaper claims) apply in its territory.");
        save();
        return null;
    }

    public String requisition(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, true);
        if (f == null) {
            return "Only the faction leader can requisition.";
        }
        if (!"junta".equalsIgnoreCase(f.governmentId())) {
            return "Only a Junta requisitions company land.";
        }
        if (!climateOf(f.governmentId()).seizuresAllowed()) {
            return "Seizures are not possible under this government.";
        }
        long cooldownMs = plugin.getConfig().getLong("government-actions.requisition-cooldown-days", 7) * 86_400_000L;
        if (!govCooldownReady(f.id(), "requisition", cooldownMs)) {
            return "Requisition is on cooldown for your regime.";
        }
        int count = plugin.getConfig().getInt("government-actions.requisition-claims", 1);
        List<String> seized = new ArrayList<>();
        for (String key : new ArrayList<>(target.claims())) {
            if (seized.size() >= count) {
                break;
            }
            if (key.equals(target.hqKey())) {
                continue;
            }
            if (f.id().equals(target.claimLandlords().get(key))) {
                seized.add(key);
            }
        }
        if (seized.isEmpty()) {
            return target.name() + " has no non-HQ claims in your territory to requisition.";
        }
        double perClaim = plugin.getConfig().getDouble("land.claim-cost", 25)
                * climateOf(f.governmentId()).contractRate();
        double compensation = perClaim * seized.size();
        if (!factions.treasuryWithdraw(f.id(), compensation)) {
            return "Your faction treasury cannot fund the requisition compensation (" + money(compensation) + ").";
        }
        for (String key : seized) {
            target.claims().remove(key);
            target.claimLandlords().remove(key);
            target.evictionDeadlines().remove(key);
        }
        target.treasuryDeposit(compensation);
        govStamp(f.id(), "requisition");
        announce(target, f.name() + " requisitioned " + seized.size() + " of your claims (compensation "
                + money(compensation) + " paid).");
        CompanyEvents.requisition(plugin, target, f.name());
        save();
        return null;
    }

    public String nationalize(Player actor, Company target) {
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, true);
        if (f == null) {
            return "Only the faction leader can nationalize.";
        }
        if (!"fascist".equalsIgnoreCase(f.governmentId())) {
            return "Only a Fascist state nationalizes companies.";
        }
        if (!climateOf(f.governmentId()).seizuresAllowed()) {
            return "Seizures are not possible under this government.";
        }
        UUID hqLandlord = target.hqKey() == null ? null : target.claimLandlords().get(target.hqKey());
        if (!f.id().equals(hqLandlord)) {
            return "Nationalization reaches only companies HQ'd in your territory.";
        }
        long cooldownMs = plugin.getConfig().getLong("government-actions.nationalize-cooldown-days", 30) * 86_400_000L;
        if (!govCooldownReady(f.id(), "nationalize", cooldownMs)) {
            return "Nationalization is on cooldown for your state.";
        }
        // Nationalize EXECUTION is structural (20.4, L5): on a
        // company owned by the other server it files - before any
        // treasury is seized - and the owner executes it whole.
        String gate = structuralGate(actor, target, "nationalize");
        if (gate != null) {
            return gate;
        }
        double seized = target.treasury();
        target.setTreasury(0);
        factions.treasuryDeposit(f.id(), seized);
        govStamp(f.id(), "nationalize");
        CompanyEvents.nationalized(plugin, target, f.name());
        disbandCompany(target, "nationalized by " + f.name() + " - treasury of " + money(seized) + " seized", actor.getName());
        save();
        return null;
    }

    public String collectivizeCall(Player actor, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(target);
        FactionsHook.FactionInfo f = actorFaction(actor, true);
        if (f == null) {
            return "Only the faction leader can call a collectivization.";
        }
        if (!"collective".equalsIgnoreCase(f.governmentId())) {
            return "Only a Collective collectivizes companies.";
        }
        if (!target.claimLandlords().containsValue(f.id())) {
            return target.name() + " does not operate in your territory.";
        }
        if (collectivizeVotes.containsKey(target.id())) {
            return "A collectivization vote is already running at " + target.name() + ".";
        }
        // Collectivize execution is structural (20.4, L5): on the
        // peer's company the call files and the owner opens the vote.
        String gate = structuralGate(actor, target, "collectivize");
        if (gate != null) {
            return gate;
        }
        long hours = plugin.getConfig().getLong("government-actions.collectivize-vote-hours", 24);
        collectivizeVotes.put(target.id(), new CollectivizeVote(f.id(), System.currentTimeMillis() + hours * 3_600_000L));
        announce(target, f.name() + " has called a COLLECTIVIZATION vote among your employees. "
                + "Employees: /company collectivize vote");
        save();
        return null;
    }

    public String collectivizeVote(Player voter, Company co) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        CollectivizeVote vote = collectivizeVotes.get(co.id());
        if (vote == null) {
            return "No collectivization vote is running at your company.";
        }
        if (co.roleOf(voter.getUniqueId()) != Role.EMPLOYEE) {
            return "Only employees vote in a collectivization.";
        }
        vote.votes.add(voter.getUniqueId());
        announce(co, voter.getName() + " voted to collectivize (" + vote.votes.size()
                + "/" + VoteMath.majorityOf(co.employees().size()) + " employees needed).");
        checkCollectivize(co);
        return null;
    }

    public void checkCollectivize(Company co) {
        if (crossServerDegraded()) {
            return; // installing the successor CEO is a book write: waits out degraded mode
        }
        CollectivizeVote vote = collectivizeVotes.get(co.id());
        if (vote == null) {
            return;
        }
        boolean passed = VoteMath.passes(vote.votes.size(), co.employees().size());
        boolean expired = System.currentTimeMillis() >= vote.endsAt;
        if (!passed && !expired) {
            return;
        }
        collectivizeVotes.remove(co.id());
        if (passed && !co.employees().isEmpty()) {
            // The workforce takes over: longest-serving employee becomes CEO.
            UUID successor = null;
            long earliest = Long.MAX_VALUE;
            for (Map.Entry<UUID, Long> e : co.employees().entrySet()) {
                if (e.getValue() < earliest) {
                    earliest = e.getValue();
                    successor = e.getKey();
                }
            }
            UUID oldCeo = co.ceo();
            co.employees().remove(successor);
            co.setCeo(successor);
            co.employees().put(oldCeo, System.currentTimeMillis());
            FactionsHook.FactionInfo f = factions == null ? null : factions.byId(vote.factionId, null);
            announce(co, "The workers have collectivized the company: " + playerName(successor)
                    + " leads it now. The old CEO is an employee.");
            CompanyEvents.collectivized(plugin, co, f == null ? "the Collective" : f.name());
        } else {
            announce(co, "The collectivization vote failed.");
        }
        save();
    }

    /** Minute tick: collectivize vote expiry + Technocracy audits. */
    public void govTick() {
        if (crossServerDegraded()) {
            return; // audits write certification/freeze state to the book: they wait
        }
        charterTick(); // SPEC 30 rent/renewal/farm beat (owner-cycle inside)
        for (Company co : new ArrayList<>(companies.values())) {
            if (collectivizeVotes.containsKey(co.id())) {
                checkCollectivize(co);
            }
        }
        long auditIntervalMs = plugin.getConfig().getLong("government-actions.audit-interval-days", 3) * 86_400_000L;
        long now = System.currentTimeMillis();
        for (Company co : companies.values()) {
            if (!"technocracy".equalsIgnoreCase(hqGovernment(co))) {
                continue;
            }
            if (now - co.lastAuditAt() < auditIntervalMs) {
                continue;
            }
            co.setLastAuditAt(now);
            double weeklyUpkeep = plugin.getConfig().getDouble("land.upkeep-per-chunk", 2) * co.claims().size() * 7;
            if (co.treasury() >= weeklyUpkeep && !co.inDebt()) {
                co.setCertifiedUntil(now + auditIntervalMs);
                co.setExpansionFrozen(false);
                announce(co, "Technocracy audit PASSED - the company is certified (efficiency boosts live).");
            } else {
                co.setCertifiedUntil(0);
                co.setExpansionFrozen(true);
                announce(co, "Technocracy audit FAILED - expansion is frozen until the next audit.");
            }
            save();
        }
    }

    // ---------- corporate espionage (SPEC section 10) ----------

    public String spyIntel(Player actor, Company mine, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(mine);
        refreshCompany(target);
        if (mine.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only a CEO runs espionage.";
        }
        if (mine == target) {
            return "You cannot spy on your own company.";
        }
        double cost = plugin.getConfig().getDouble("espionage.intel-cost", 100);
        if (!mine.treasuryWithdraw(cost)) {
            return "The treasury cannot cover the intel mission (" + money(cost) + ").";
        }
        // SPEC 26: the intel fee is paid to the broker in the target's
        // jurisdiction - the target HQ faction treasury, else the
        // target's endowment fund. Never burned.
        String intelRecipient = creditJurisdictionOrEndowment(target, cost, "espionage intel fee");
        boolean mole = hasMoleIn(mine, target);
        int chance = EspionageMath.successChance(
                plugin.getConfig().getInt("espionage.base-chance", 60),
                hqGovernment(mine), hqGovernment(target), mole);
        boolean success = random.nextInt(100) < chance;
        save();
        if (!success) {
            maybeAttribute(actor, mine, target, false);
            return "The intel mission failed - your agents found nothing. (Fee " + money(cost)
                    + " paid to " + intelRecipient + ".)";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("INTEL on ").append(target.name()).append(": treasury ").append(money(target.treasury()))
                .append(", claims ").append(target.claims().size())
                .append(", members ").append(target.memberCount())
                .append(", industry ").append(target.industry() == null ? "none" : target.industry())
                .append(", CEO ").append(playerName(target.ceo()))
                .append(", debt ").append(money(target.debt()))
                .append(". (Fee ").append(money(cost)).append(" paid to ").append(intelRecipient).append(".)");
        if (target.hqKey() != null) {
            sb.append(" HQ at ").append(target.hqKey()).append(".");
        }
        maybeAttribute(actor, mine, target, true);
        return sb.toString();
    }

    public String spySiphon(Player actor, Company mine, Company target) {
        String refusal = sharedRefusalOrNull();
        if (refusal != null) {
            return refusal;
        }
        refreshCompany(mine);
        refreshCompany(target);
        if (mine.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only a CEO runs espionage.";
        }
        if (mine == target) {
            return "You cannot siphon your own company.";
        }
        double cost = plugin.getConfig().getDouble("espionage.siphon-cost", 250);
        if (!mine.treasuryWithdraw(cost)) {
            return "The treasury cannot cover the siphon operation (" + money(cost) + ").";
        }
        // SPEC 26: the operation cost is paid into the target's
        // jurisdiction - target HQ faction treasury, else the target's
        // endowment fund. Never burned.
        String siphonRecipient = creditJurisdictionOrEndowment(target, cost, "espionage siphon cost");
        boolean mole = hasMoleIn(mine, target);
        int chance = EspionageMath.successChance(
                plugin.getConfig().getInt("espionage.base-chance", 60),
                hqGovernment(mine), hqGovernment(target), mole);
        boolean success = random.nextInt(100) < chance;
        if (!success) {
            maybeAttribute(actor, mine, target, false);
            save();
            return "The siphon operation failed. (Cost " + money(cost) + " paid to " + siphonRecipient + ".)";
        }
        double amount = EspionageMath.siphonAmount(target.treasury(),
                plugin.getConfig().getDouble("espionage.siphon-percent", 10));
        if (amount <= 0) {
            save();
            return "The siphon found an empty treasury. (Cost " + money(cost) + " paid to " + siphonRecipient + ".)";
        }
        target.treasuryWithdraw(amount);
        mine.treasuryDeposit(amount);
        announce(target, "Funds are missing from the treasury - a rival siphon took " + money(amount) + ".");
        maybeAttribute(actor, mine, target, true);
        save();
        return "Siphon successful: " + money(amount) + " moved from " + target.name()
                + " to your treasury. (Cost " + money(cost) + " paid to " + siphonRecipient + ".)";
    }

    private boolean hasMoleIn(Company home, Company target) {
        for (Map.Entry<UUID, UUID> e : store.moles().entrySet()) {
            if (e.getValue().equals(home.id()) && target.employees().containsKey(e.getKey())) {
                return true;
            }
        }
        return false;
    }

    private void maybeAttribute(Player actor, Company mine, Company target, boolean success) {
        if (random.nextInt(100) < EspionageMath.attributionChance(success)) {
            announce(target, "Your security traced the operation back to " + mine.name() + ".");
        }
    }

    /** Become a mole: you must be an employee of another company while your CEO (home) accepts you. */
    public String moleRegister(Player mole, Company home) {
        Company employed = companyOf(mole.getUniqueId());
        if (employed == null || employed == home) {
            return "You must be an employee inside a target company to run as a mole.";
        }
        if (employed.roleOf(mole.getUniqueId()) != Role.EMPLOYEE) {
            return "Only plain employees can be moles (board members are too visible).";
        }
        store.moles().put(mole.getUniqueId(), home.id());
        save();
        return null;
    }

    public void moleRemove(UUID player) {
        store.moles().remove(player);
    }

    public boolean isMole(UUID player) {
        return store.moles().containsKey(player);
    }

    // ---------- company storage (SPEC section 12) ----------

    public Inventory openStorage(Player player, Company co) {
        Inventory inv = openStorages.get(co.id());
        if (inv == null) {
            int rows = plugin.getConfig().getInt("perks.storage-rows", 3);
            inv = Bukkit.createInventory(null, rows * 9, color("&6🏢 " + co.name() + " storage"));
            ItemStack[] contents = deserializeStorage(co.storageData());
            if (contents != null) {
                inv.setContents(contents);
            }
            openStorages.put(co.id(), inv);
        }
        player.openInventory(inv);
        return inv;
    }

    public void persistStorage(Company co) {
        Inventory inv = openStorages.get(co.id());
        if (inv == null) {
            return;
        }
        co.setStorageData(serializeStorage(inv.getContents()));
    }

    public Company storageOwner(Inventory inv) {
        for (Map.Entry<UUID, Inventory> e : openStorages.entrySet()) {
            if (e.getValue() == inv) {
                return byId(e.getKey());
            }
        }
        return null;
    }

    private String serializeStorage(ItemStack[] contents) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            BukkitObjectOutputStream bos = new BukkitObjectOutputStream(out);
            bos.writeInt(contents.length);
            for (ItemStack item : contents) {
                bos.writeObject(item);
            }
            bos.close();
            return Base64Coder.encodeLines(out.toByteArray());
        } catch (Exception e) {
            plugin.getLogger().warning("Storage serialize failed: " + e.getMessage());
            return null;
        }
    }

    private ItemStack[] deserializeStorage(String data) {
        if (data == null || data.isBlank()) {
            return null;
        }
        try {
            ByteArrayInputStream in = new ByteArrayInputStream(Base64Coder.decodeLines(data));
            BukkitObjectInputStream bis = new BukkitObjectInputStream(in);
            int size = bis.readInt();
            ItemStack[] contents = new ItemStack[size];
            for (int i = 0; i < size; i++) {
                contents[i] = (ItemStack) bis.readObject();
            }
            bis.close();
            return contents;
        } catch (Exception e) {
            plugin.getLogger().warning("Storage deserialize failed: " + e.getMessage());
            return null;
        }
    }
}
