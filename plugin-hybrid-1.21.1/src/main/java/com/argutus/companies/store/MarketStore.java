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
                // SPEC 32 (1.3.30) wave B books; absent = empty (old records degrade).
                ConfigurationSection sho = c.getConfigurationSection("shorts");
                if (sho != null) {
                    for (String hk : sho.getKeys(false)) {
                        ConfigurationSection sp = sho.getConfigurationSection(hk);
                        if (sp == null || sp.getInt("shares", 0) <= 0) {
                            continue;
                        }
                        MarketListing.ShortPosition pos = new MarketListing.ShortPosition();
                        pos.setShares(sp.getInt("shares", 0));
                        pos.setLentFromMaker(sp.getInt("lent-from-maker", 0));
                        pos.setProceeds(sp.getDouble("proceeds", 0));
                        pos.setCollateral(sp.getDouble("collateral", 0));
                        pos.setFeesPaid(sp.getDouble("fees-paid", 0));
                        pos.setOpenedAt(sp.getLong("opened-at", 0));
                        l.shorts().put(hk, pos);
                    }
                }
                ConfigurationSection bis = c.getConfigurationSection("bond-issues");
                if (bis != null) {
                    for (String ik : bis.getKeys(false)) {
                        ConfigurationSection bs = bis.getConfigurationSection(ik);
                        if (bs == null) {
                            continue;
                        }
                        try {
                            MarketListing.BondIssue b = new MarketListing.BondIssue();
                            b.setId(UUID.fromString(ik));
                            b.setFaceOutstanding(bs.getDouble("face-outstanding", 0));
                            b.setInventoryFace(bs.getDouble("inventory-face", 0));
                            b.setCouponPercent(bs.getDouble("coupon-percent", 0));
                            b.setTermDays(bs.getInt("term-days", 0));
                            b.setIssuedAt(bs.getLong("issued-at", 0));
                            b.setClosesElapsed(bs.getInt("closes-elapsed", 0));
                            b.setClosesSinceCoupon(bs.getInt("closes-since-coupon", 0));
                            b.setStatus(bs.getString("status", MarketListing.BondIssue.ACTIVE));
                            b.setMissedCloses(bs.getInt("missed-closes", 0));
                            b.setArrearsCoupon(bs.getDouble("arrears-coupon", 0));
                            b.setArrearsPrincipal(bs.getDouble("arrears-principal", 0));
                            b.setRecovered(bs.getDouble("recovered", 0));
                            l.bondIssues().add(b);
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                ConfigurationSection bh = c.getConfigurationSection("bond-holdings");
                if (bh != null) {
                    for (String ik : bh.getKeys(false)) {
                        ConfigurationSection hs = bh.getConfigurationSection(ik);
                        if (hs == null) {
                            continue;
                        }
                        try {
                            UUID issueId = UUID.fromString(ik);
                            for (String hk : hs.getKeys(false)) {
                                double face = hs.getDouble(hk, 0);
                                if (face > 0) {
                                    l.bondHoldings().computeIfAbsent(issueId,
                                            k -> new HashMap<>()).put(hk, face);
                                }
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                ConfigurationSection bof = c.getConfigurationSection("bond-offers");
                if (bof != null) {
                    for (String ok : bof.getKeys(false)) {
                        ConfigurationSection os = bof.getConfigurationSection(ok);
                        if (os == null) {
                            continue;
                        }
                        try {
                            MarketListing.BondOffer o = new MarketListing.BondOffer();
                            o.setId(UUID.fromString(ok));
                            o.setIssueId(UUID.fromString(os.getString("issue", "")));
                            o.setSellerKey(os.getString("seller", ""));
                            o.setFace(os.getDouble("face", 0));
                            o.setPricePerFace(os.getDouble("price-per-face", 0));
                            if (o.face() > 0 && !o.sellerKey().isEmpty()) {
                                l.bondOffers().add(o);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                l.setFundCash(c.getDouble("fund-cash", 0));
                ConfigurationSection fu = c.getConfigurationSection("fund-units");
                if (fu != null) {
                    for (String hk : fu.getKeys(false)) {
                        double units = fu.getDouble(hk, 0);
                        if (units > 0) {
                            l.fundUnits().put(hk, units);
                        }
                    }
                }

                // SPEC 33 (1.3.31) wave C books; absent = empty/default (old records degrade).
                ConfigurationSection opts = c.getConfigurationSection("options");
                if (opts != null) {
                    for (String ok : opts.getKeys(false)) {
                        ConfigurationSection os = opts.getConfigurationSection(ok);
                        if (os == null) {
                            continue;
                        }
                        try {
                            MarketListing.OptionContract o = new MarketListing.OptionContract();
                            o.setId(UUID.fromString(ok));
                            o.setWriterKey(os.getString("writer", ""));
                            o.setBuyerKey(os.getString("buyer", ""));
                            o.setCall(os.getBoolean("call", true));
                            o.setContracts(os.getInt("contracts", 0));
                            o.setStrike(os.getDouble("strike", 0));
                            o.setPremium(os.getDouble("premium", 0));
                            o.setEscrow(os.getDouble("escrow", 0));
                            o.setTermDays(os.getInt("term-days", 0));
                            o.setClosesElapsed(os.getInt("closes-elapsed", 0));
                            o.setStatus(os.getString("status", MarketListing.OptionContract.OFFER));
                            if (o.contracts() > 0 && !o.writerKey().isEmpty()) {
                                l.options().add(o);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                ConfigurationSection futs = c.getConfigurationSection("futures");
                if (futs != null) {
                    for (String fk : futs.getKeys(false)) {
                        ConfigurationSection fs = futs.getConfigurationSection(fk);
                        if (fs == null) {
                            continue;
                        }
                        try {
                            MarketListing.FutureContract f = new MarketListing.FutureContract();
                            f.setId(UUID.fromString(fk));
                            f.setHolderKey(fs.getString("holder", ""));
                            f.setCommodity(fs.getString("commodity", ""));
                            f.setLongSide(fs.getBoolean("long", true));
                            f.setContracts(fs.getInt("contracts", 0));
                            f.setEntrySpot(fs.getDouble("entry-spot", 0));
                            f.setMargin(fs.getDouble("margin", 0));
                            f.setTermDays(fs.getInt("term-days", 0));
                            f.setClosesElapsed(fs.getInt("closes-elapsed", 0));
                            f.setStatus(fs.getString("status", MarketListing.FutureContract.OPEN));
                            if (f.contracts() > 0 && !f.holderKey().isEmpty()
                                    && !f.commodity().isEmpty()) {
                                l.futures().add(f);
                            }
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                ConfigurationSection spot = c.getConfigurationSection("spot-prices");
                if (spot != null) {
                    for (String k : spot.getKeys(false)) {
                        double v = spot.getDouble(k, 0);
                        if (v > 0) {
                            l.spotPrices().put(k, v);
                        }
                    }
                }
                l.setFuturesCloses(c.getLong("futures-closes", 0));
                ConfigurationSection pf = c.getConfigurationSection("proxy-fight");
                if (pf != null && !pf.getString("raider", "").isEmpty()) {
                    MarketListing.ProxyFight fight = new MarketListing.ProxyFight();
                    fight.setRaiderKey(pf.getString("raider", ""));
                    String appointee = pf.getString("appointee", "");
                    if (!appointee.isEmpty()) {
                        try {
                            fight.setAppointee(UUID.fromString(appointee));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                    fight.setClosesLeft(pf.getInt("closes-left", 0));
                    fight.setWhiteKnightKey(pf.getString("white-knight", ""));
                    fight.setStartedAt(pf.getLong("started-at", 0));
                    ConfigurationSection votes = pf.getConfigurationSection("votes");
                    if (votes != null) {
                        for (String hk : votes.getKeys(false)) {
                            fight.votes().put(hk, votes.getBoolean(hk, false));
                        }
                    }
                    l.setProxyFight(fight);
                }
                l.setProxyCooldownCloses(c.getInt("proxy-cooldown-closes", 0));
                l.setBankConfidence(c.getDouble("bank-confidence", -1));
                l.setCrisisCloses(c.getInt("crisis-closes", 0));
                l.setBankCollapsed(c.getBoolean("bank-collapsed", false));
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
            // SPEC 32 wave B books.
            for (Map.Entry<String, MarketListing.ShortPosition> e : l.shorts().entrySet()) {
                String sp = p + "shorts." + e.getKey() + ".";
                yml.set(sp + "shares", e.getValue().shares());
                yml.set(sp + "lent-from-maker", e.getValue().lentFromMaker());
                yml.set(sp + "proceeds", e.getValue().proceeds());
                yml.set(sp + "collateral", e.getValue().collateral());
                yml.set(sp + "fees-paid", e.getValue().feesPaid());
                yml.set(sp + "opened-at", e.getValue().openedAt());
            }
            for (MarketListing.BondIssue b : l.bondIssues()) {
                String bp = p + "bond-issues." + b.id() + ".";
                yml.set(bp + "face-outstanding", b.faceOutstanding());
                yml.set(bp + "inventory-face", b.inventoryFace());
                yml.set(bp + "coupon-percent", b.couponPercent());
                yml.set(bp + "term-days", b.termDays());
                yml.set(bp + "issued-at", b.issuedAt());
                yml.set(bp + "closes-elapsed", b.closesElapsed());
                yml.set(bp + "closes-since-coupon", b.closesSinceCoupon());
                yml.set(bp + "status", b.status());
                yml.set(bp + "missed-closes", b.missedCloses());
                yml.set(bp + "arrears-coupon", b.arrearsCoupon());
                yml.set(bp + "arrears-principal", b.arrearsPrincipal());
                yml.set(bp + "recovered", b.recovered());
            }
            for (Map.Entry<UUID, Map<String, Double>> e : l.bondHoldings().entrySet()) {
                for (Map.Entry<String, Double> h : e.getValue().entrySet()) {
                    yml.set(p + "bond-holdings." + e.getKey() + "." + h.getKey(), h.getValue());
                }
            }
            for (MarketListing.BondOffer o : l.bondOffers()) {
                String op = p + "bond-offers." + o.id() + ".";
                yml.set(op + "issue", o.issueId() == null ? "" : o.issueId().toString());
                yml.set(op + "seller", o.sellerKey());
                yml.set(op + "face", o.face());
                yml.set(op + "price-per-face", o.pricePerFace());
            }
            yml.set(p + "fund-cash", l.fundCash());
            for (Map.Entry<String, Double> e : l.fundUnits().entrySet()) {
                yml.set(p + "fund-units." + e.getKey(), e.getValue());
            }

            // SPEC 33 wave C books.
            for (MarketListing.OptionContract o : l.options()) {
                String op = p + "options." + o.id() + ".";
                yml.set(op + "writer", o.writerKey());
                yml.set(op + "buyer", o.buyerKey());
                yml.set(op + "call", o.call());
                yml.set(op + "contracts", o.contracts());
                yml.set(op + "strike", o.strike());
                yml.set(op + "premium", o.premium());
                yml.set(op + "escrow", o.escrow());
                yml.set(op + "term-days", o.termDays());
                yml.set(op + "closes-elapsed", o.closesElapsed());
                yml.set(op + "status", o.status());
            }
            for (MarketListing.FutureContract f : l.futures()) {
                String fp = p + "futures." + f.id() + ".";
                yml.set(fp + "holder", f.holderKey());
                yml.set(fp + "commodity", f.commodity());
                yml.set(fp + "long", f.longSide());
                yml.set(fp + "contracts", f.contracts());
                yml.set(fp + "entry-spot", f.entrySpot());
                yml.set(fp + "margin", f.margin());
                yml.set(fp + "term-days", f.termDays());
                yml.set(fp + "closes-elapsed", f.closesElapsed());
                yml.set(fp + "status", f.status());
            }
            for (Map.Entry<String, Double> e : l.spotPrices().entrySet()) {
                yml.set(p + "spot-prices." + e.getKey(), e.getValue());
            }
            yml.set(p + "futures-closes", l.futuresCloses());
            if (l.proxyFight() != null) {
                String pp = p + "proxy-fight.";
                yml.set(pp + "raider", l.proxyFight().raiderKey());
                yml.set(pp + "appointee", l.proxyFight().appointee() == null
                        ? "" : l.proxyFight().appointee().toString());
                yml.set(pp + "closes-left", l.proxyFight().closesLeft());
                yml.set(pp + "white-knight", l.proxyFight().whiteKnightKey());
                yml.set(pp + "started-at", l.proxyFight().startedAt());
                for (Map.Entry<String, Boolean> e : l.proxyFight().votes().entrySet()) {
                    yml.set(pp + "votes." + e.getKey(), e.getValue());
                }
            }
            yml.set(p + "proxy-cooldown-closes", l.proxyCooldownCloses());
            yml.set(p + "bank-confidence", l.bankConfidence());
            yml.set(p + "crisis-closes", l.crisisCloses());
            yml.set(p + "bank-collapsed", l.bankCollapsed());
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
