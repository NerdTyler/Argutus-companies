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
    private Economy economy;
    private FactionsHook factions;
    private CoreHook core;
    private NpcsHook npcs;
    private BankManager bank;

    private final Map<UUID, Company> companies = new HashMap<>();
    private final Map<UUID, UUID> membership = new HashMap<>(); // player -> company id
    private final Map<UUID, Contract> contracts = new HashMap<>();
    private final Map<UUID, Invite> invites = new HashMap<>();
    private final Map<UUID, Long> homeCooldowns = new HashMap<>();
    private final Map<UUID, CollectivizeVote> collectivizeVotes = new HashMap<>();
    private final Map<UUID, Inventory> openStorages = new HashMap<>(); // company id -> live inventory
    private final Random random = new Random();

    public CompanyManager(ArgutusCompanies plugin, CompanyStore store) {
        this.plugin = plugin;
        this.store = store;
        this.climate = new ClimateTable(plugin.getConfig());
    }

    public void setEconomy(Economy economy) { this.economy = economy; }
    public void setFactionsHook(FactionsHook factions) { this.factions = factions; }
    public void setCoreHook(CoreHook core) { this.core = core; }
    public void setNpcsHook(NpcsHook npcs) { this.npcs = npcs; }
    public void setBank(BankManager bank) { this.bank = bank; }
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
        for (Company co : store.loadCompanies()) {
            companies.put(co.id(), co);
            for (UUID member : co.allMembers()) {
                membership.put(member, co.id());
            }
        }
        contracts.clear();
        for (Contract ct : store.loadContracts()) {
            if (ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED) {
                contracts.put(ct.id(), ct);
            }
        }
    }

    public void save() {
        store.saveCompanies(new ArrayList<>(companies.values()));
        store.saveContracts(new ArrayList<>(contracts.values()));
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
        return op.getName() == null ? uuid.toString().substring(0, 8) : op.getName();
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

    // ---------- founding / membership (SPEC section 1) ----------

    public String createCompany(Player founder, String name) {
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
        double cost = plugin.getConfig().getDouble("company.founding-cost", 250);
        if (cost > 0 && !withdraw(founder.getUniqueId(), cost)) {
            return "Founding a company costs " + money(cost) + " - you cannot afford it.";
        }
        Company co = new Company(UUID.randomUUID(), trimmed, founder.getUniqueId(), System.currentTimeMillis());
        companies.put(co.id(), co);
        membership.put(founder.getUniqueId(), co.id());
        save();
        CompanyEvents.founded(plugin, co, founder.getName());
        return null;
    }

    /** Admin/RCON founding for an offline or console-driven flow (no cost, no founder Player needed). */
    public String createCompanyOffline(UUID founder, String name) {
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
        Company co = new Company(UUID.randomUUID(), trimmed, founder, System.currentTimeMillis());
        companies.put(co.id(), co);
        membership.put(founder, co.id());
        save();
        CompanyEvents.founded(plugin, co, playerName(founder));
        return null;
    }

    public void disbandCompany(Company co, String how, String actorName) {
        for (UUID member : co.allMembers()) {
            membership.remove(member);
            Player p = Bukkit.getPlayer(member);
            if (p != null) {
                msg(p, "Your company " + co.name() + " has been dissolved (" + how + ").");
            }
        }
        // Contracts accepted by this company fall back to refunded escrow.
        for (Contract ct : new ArrayList<>(contracts.values())) {
            if (co.id().equals(ct.acceptorCompany()) && ct.state() == Contract.State.ACCEPTED) {
                refundEscrow(ct);
                ct.setState(Contract.State.CANCELLED);
            }
            if (ct.posterType() == Contract.PosterType.COMPANY && co.id().equals(ct.posterId())
                    && ct.state() == Contract.State.OPEN) {
                ct.setState(Contract.State.CANCELLED); // its escrow dies with the company treasury
            }
        }
        store.moles().values().removeIf(v -> v.equals(co.id()));
        store.moles().keySet().removeIf(k -> co.isMember(k));
        openStorages.remove(co.id());
        if (plugin.market() != null) {
            plugin.market().handleDisband(co); // the equity registry entry dies with the company (19.2)
        }
        companies.remove(co.id());
        save();
        CompanyEvents.dissolved(plugin, co, actorName, how);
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
        if (co.roleOf(actor.getUniqueId()) != Role.CEO) {
            return "Only the CEO can disband the company.";
        }
        disbandCompany(co, "disbanded by its CEO", actor.getName());
        return null;
    }

    public Map<UUID, Invite> invites() {
        return invites;
    }

    public String invite(Player inviter, Company co, Player target) {
        Role role = co.roleOf(inviter.getUniqueId());
        if (role == null || !role.atLeast(Role.BOARD)) {
            return "Only the CEO and board can hire.";
        }
        if (companyOf(target.getUniqueId()) != null) {
            return target.getName() + " already belongs to a company.";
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
        Invite invite = invites.remove(player.getUniqueId());
        if (invite == null || invite.expires < System.currentTimeMillis()) {
            return "You have no pending company invite.";
        }
        Company co = byId(invite.companyId);
        if (co == null) {
            return "That company no longer exists.";
        }
        if (companyOf(player.getUniqueId()) != null) {
            return "You already belong to a company.";
        }
        co.employees().put(player.getUniqueId(), System.currentTimeMillis());
        membership.put(player.getUniqueId(), co.id());
        announce(co, player.getName() + " joined the company.");
        save();
        return null;
    }

    public String leave(Player player) {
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
            ClimateTable.Climate lc = climateOf(landlordGov);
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
            if (isFirstClaim && lc.charterRequired() && !co.charters().contains(landlordId)) {
                return landlord.name() + " (" + landlordGov + ") requires a charter before a company may "
                        + "incorporate (HQ) in its territory. Their leadership: /company charter grant " + co.name();
            }
        }
        double cost = plugin.getConfig().getDouble("land.claim-cost", 25);
        if (landlord != null && co.vassalOf() != null && co.vassalOf().equals(landlordId)) {
            cost *= climateOf(landlordGov).claimCostFactor(); // Feudal land grant for vassals
        }
        if (cost > 0 && !co.treasuryWithdraw(cost)) {
            return "The treasury cannot cover the claim cost (" + money(cost) + ").";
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
        if (co.roleOf(player.getUniqueId()) != Role.CEO) {
            return "Only the CEO can move the HQ (re-incorporating is a CEO decision).";
        }
        String key = chunkKey(player.getLocation());
        if (!co.claims().contains(key)) {
            return "Stand in one of your company's claims to make it the HQ.";
        }
        UUID landlordId = co.claimLandlords().get(key);
        if (landlordId != null && factions != null) {
            FactionsHook.FactionInfo landlord = factions.byId(landlordId, player.getUniqueId());
            if (landlord != null && climateOf(landlord.governmentId()).charterRequired()
                    && !co.charters().contains(landlordId)) {
                return landlord.name() + " (" + landlord.governmentId() + ") requires a charter before an HQ "
                        + "may sit in its territory.";
            }
        }
        co.setHqKey(key);
        Location loc = player.getLocation();
        co.setHome(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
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
            double due = 0;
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
                due += UpkeepMath.claimUpkeep(perChunk, climateOf(gov).upkeepSubsidy());
            }
            for (Map.Entry<UUID, Integer> e : claimsPerLandlord.entrySet()) {
                due += UpkeepMath.tribute(e.getValue(), climateOf(govByLandlord.get(e.getKey())).tributePerClaim());
            }
            due = UpkeepMath.totalDue(due, 0);
            if (due <= 0) {
                continue;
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
                announce(co, "Upkeep of " + money(due) + " could not be fully paid - the company is now "
                        + money(co.debt()) + " in debt. Claims are frozen; a rival may buy the debt.");
            }
        }
    }

    public void runPayday() {
        for (Company co : companies.values()) {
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
        long now = System.currentTimeMillis();
        for (Company co : companies.values()) {
            if (co.striking() && co.strikeEndsAt() > 0 && now >= co.strikeEndsAt()) {
                endStrike(co, "collapsed - the demand was never met");
                save();
            }
        }
    }

    // ---------- debt & hostile takeover (SPEC section 8) ----------

    public String debtPay(Player player, Company co, double amount) {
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
        co.setDebt(co.debt() - pay);
        if (!co.inDebt()) {
            co.setDebtSince(0);
            announce(co, "The company debt is paid off - claims and bonuses are restored.");
        } else {
            announce(co, "Paid " + money(pay) + " of company debt (" + money(co.debt()) + " remains).");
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
        if (!target.inDebt()) {
            return target.name() + " is not in debt.";
        }
        Company buyerCo = companyOf(buyer.getUniqueId());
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
            disbandCompany(target, "debt bought out by " + buyerLabel + " and dissolved", buyer.getName());
            CompanyEvents.debtBuyout(plugin, target, buyerLabel);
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
        // One shared description limit for the GUI wizard and the text
        // post (SPEC 6 parity) — enforced here so no surface can exceed it.
        description = ContractMath.normalizeDescription(description);
        UUID posterId;
        String posterName;
        String posterGov = null;
        double fee = ContractMath.escrowFee(reward, plugin.getConfig().getDouble("contracts.escrow-fee-percent", 0));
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
                        && !co.charters().contains(ct.posterId())) {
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
        save();
        return null;
    }

    public String deliverContract(Player actor, Contract ct) {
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
        applyDelivery(ct, give);
        return null;
    }

    /** Shared delivery tail: credit the quota; meeting it pays out (command and chest paths alike). */
    private void applyDelivery(Contract ct, int give) {
        ct.setDelivered(ct.delivered() + give);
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
    public String creditChestDelivery(Player actor, Contract ct, int count) {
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
        applyDelivery(ct, give);
        return null;
    }

    public String requestCompletion(Player actor, Contract ct) {
        if (ct.state() != Contract.State.ACCEPTED || ct.kind() != Contract.Kind.SERVICE) {
            return "That contract is not an accepted service contract.";
        }
        if (!isAcceptor(actor, ct)) {
            return "Your company did not accept this contract.";
        }
        ct.setCompletionRequested(true);
        save();
        return null;
    }

    public String confirmContract(Player actor, Contract ct) {
        if (ct.state() != Contract.State.ACCEPTED || !ct.completionRequested()) {
            return "That contract is not awaiting confirmation.";
        }
        if (!isPoster(actor, ct)) {
            return "Only the poster can confirm completion.";
        }
        completeContract(ct);
        save();
        return null;
    }

    public String cancelContract(Player actor, Contract ct) {
        if (!isPoster(actor, ct)) {
            return "Only the poster can cancel this contract.";
        }
        if (ct.state() == Contract.State.ACCEPTED) {
            // Republic rule: escrow enforcement - an accepted contract cannot be cancelled by the poster.
            if ("republic".equalsIgnoreCase(ct.posterGov())) {
                return "Republic law: an accepted contract's escrow is enforced - it cannot be cancelled.";
            }
            announceAcceptor(ct, "The poster cancelled your contract; escrow refunded to the poster.");
        }
        if (ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED) {
            refundEscrow(ct);
            ct.setState(Contract.State.CANCELLED);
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
        if (ct.acceptorCompany() != null) {
            Company co = byId(ct.acceptorCompany());
            if (co != null) {
                String hqGov = hqGovernment(co);
                double tax = ContractMath.taxOn(total, climateOf(hqGov).taxRate());
                double net = total - tax;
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
                if (tax > 0) {
                    FactionsHook.FactionInfo hq = hqFaction(co);
                    if (hq != null && factions != null) {
                        factions.treasuryDeposit(hq.id(), tax);
                    }
                }
                announce(co, "Contract complete: " + money(net) + " paid to the treasury"
                        + (tax > 0 ? " (" + money(tax) + " state tax)" : "") + ".");
            }
        } else if (ct.acceptorPlayer() != null) {
            deposit(ct.acceptorPlayer(), total);
            Player p = Bukkit.getPlayer(ct.acceptorPlayer());
            if (p != null) {
                msg(p, "Contract complete: " + money(total) + " paid.");
            }
        }
    }

    /** Minute tick: expire stale contracts and refund their escrow. */
    public void contractTick() {
        long now = System.currentTimeMillis();
        boolean dirty = false;
        for (Contract ct : contracts.values()) {
            if ((ct.state() == Contract.State.OPEN || ct.state() == Contract.State.ACCEPTED)
                    && ct.expiresAt() <= now) {
                refundEscrow(ct);
                ct.setState(Contract.State.EXPIRED);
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
        if (fill.stateTax() > 0 && factions != null) {
            FactionsHook.FactionInfo owner = factions.claimOwnerAt(player.getLocation(), player.getUniqueId());
            if (owner != null && !factions.treasuryDeposit(owner.id(), fill.stateTax())) {
                // Audit LOW-6: the tax slice was already withdrawn from
                // the company treasury as part of treasurySpent - a
                // failed deposit must not destroy it. Refund the slice
                // to the company treasury (seller and sale stay whole;
                // the fundedFill invariant held on the success legs).
                co.treasuryDeposit(fill.stateTax());
                plugin.getLogger().warning("State tax deposit of " + money(fill.stateTax()) + " to faction "
                        + owner.name() + " failed - refunded to " + co.name() + "'s treasury (audit LOW-6).");
            }
        }
        save();
        if (fill.itemsFilled() < items) {
            return "PARTIAL SALE: " + co.name() + "'s treasury could only fund part of the sale - sold "
                    + fill.itemsFilled() + " of " + items + " item(s) for " + money(fill.playerNet())
                    + (fill.stateTax() > 0 ? " (" + money(fill.stateTax()) + " taken in state tax/tithe)" : "")
                    + ", paid from the company treasury. The remaining " + (items - fill.itemsFilled())
                    + " item(s) stay in your inventory.";
        }
        return "Sold " + items + " item(s) for " + money(fill.playerNet())
                + (fill.stateTax() > 0 ? " (" + money(fill.stateTax()) + " taken in state tax/tithe)" : "")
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

    public String charterGrant(Player actor, Company target) {
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership (Officer+) can grant a charter.";
        }
        if (!target.charters().add(f.id())) {
            return target.name() + " already holds your charter.";
        }
        save();
        announce(target, f.name() + " granted your company a charter.");
        return null;
    }

    public String charterRevoke(Player actor, Company target) {
        FactionsHook.FactionInfo f = actorFaction(actor, false);
        if (f == null) {
            return "Only faction leadership (Officer+) can revoke a charter.";
        }
        if (!target.charters().remove(f.id())) {
            return target.name() + " does not hold your charter.";
        }
        // If the HQ sits in this faction's land, eviction grace starts.
        UUID hqLandlord = target.hqKey() == null ? null : target.claimLandlords().get(target.hqKey());
        if (f.id().equals(hqLandlord)) {
            long graceMs = plugin.getConfig().getLong("tenancy.grace-days", 7) * 86_400_000L;
            target.evictionDeadlines().put(target.hqKey(), System.currentTimeMillis() + graceMs);
            announce(target, f.name() + " revoked your charter - the HQ must move within the grace period.");
        }
        CompanyEvents.charterRevoked(plugin, target, f.name());
        save();
        return null;
    }

    public String monopolyGrant(Player actor, Company target) {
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
        long hours = plugin.getConfig().getLong("government-actions.collectivize-vote-hours", 24);
        collectivizeVotes.put(target.id(), new CollectivizeVote(f.id(), System.currentTimeMillis() + hours * 3_600_000L));
        announce(target, f.name() + " has called a COLLECTIVIZATION vote among your employees. "
                + "Employees: /company collectivize vote");
        save();
        return null;
    }

    public String collectivizeVote(Player voter, Company co) {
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
        boolean mole = hasMoleIn(mine, target);
        int chance = EspionageMath.successChance(
                plugin.getConfig().getInt("espionage.base-chance", 60),
                hqGovernment(mine), hqGovernment(target), mole);
        boolean success = random.nextInt(100) < chance;
        save();
        if (!success) {
            maybeAttribute(actor, mine, target, false);
            return "The intel mission failed - your agents found nothing.";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("INTEL on ").append(target.name()).append(": treasury ").append(money(target.treasury()))
                .append(", claims ").append(target.claims().size())
                .append(", members ").append(target.memberCount())
                .append(", industry ").append(target.industry() == null ? "none" : target.industry())
                .append(", CEO ").append(playerName(target.ceo()))
                .append(", debt ").append(money(target.debt())).append(".");
        if (target.hqKey() != null) {
            sb.append(" HQ at ").append(target.hqKey()).append(".");
        }
        maybeAttribute(actor, mine, target, true);
        return sb.toString();
    }

    public String spySiphon(Player actor, Company mine, Company target) {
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
        boolean mole = hasMoleIn(mine, target);
        int chance = EspionageMath.successChance(
                plugin.getConfig().getInt("espionage.base-chance", 60),
                hqGovernment(mine), hqGovernment(target), mole);
        boolean success = random.nextInt(100) < chance;
        if (!success) {
            maybeAttribute(actor, mine, target, false);
            save();
            return "The siphon operation failed.";
        }
        double amount = EspionageMath.siphonAmount(target.treasury(),
                plugin.getConfig().getDouble("espionage.siphon-percent", 10));
        if (amount <= 0) {
            save();
            return "The siphon found an empty treasury.";
        }
        target.treasuryWithdraw(amount);
        mine.treasuryDeposit(amount);
        announce(target, "Funds are missing from the treasury - a rival siphon took " + money(amount) + ".");
        maybeAttribute(actor, mine, target, true);
        save();
        return "Siphon successful: " + money(amount) + " moved from " + target.name() + " to your treasury.";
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
