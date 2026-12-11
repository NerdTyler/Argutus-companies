package com.argutus.companies.store;

import com.argutus.companies.model.MarketListing;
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
 * YAML persistence for the stock market (SPEC section 19.2):
 * market.yml holds every listing's equity registry (holder ledger,
 * pledge escrows), earnings rings, treasury-close history, close
 * bookkeeping and the Director market ceilings. Same house pattern
 * as BankStore. The registry is the stack's ONE equity book -
 * section 18.4(c) pledges escrow here when the borrower is listed.
 */
public final class MarketStore {

    private final File file;
    private final Logger logger;
    private String lastCloseDate = "";
    /** faction id -> max total market position value (19.9 Director ceiling; 0 = Director does not trade). */
    private final Map<UUID, Double> directorCeilings = new HashMap<>();

    public MarketStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "market.yml");
        this.logger = logger;
    }

    public String lastCloseDate() { return lastCloseDate; }
    public void setLastCloseDate(String v) { this.lastCloseDate = v == null ? "" : v; }
    public Map<UUID, Double> directorCeilings() { return directorCeilings; }

    public List<MarketListing> loadAll() {
        List<MarketListing> out = new ArrayList<>();
        if (!file.exists()) {
            return out;
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        lastCloseDate = yml.getString("meta.last-close-date", "");
        ConfigurationSection ceil = yml.getConfigurationSection("director-ceilings");
        if (ceil != null) {
            for (String k : ceil.getKeys(false)) {
                try {
                    directorCeilings.put(UUID.fromString(k), ceil.getDouble(k, 0));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        ConfigurationSection ls = yml.getConfigurationSection("listings");
        if (ls == null) {
            return out;
        }
        for (String key : ls.getKeys(false)) {
            ConfigurationSection c = ls.getConfigurationSection(key);
            if (c == null) {
                continue;
            }
            try {
                MarketListing l = new MarketListing(UUID.fromString(key));
                l.setListed(c.getBoolean("listed", false));
                l.setListedAt(c.getLong("listed-at", 0));
                l.setAuthorized(c.getInt("authorized", 0));
                l.setLastPrice(c.getDouble("last-price", 0));
                l.setPrevPrice(c.getDouble("prev-price", 0));
                l.setPayoutRatio(c.getDouble("payout-ratio", 0.5));
                l.setHasBaseline(c.getBoolean("has-baseline", false));
                l.setTreasuryAtLastClose(c.getDouble("treasury-at-last-close", 0));
                l.setNpcTrader(c.getBoolean("npc-trader", false));
                // SPEC 31 (1.3.29) market-sim wave A; absent = defaults.
                l.setMakerReserve(c.getDouble("maker-reserve", 0));
                l.setMakerShares(c.getInt("maker-shares", 0));
                l.setSentiment(c.getDouble("sentiment", 0));
                l.setSentimentHeadline(c.getString("sentiment-headline", ""));
                l.setClosesSinceReport(c.getInt("closes-since-report", 0));
                ConfigurationSection h = c.getConfigurationSection("holdings");
                if (h != null) {
                    for (String hk : h.getKeys(false)) {
                        int shares = h.getInt(hk, 0);
                        if (shares > 0) {
                            l.holdings().put(hk, shares);
                        }
                    }
                }
                ConfigurationSection e = c.getConfigurationSection("escrows");
                if (e != null) {
                    for (String loanKey : e.getKeys(false)) {
                        ConfigurationSection es = e.getConfigurationSection(loanKey);
                        if (es == null) {
                            continue;
                        }
                        UUID loanId = UUID.fromString(loanKey);
                        int shares = es.getInt("shares", 0);
                        if (shares > 0) {
                            l.escrows().put(loanId, shares);
                            Map<String, Integer> sources = new java.util.HashMap<>();
                            ConfigurationSection src = es.getConfigurationSection("sources");
                            if (src != null) {
                                for (String hk : src.getKeys(false)) {
                                    int n = src.getInt(hk, 0);
                                    if (n > 0) {
                                        sources.put(hk, n);
                                    }
                                }
                            }
                            if (sources.isEmpty()) {
                                // Legacy (pre-F2) escrows recorded ONE pledgor:
                                // the whole escrow restores to them.
                                String pledgor = es.getString("pledgor", null);
                                if (pledgor != null) {
                                    sources.put(pledgor, shares);
                                }
                            }
                            if (!sources.isEmpty()) {
                                l.escrowSources().put(loanId, sources);
                            }
                        }
                    }
                }
                for (double v : c.getDoubleList("earnings-ring")) {
                    l.earningsRing().add(v);
                }
                for (double v : c.getDoubleList("treasury-closes")) {
                    l.treasuryCloses().add(v);
                }
                for (double v : c.getDoubleList("net-closes")) {
                    l.netCloses().add(v);
                }
                if (l.netCloses().isEmpty() && !l.treasuryCloses().isEmpty()) {
                    // Pre-C-1 records have no net series: seed it from the
                    // gross closes (historical debt is unknowable; the
                    // series is exact from the first new close onward).
                    l.netCloses().addAll(l.treasuryCloses());
                }
                for (double v : c.getDoubleList("price-history")) {
                    l.priceHistory().add(v);
                }
                ConfigurationSection cs = c.getConfigurationSection("control-since");
                if (cs != null) {
                    for (String hk : cs.getKeys(false)) {
                        l.controlSince().put(hk, cs.getLong(hk, 0));
                    }
                }
                out.add(l);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return out;
    }

    public void saveAll(Map<UUID, MarketListing> listings) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("meta.last-close-date", lastCloseDate);
        for (Map.Entry<UUID, Double> e : directorCeilings.entrySet()) {
            yml.set("director-ceilings." + e.getKey(), e.getValue());
        }
        for (MarketListing l : listings.values()) {
            String p = "listings." + l.companyId() + ".";
            yml.set(p + "listed", l.listed());
            yml.set(p + "listed-at", l.listedAt());
            yml.set(p + "authorized", l.authorized());
            yml.set(p + "last-price", l.lastPrice());
            yml.set(p + "prev-price", l.prevPrice());
            yml.set(p + "payout-ratio", l.payoutRatio());
            yml.set(p + "has-baseline", l.hasBaseline());
            yml.set(p + "treasury-at-last-close", l.treasuryAtLastClose());
            yml.set(p + "npc-trader", l.npcTrader());
            yml.set(p + "maker-reserve", l.makerReserve());
            yml.set(p + "maker-shares", l.makerShares());
            yml.set(p + "sentiment", l.sentiment());
            yml.set(p + "sentiment-headline", l.sentimentHeadline());
            yml.set(p + "closes-since-report", l.closesSinceReport());
            for (Map.Entry<String, Integer> e : l.holdings().entrySet()) {
                yml.set(p + "holdings." + e.getKey(), e.getValue());
            }
            for (Map.Entry<UUID, Integer> e : l.escrows().entrySet()) {
                yml.set(p + "escrows." + e.getKey() + ".shares", e.getValue());
                Map<String, Integer> sources = l.escrowSources().get(e.getKey());
                if (sources != null) {
                    for (Map.Entry<String, Integer> s : sources.entrySet()) {
                        yml.set(p + "escrows." + e.getKey() + ".sources." + s.getKey(), s.getValue());
                    }
                }
            }
            yml.set(p + "earnings-ring", new ArrayList<>(l.earningsRing()));
            yml.set(p + "treasury-closes", new ArrayList<>(l.treasuryCloses()));
            yml.set(p + "net-closes", new ArrayList<>(l.netCloses()));
            yml.set(p + "price-history", new ArrayList<>(l.priceHistory()));
            for (Map.Entry<String, Long> e : l.controlSince().entrySet()) {
                yml.set(p + "control-since." + e.getKey(), e.getValue());
            }
        }
        try {
            saveAtomic(file, yml);
        } catch (IOException ex) {
            logger.warning("ArgutusCompanies: could not save market.yml: " + ex.getMessage());
        }
    }

    /**
     * Audit MED-8 (1.3.3): atomic save - write a temp file in the same
     * directory, then atomic-rename over the live file, so a crash or
     * power loss mid-save can never corrupt the only copy of the data.
     */
    static void saveAtomic(File file, YamlConfiguration yml) throws IOException {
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
