package com.argutus.companies.store;

import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * YAML persistence: companies.yml (companies + moles + scheduler stamps)
 * and contracts.yml (the contract board). Same house pattern as
 * ArgutusFactions' FactionStore: load everything into memory, save the
 * whole state on change/timer.
 */
public final class CompanyStore {

    private final File companiesFile;
    private final File contractsFile;
    private final Logger logger;

    private String lastUpkeepDate = "";
    private long lastPaydayAt;
    /** employee uuid -> home company id (corporate moles, SPEC section 10). */
    private final Map<UUID, UUID> moles = new HashMap<>();
    /** Cooldown stamps for government actions, key "<factionId>:<action>" -> epoch ms. */
    private final Map<String, Long> govStamps = new HashMap<>();

    public CompanyStore(File dataFolder, Logger logger) {
        this.companiesFile = new File(dataFolder, "companies.yml");
        this.contractsFile = new File(dataFolder, "contracts.yml");
        this.logger = logger;
    }

    public String lastUpkeepDate() { return lastUpkeepDate; }
    public void setLastUpkeepDate(String v) { this.lastUpkeepDate = v == null ? "" : v; }
    public long lastPaydayAt() { return lastPaydayAt; }
    public void setLastPaydayAt(long v) { this.lastPaydayAt = v; }
    public Map<UUID, UUID> moles() { return moles; }
    public Map<String, Long> govStamps() { return govStamps; }

    // ------------------------------------------------------------------

    public List<Company> loadCompanies() {
        List<Company> out = new ArrayList<>();
        if (!companiesFile.exists()) {
            return out;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(companiesFile);
        lastUpkeepDate = yml.getString("meta.last-upkeep-date", "");
        lastPaydayAt = yml.getLong("meta.last-payday-at", 0);
        ConfigurationSection stamps = yml.getConfigurationSection("meta.gov-stamps");
        if (stamps != null) {
            for (String k : stamps.getKeys(false)) {
                govStamps.put(k, stamps.getLong(k, 0));
            }
        }
        ConfigurationSection molesSec = yml.getConfigurationSection("moles");
        if (molesSec != null) {
            for (String key : molesSec.getKeys(false)) {
                try {
                    moles.put(UUID.fromString(key), UUID.fromString(molesSec.getString(key, "")));
                } catch (IllegalArgumentException ignored) {
                    // skip malformed mole entries
                }
            }
        }
        ConfigurationSection sec = yml.getConfigurationSection("companies");
        if (sec == null) {
            return out;
        }
        for (String key : sec.getKeys(false)) {
            ConfigurationSection c = sec.getConfigurationSection(key);
            if (c == null) {
                continue;
            }
            try {
                Company co = new Company(UUID.fromString(key), c.getString("name", "Company"),
                        UUID.fromString(c.getString("ceo", "")), c.getLong("created-at", 0));
                for (String s : c.getStringList("board")) {
                    co.board().add(UUID.fromString(s));
                }
                ConfigurationSection emp = c.getConfigurationSection("employees");
                if (emp != null) {
                    for (String e : emp.getKeys(false)) {
                        co.employees().put(UUID.fromString(e), emp.getLong(e, 0));
                    }
                }
                co.setTreasury(c.getDouble("treasury", 0));
                co.setIndustry(c.getString("industry"));
                co.setIndustryChangedAt(c.getLong("industry-changed-at", 0));
                co.claims().addAll(c.getStringList("claims"));
                ConfigurationSection landlords = c.getConfigurationSection("claim-landlords");
                if (landlords != null) {
                    for (String k : landlords.getKeys(false)) {
                        co.claimLandlords().put(k, UUID.fromString(landlords.getString(k, "")));
                    }
                }
                ConfigurationSection evictions = c.getConfigurationSection("eviction-deadlines");
                if (evictions != null) {
                    for (String k : evictions.getKeys(false)) {
                        co.evictionDeadlines().put(k, evictions.getLong(k, 0));
                    }
                }
                co.setHqKey(c.getString("hq"));
                if (c.getBoolean("has-home", false)) {
                    co.setHome(c.getString("home.world"), c.getDouble("home.x"), c.getDouble("home.y"),
                            c.getDouble("home.z"), (float) c.getDouble("home.yaw"), (float) c.getDouble("home.pitch"));
                }
                for (String s : c.getStringList("tenancy-grants")) {
                    co.tenancyGrants().add(UUID.fromString(s));
                }
                for (String s : c.getStringList("charters")) {
                    co.charters().add(UUID.fromString(s));
                }
                // SPEC 30 additive: absent on old saves = not yet migrated.
                co.charterTerms().putAll(com.argutus.companies.logic.CharterHistoryMath
                        .decodeTerms(c.getString("charter-terms", "")));
                if (c.getString("monopoly.faction") != null) {
                    co.setMonopoly(UUID.fromString(c.getString("monopoly.faction")),
                            c.getString("monopoly.industry"), c.getLong("monopoly.expires-at", 0));
                }
                if (c.getString("blessed-by") != null) {
                    co.setBlessedBy(UUID.fromString(c.getString("blessed-by")));
                }
                if (c.getString("vassal-of") != null) {
                    co.setVassalOf(UUID.fromString(c.getString("vassal-of")));
                }
                co.setCertifiedUntil(c.getLong("certified-until", 0));
                co.setExpansionFrozen(c.getBoolean("expansion-frozen", false));
                co.setLastAuditAt(c.getLong("last-audit-at", 0));
                co.setTradeSuspended(c.getBoolean("trade-suspended", false));
                if (c.getString("suspended-by") != null) {
                    co.setSuspendedBy(UUID.fromString(c.getString("suspended-by")));
                }
                co.setWage(c.getDouble("wage", 0));
                co.setLastPaydayAt(c.getLong("last-payday-at", 0));
                co.setUnpaidWages(c.getBoolean("unpaid-wages", false));
                co.setDebt(c.getDouble("debt", 0));
                co.setDebtSince(c.getLong("debt-since", 0));
                co.setEndowmentFund(c.getDouble("endowment-fund", 0)); // SPEC 26, absent = 0
                co.setCharteredFaction(c.getString("chartered-faction")); // SPEC 28, absent = null
                co.setDissolvedIntoFaction(c.getBoolean("dissolved-into-faction", false)); // SPEC 28
                ConfigurationSection dcs = c.getConfigurationSection("debt-creditors");
                if (dcs != null) {
                    for (String k : dcs.getKeys(false)) {
                        co.debtCreditors().put(k.replace('|', ':'), dcs.getDouble(k, 0));
                    }
                }
                if (c.getString("pushout.candidate") != null) {
                    co.setPushoutCandidate(UUID.fromString(c.getString("pushout.candidate")));
                    for (String s : c.getStringList("pushout.votes")) {
                        co.pushoutVotes().add(UUID.fromString(s));
                    }
                    co.setPushoutEndsAt(c.getLong("pushout.ends-at", 0));
                }
                co.setLastPushoutAt(c.getLong("pushout.last-at", 0));
                co.setStriking(c.getBoolean("strike.active", false));
                for (String s : c.getStringList("strike.votes")) {
                    co.strikeVotes().add(UUID.fromString(s));
                }
                for (String s : c.getStringList("strike.strikers")) {
                    co.strikers().add(UUID.fromString(s));
                }
                co.setStrikeEndsAt(c.getLong("strike.ends-at", 0));
                ConfigurationSection rc = c.getConfigurationSection("rejoin-cooldowns");
                if (rc != null) {
                    for (String k : rc.getKeys(false)) {
                        co.rejoinCooldowns().put(UUID.fromString(k), rc.getLong(k, 0));
                    }
                }
                if (c.getString("parent-company") != null) {
                    co.setParentCompany(UUID.fromString(c.getString("parent-company")));
                }
                if (c.getString("owner-faction") != null) {
                    co.setOwnerFaction(UUID.fromString(c.getString("owner-faction")));
                }
                co.setBankDepositRate(c.getDouble("bank.deposit-rate", 0));
                co.setBankFrozen(c.getBoolean("bank.frozen", false));
                co.setMicroloansEnabled(c.getBoolean("bank.microloans", true));
                co.setNpcBank(c.getBoolean("bank.npc", false));
                if (c.getString("bank.guarantee-faction") != null) {
                    co.setDepositGuaranteeFaction(UUID.fromString(c.getString("bank.guarantee-faction")));
                }
                co.setStorageData(c.getString("storage"));
                out.add(co);
            } catch (IllegalArgumentException e) {
                logger.warning("Skipping malformed company entry " + key + ": " + e.getMessage());
            }
        }
        return out;
    }

    public void saveCompanies(List<Company> companies) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("meta.last-upkeep-date", lastUpkeepDate);
        yml.set("meta.last-payday-at", lastPaydayAt);
        for (Map.Entry<String, Long> e : govStamps.entrySet()) {
            yml.set("meta.gov-stamps." + e.getKey(), e.getValue());
        }
        for (Map.Entry<UUID, UUID> e : moles.entrySet()) {
            yml.set("moles." + e.getKey(), e.getValue().toString());
        }
        for (Company co : companies) {
            String p = "companies." + co.id() + ".";
            yml.set(p + "name", co.name());
            yml.set(p + "ceo", co.ceo().toString());
            yml.set(p + "board", co.board().stream().map(UUID::toString).toList());
            for (Map.Entry<UUID, Long> e : co.employees().entrySet()) {
                yml.set(p + "employees." + e.getKey(), e.getValue());
            }
            yml.set(p + "treasury", co.treasury());
            yml.set(p + "industry", co.industry());
            yml.set(p + "industry-changed-at", co.industryChangedAt());
            yml.set(p + "created-at", co.createdAt());
            yml.set(p + "claims", new ArrayList<>(co.claims()));
            for (Map.Entry<String, UUID> e : co.claimLandlords().entrySet()) {
                yml.set(p + "claim-landlords." + e.getKey(), e.getValue().toString());
            }
            for (Map.Entry<String, Long> e : co.evictionDeadlines().entrySet()) {
                yml.set(p + "eviction-deadlines." + e.getKey(), e.getValue());
            }
            yml.set(p + "hq", co.hqKey());
            yml.set(p + "has-home", co.hasHome());
            if (co.hasHome()) {
                yml.set(p + "home.world", co.homeWorld());
                yml.set(p + "home.x", co.homeX());
                yml.set(p + "home.y", co.homeY());
                yml.set(p + "home.z", co.homeZ());
                yml.set(p + "home.yaw", co.homeYaw());
                yml.set(p + "home.pitch", co.homePitch());
            }
            yml.set(p + "tenancy-grants", co.tenancyGrants().stream().map(UUID::toString).toList());
            yml.set(p + "charters", co.charters().stream().map(UUID::toString).toList());
            yml.set(p + "charter-terms", com.argutus.companies.logic.CharterHistoryMath
                    .encodeTerms(co.charterTerms().values())); // SPEC 30
            if (co.monopolyFaction() != null) {
                yml.set(p + "monopoly.faction", co.monopolyFaction().toString());
                yml.set(p + "monopoly.industry", co.monopolyIndustry());
                yml.set(p + "monopoly.expires-at", co.monopolyExpiresAt());
            }
            yml.set(p + "blessed-by", co.blessedBy() == null ? null : co.blessedBy().toString());
            yml.set(p + "vassal-of", co.vassalOf() == null ? null : co.vassalOf().toString());
            yml.set(p + "certified-until", co.certifiedUntil());
            yml.set(p + "expansion-frozen", co.expansionFrozen());
            yml.set(p + "last-audit-at", co.lastAuditAt());
            yml.set(p + "trade-suspended", co.tradeSuspended());
            yml.set(p + "suspended-by", co.suspendedBy() == null ? null : co.suspendedBy().toString());
            yml.set(p + "wage", co.wage());
            yml.set(p + "last-payday-at", co.lastPaydayAt());
            yml.set(p + "unpaid-wages", co.unpaidWages());
            yml.set(p + "debt", co.debt());
            yml.set(p + "debt-since", co.debtSince());
            yml.set(p + "endowment-fund", co.endowmentFund()); // SPEC 26
            yml.set(p + "chartered-faction", co.charteredFaction()); // SPEC 28
            yml.set(p + "dissolved-into-faction", co.dissolvedIntoFaction()); // SPEC 28
            for (Map.Entry<String, Double> e : co.debtCreditors().entrySet()) {
                // ':' is not YAML-path safe inside a key segment here; store '|'.
                yml.set(p + "debt-creditors." + e.getKey().replace(':', '|'), e.getValue());
            }
            if (co.pushoutCandidate() != null) {
                yml.set(p + "pushout.candidate", co.pushoutCandidate().toString());
                yml.set(p + "pushout.votes", co.pushoutVotes().stream().map(UUID::toString).toList());
                yml.set(p + "pushout.ends-at", co.pushoutEndsAt());
            }
            yml.set(p + "pushout.last-at", co.lastPushoutAt());
            yml.set(p + "strike.active", co.striking());
            yml.set(p + "strike.votes", co.strikeVotes().stream().map(UUID::toString).toList());
            yml.set(p + "strike.strikers", co.strikers().stream().map(UUID::toString).toList());
            yml.set(p + "strike.ends-at", co.strikeEndsAt());
            for (Map.Entry<UUID, Long> e : co.rejoinCooldowns().entrySet()) {
                yml.set(p + "rejoin-cooldowns." + e.getKey(), e.getValue());
            }
            yml.set(p + "parent-company", co.parentCompany() == null ? null : co.parentCompany().toString());
            yml.set(p + "owner-faction", co.ownerFaction() == null ? null : co.ownerFaction().toString());
            yml.set(p + "bank.deposit-rate", co.bankDepositRate());
            yml.set(p + "bank.frozen", co.bankFrozen());
            yml.set(p + "bank.microloans", co.microloansEnabled());
            yml.set(p + "bank.npc", co.npcBank());
            yml.set(p + "bank.guarantee-faction", co.depositGuaranteeFaction() == null ? null : co.depositGuaranteeFaction().toString());
            yml.set(p + "storage", co.storageData());
        }
        write(companiesFile, yml);
    }

    /**
     * Section 20 posture (1.3.16 fix wave, L4/L7): with the shared
     * book enabled, companies.yml keeps ONLY the per-server meta
     * (scheduler stamps, government cooldowns, moles) and NO company
     * entities - the shared records are the one entity book, and a
     * local entity copy is exactly the forked book J12 forbids (and
     * the resurrection vector for peer-dissolved companies). The
     * loader reads the meta from a file with no companies section
     * exactly as before.
     */
    public void saveMetaOnly() {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("meta.last-upkeep-date", lastUpkeepDate);
        yml.set("meta.last-payday-at", lastPaydayAt);
        for (Map.Entry<String, Long> e : govStamps.entrySet()) {
            yml.set("meta.gov-stamps." + e.getKey(), e.getValue());
        }
        for (Map.Entry<UUID, UUID> e : moles.entrySet()) {
            yml.set("moles." + e.getKey(), e.getValue().toString());
        }
        write(companiesFile, yml);
    }

    // ------------------------------------------------------------------

    public List<Contract> loadContracts() {
        List<Contract> out = new ArrayList<>();
        if (!contractsFile.exists()) {
            return out;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(contractsFile);
        ConfigurationSection sec = yml.getConfigurationSection("contracts");
        if (sec == null) {
            return out;
        }
        for (String key : sec.getKeys(false)) {
            ConfigurationSection c = sec.getConfigurationSection(key);
            if (c == null) {
                continue;
            }
            try {
                Contract ct = new Contract(UUID.fromString(key),
                        Contract.PosterType.valueOf(c.getString("poster-type", "PLAYER")),
                        UUID.fromString(c.getString("poster-id", "")),
                        c.getString("poster-name", "?"),
                        c.getString("poster-gov"),
                        Contract.Kind.valueOf(c.getString("kind", "SERVICE")),
                        c.getString("item"), c.getInt("amount", 0),
                        c.getString("description", ""), c.getDouble("reward", 0),
                        c.getBoolean("open-to-individuals", false),
                        c.getLong("created-at", 0), c.getLong("expires-at", 0));
                ct.setDelivered(c.getInt("delivered", 0));
                ct.setState(Contract.State.valueOf(c.getString("state", "OPEN")));
                if (c.getString("acceptor-company") != null) {
                    ct.setAcceptorCompany(UUID.fromString(c.getString("acceptor-company")));
                }
                if (c.getString("acceptor-player") != null) {
                    ct.setAcceptorPlayer(UUID.fromString(c.getString("acceptor-player")));
                }
                ct.setAcceptedAt(c.getLong("accepted-at", 0));
                ct.setCompletionRequested(c.getBoolean("completion-requested", false));
                ct.setGiftDeclared(c.getBoolean("gift-declared", false));
                ct.setOriginTown(c.getString("origin-town"));
                ct.setDeliveryPoint(c.getString("delivery-point"));
                // Section 24 (1.3.22): deposit tax lots, same flat
                // format as the shard codec; absent on old records
                // (the delivered count is then the legacy share).
                String lots = c.getString("tax-lots", "");
                if (lots != null && !lots.isEmpty()) {
                    java.util.List<Contract.TaxLot> parsed = new java.util.ArrayList<>();
                    for (String entry : lots.split(";")) {
                        String[] f = entry.split("\\|", -1);
                        if (f.length != 3) continue;
                        try {
                            int units = Integer.parseInt(f[2]);
                            if (units <= 0) continue;
                            parsed.add(new Contract.TaxLot(
                                    f[0].isEmpty() ? null : UUID.fromString(f[0]),
                                    f[1].isEmpty() ? null : f[1], units));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    ct.setTaxLots(parsed);
                }
                out.add(ct);
            } catch (IllegalArgumentException e) {
                logger.warning("Skipping malformed contract entry " + key + ": " + e.getMessage());
            }
        }
        return out;
    }

    /**
     * Section 22 migration tail (1.3.19): once every local contract
     * has been installed into the shared book (or found already
     * sharded), the local board file is emptied so no later boot -
     * including a cross-server-disabled rollback boot - can resurrect
     * the stale per-server board. The shards are the book from here.
     */
    public void clearContracts() {
        write(contractsFile, new YamlConfiguration());
    }

    public void saveContracts(List<Contract> contracts) {
        YamlConfiguration yml = new YamlConfiguration();
        for (Contract ct : contracts) {
            String p = "contracts." + ct.id() + ".";
            yml.set(p + "poster-type", ct.posterType().name());
            yml.set(p + "poster-id", ct.posterId().toString());
            yml.set(p + "poster-name", ct.posterName());
            yml.set(p + "poster-gov", ct.posterGov());
            yml.set(p + "kind", ct.kind().name());
            yml.set(p + "item", ct.item());
            yml.set(p + "amount", ct.amount());
            yml.set(p + "delivered", ct.delivered());
            yml.set(p + "description", ct.description());
            yml.set(p + "reward", ct.reward());
            yml.set(p + "state", ct.state().name());
            yml.set(p + "acceptor-company", ct.acceptorCompany() == null ? null : ct.acceptorCompany().toString());
            yml.set(p + "acceptor-player", ct.acceptorPlayer() == null ? null : ct.acceptorPlayer().toString());
            yml.set(p + "open-to-individuals", ct.openToIndividuals());
            yml.set(p + "created-at", ct.createdAt());
            yml.set(p + "expires-at", ct.expiresAt());
            yml.set(p + "accepted-at", ct.acceptedAt());
            yml.set(p + "completion-requested", ct.completionRequested());
            yml.set(p + "gift-declared", ct.giftDeclared());
            yml.set(p + "origin-town", ct.originTown());
            yml.set(p + "delivery-point", ct.deliveryPoint());
            StringBuilder lots = new StringBuilder();
            for (Contract.TaxLot lot : ct.taxLots()) {
                if (lots.length() > 0) lots.append(';');
                lots.append(lot.factionId() == null ? "" : lot.factionId().toString())
                        .append('|').append(lot.governmentId() == null ? "" : lot.governmentId())
                        .append('|').append(lot.units());
            }
            yml.set(p + "tax-lots", lots.toString());
        }
        write(contractsFile, yml);
    }

    private void write(File file, YamlConfiguration yml) {
        try {
            saveAtomic(file, yml);
        } catch (IOException e) {
            logger.severe("Failed to save " + file.getName() + ": " + e.getMessage());
        }
    }

    /**
     * Audit MED-8 (1.3.3): atomic save - write a temp file in the same
     * directory, then atomic-rename over the live file, so a crash or
     * power loss mid-save can never corrupt the only copy of the data.
     */
    public static void saveAtomic(File file, YamlConfiguration yml) throws IOException {
        file.getParentFile().mkdirs();
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        yml.save(tmp);
        try {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

}
