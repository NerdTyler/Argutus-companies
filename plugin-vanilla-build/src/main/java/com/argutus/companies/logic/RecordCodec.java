package com.argutus.companies.logic;

import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * SPEC section 20.3: the shared-record codecs. A CompanyRecord /
 * ListingRecord is a flat string map (sorted keys = byte-stable
 * serialization in store/SharedRecordStore). The company codec
 * carries the ENTITY slice only - claims, landlords, eviction
 * deadlines, HQ/home location and storage are physical facts and
 * never enter a shared record (20.2); they ride the per-server
 * local slice instead ({@link #encodeLocalSlice}).
 *
 * Every record carries {@code revision} + {@code writer} (spine
 * rule 3); a record missing either stamp is REJECTED on decode,
 * never defaulted (20.13 pin 1).
 */
public final class RecordCodec {

    private RecordCodec() {
    }

    // ---------- shared string plumbing ----------

    private static String enc(String s) {
        return s == null ? "" : Base64.getUrlEncoder().withoutPadding()
                .encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String dec(String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        return new String(Base64.getUrlDecoder().decode(s), StandardCharsets.UTF_8);
    }

    /** dec() with the empty string preserved: fields that are "" rather than null by model contract. */
    private static String decOrEmpty(String s) {
        String v = dec(s);
        return v == null ? "" : v;
    }

    private static String joinUuid(Iterable<UUID> ids) {
        List<String> out = new ArrayList<>();
        ids.forEach(id -> out.add(id.toString()));
        out.sort(String::compareTo);
        return String.join(",", out);
    }

    private static List<UUID> parseUuids(String v) {
        List<UUID> out = new ArrayList<>();
        if (v != null && !v.isEmpty()) {
            for (String s : v.split(",")) {
                out.add(UUID.fromString(s));
            }
        }
        return out;
    }

    private static String d(double v) {
        return Double.toString(v);
    }

    private static double pd(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? 0 : Double.parseDouble(v);
    }

    /** pd() that degrades a malformed value to 0 instead of rejecting the record (SPEC 31 fields). */
    private static double pdSafe(Map<String, String> m, String k) {
        try {
            double v = pd(m, k);
            return Double.isNaN(v) || Double.isInfinite(v) ? 0 : v;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int piSafe(Map<String, String> m, String k) {
        try {
            return pi(m, k);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static long pl(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? 0 : Long.parseLong(v);
    }

    private static int pi(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null ? 0 : Integer.parseInt(v);
    }

    private static boolean pb(Map<String, String> m, String k) {
        return Boolean.parseBoolean(m.getOrDefault(k, "false"));
    }

    private static UUID pu(Map<String, String> m, String k) {
        String v = m.get(k);
        return v == null || v.isEmpty() ? null : UUID.fromString(v);
    }

    private static void stamps(Map<String, String> m, long revision, String writer) {
        m.put("revision", Long.toString(revision));
        m.put("writer", writer == null ? "" : writer);
    }

    /** Spine rule 3 gate for decoders: both stamps must be present and parse. */
    public static void requireStamps(Map<String, String> m) {
        if (m.get("revision") == null || m.get("writer") == null || m.get("writer").isEmpty()) {
            throw new IllegalArgumentException("shared record missing revision/writer stamp");
        }
        Long.parseLong(m.get("revision"));
    }

    public static long revisionOf(Map<String, String> m) {
        return pl(m, "revision");
    }

    // ---------- CompanyRecord (20.3.1) ----------

    public static Map<String, String> encodeCompany(Company co) {
        Map<String, String> m = new TreeMap<>();
        m.put("id", co.id().toString());
        m.put("name", enc(co.name()));
        m.put("ceo", co.ceo().toString());
        m.put("board", joinUuid(co.board()));
        List<String> emp = new ArrayList<>();
        co.employees().forEach((id, joined) -> emp.add(id + "=" + joined));
        emp.sort(String::compareTo);
        m.put("employees", String.join(";", emp));
        m.put("treasury", d(co.treasury()));
        m.put("industry", enc(co.industry()));
        m.put("industry-changed-at", Long.toString(co.industryChangedAt()));
        m.put("created-at", Long.toString(co.createdAt()));
        m.put("tenancy-grants", joinUuid(co.tenancyGrants()));
        m.put("charters", joinUuid(co.charters()));
        // SPEC 30 additive: absent on old records = charters not yet migrated.
        m.put("charter-terms", CharterHistoryMath.encodeTerms(co.charterTerms().values()));
        if (co.monopolyFaction() != null) {
            m.put("monopoly.faction", co.monopolyFaction().toString());
            m.put("monopoly.industry", enc(co.monopolyIndustry()));
            m.put("monopoly.expires-at", Long.toString(co.monopolyExpiresAt()));
        }
        m.put("blessed-by", co.blessedBy() == null ? "" : co.blessedBy().toString());
        m.put("vassal-of", co.vassalOf() == null ? "" : co.vassalOf().toString());
        m.put("certified-until", Long.toString(co.certifiedUntil()));
        m.put("expansion-frozen", Boolean.toString(co.expansionFrozen()));
        m.put("last-audit-at", Long.toString(co.lastAuditAt()));
        m.put("trade-suspended", Boolean.toString(co.tradeSuspended()));
        m.put("suspended-by", co.suspendedBy() == null ? "" : co.suspendedBy().toString());
        m.put("wage", d(co.wage()));
        m.put("last-payday-at", Long.toString(co.lastPaydayAt()));
        m.put("unpaid-wages", Boolean.toString(co.unpaidWages()));
        m.put("debt", d(co.debt()));
        m.put("debt-since", Long.toString(co.debtSince()));
        // SPEC 26 additive: absent on old records = 0 / no creditors.
        m.put("endowment-fund", d(co.endowmentFund()));
        List<String> dc = new ArrayList<>();
        co.debtCreditors().forEach((k, v) -> dc.add(enc(k) + "=" + d(v)));
        dc.sort(String::compareTo);
        m.put("debt-creditors", String.join(";", dc));
        if (co.pushoutCandidate() != null) {
            m.put("pushout.candidate", co.pushoutCandidate().toString());
            m.put("pushout.votes", joinUuid(co.pushoutVotes()));
            m.put("pushout.ends-at", Long.toString(co.pushoutEndsAt()));
        }
        m.put("pushout.last-at", Long.toString(co.lastPushoutAt()));
        m.put("strike.active", Boolean.toString(co.striking()));
        m.put("strike.votes", joinUuid(co.strikeVotes()));
        m.put("strike.strikers", joinUuid(co.strikers()));
        m.put("strike.ends-at", Long.toString(co.strikeEndsAt()));
        List<String> rc = new ArrayList<>();
        co.rejoinCooldowns().forEach((id, until) -> rc.add(id + "=" + until));
        rc.sort(String::compareTo);
        m.put("rejoin-cooldowns", String.join(";", rc));
        // SPEC 28 additive: absent on old records = never chartered.
        m.put("chartered-faction", enc(co.charteredFaction()));
        m.put("dissolved-into-faction", Boolean.toString(co.dissolvedIntoFaction()));
        m.put("parent-company", co.parentCompany() == null ? "" : co.parentCompany().toString());
        m.put("owner-faction", co.ownerFaction() == null ? "" : co.ownerFaction().toString());
        m.put("bank.deposit-rate", d(co.bankDepositRate()));
        m.put("bank.frozen", Boolean.toString(co.bankFrozen()));
        m.put("bank.microloans", Boolean.toString(co.microloansEnabled()));
        m.put("bank.npc", Boolean.toString(co.npcBank()));
        m.put("bank.guarantee-faction", co.depositGuaranteeFaction() == null ? "" : co.depositGuaranteeFaction().toString());
        m.put("owner-server", co.ownerServer() == null ? "" : co.ownerServer());
        m.put("founding-server", co.foundingServer() == null ? "" : co.foundingServer());
        m.put("home-faction", co.homeFaction() == null ? "" : co.homeFaction().toString());
        List<String> hi = new ArrayList<>(co.holdingsIndex().keySet());
        hi.sort(String::compareTo);
        for (String server : hi) {
            Company.HoldingsSummary h = co.holdingsIndex().get(server);
            m.put("holdings." + server + ".claims", Integer.toString(h.claims()));
            m.put("holdings." + server + ".hq", Boolean.toString(h.hq()));
        }
        stamps(m, co.revision(), co.writer());
        return m;
    }

    public static Company decodeCompany(Map<String, String> m) {
        requireStamps(m);
        Company co = new Company(UUID.fromString(m.get("id")), dec(m.get("name")),
                UUID.fromString(m.get("ceo")), pl(m, "created-at"));
        co.board().addAll(parseUuids(m.get("board")));
        String emp = m.get("employees");
        if (emp != null && !emp.isEmpty()) {
            for (String e : emp.split(";")) {
                String[] kv = e.split("=", 2);
                co.employees().put(UUID.fromString(kv[0]), Long.parseLong(kv[1]));
            }
        }
        co.setTreasury(pd(m, "treasury"));
        co.setIndustry(dec(m.get("industry")));
        co.setIndustryChangedAt(pl(m, "industry-changed-at"));
        co.tenancyGrants().addAll(parseUuids(m.get("tenancy-grants")));
        co.charters().addAll(parseUuids(m.get("charters")));
        co.charterTerms().putAll(CharterHistoryMath.decodeTerms(m.get("charter-terms")));
        if (pu(m, "monopoly.faction") != null) {
            co.setMonopoly(pu(m, "monopoly.faction"), dec(m.get("monopoly.industry")), pl(m, "monopoly.expires-at"));
        }
        co.setBlessedBy(pu(m, "blessed-by"));
        co.setVassalOf(pu(m, "vassal-of"));
        co.setCertifiedUntil(pl(m, "certified-until"));
        co.setExpansionFrozen(pb(m, "expansion-frozen"));
        co.setLastAuditAt(pl(m, "last-audit-at"));
        co.setTradeSuspended(pb(m, "trade-suspended"));
        co.setSuspendedBy(pu(m, "suspended-by"));
        co.setWage(pd(m, "wage"));
        co.setLastPaydayAt(pl(m, "last-payday-at"));
        co.setUnpaidWages(pb(m, "unpaid-wages"));
        co.setDebt(pd(m, "debt"));
        co.setDebtSince(pl(m, "debt-since"));
        co.setEndowmentFund(pd(m, "endowment-fund"));
        String dc = m.get("debt-creditors");
        if (dc != null && !dc.isEmpty()) {
            for (String e : dc.split(";")) {
                String[] kv = e.split("=", 2);
                if (kv.length == 2) {
                    try {
                        co.debtCreditors().put(dec(kv[0]), Double.parseDouble(kv[1]));
                    } catch (NumberFormatException ignored) {
                        // one malformed creditor never sinks the record
                    }
                }
            }
        }
        if (pu(m, "pushout.candidate") != null) {
            co.setPushoutCandidate(pu(m, "pushout.candidate"));
            co.pushoutVotes().addAll(parseUuids(m.get("pushout.votes")));
            co.setPushoutEndsAt(pl(m, "pushout.ends-at"));
        }
        co.setLastPushoutAt(pl(m, "pushout.last-at"));
        co.setStriking(pb(m, "strike.active"));
        co.strikeVotes().addAll(parseUuids(m.get("strike.votes")));
        co.strikers().addAll(parseUuids(m.get("strike.strikers")));
        co.setStrikeEndsAt(pl(m, "strike.ends-at"));
        String rc = m.get("rejoin-cooldowns");
        if (rc != null && !rc.isEmpty()) {
            for (String e : rc.split(";")) {
                String[] kv = e.split("=", 2);
                co.rejoinCooldowns().put(UUID.fromString(kv[0]), Long.parseLong(kv[1]));
            }
        }
        co.setCharteredFaction(dec(m.get("chartered-faction")));
        co.setDissolvedIntoFaction(pb(m, "dissolved-into-faction"));
        co.setParentCompany(pu(m, "parent-company"));
        co.setOwnerFaction(pu(m, "owner-faction"));
        co.setBankDepositRate(pd(m, "bank.deposit-rate"));
        co.setBankFrozen(pb(m, "bank.frozen"));
        co.setMicroloansEnabled(Boolean.parseBoolean(m.getOrDefault("bank.microloans", "true")));
        co.setNpcBank(pb(m, "bank.npc"));
        co.setDepositGuaranteeFaction(pu(m, "bank.guarantee-faction"));
        co.setOwnerServer(m.getOrDefault("owner-server", ""));
        co.setFoundingServer(m.getOrDefault("founding-server", ""));
        co.setHomeFaction(pu(m, "home-faction"));
        for (String k : m.keySet()) {
            if (k.startsWith("holdings.") && k.endsWith(".claims")) {
                String server = k.substring("holdings.".length(), k.length() - ".claims".length());
                co.holdingsIndex().put(server, new Company.HoldingsSummary(
                        pi(m, k), pb(m, "holdings." + server + ".hq")));
            }
        }
        co.setRevision(pl(m, "revision"));
        co.setWriter(m.get("writer"));
        return co;
    }

    // ---------- per-server local slice (20.3, companies-local.yml) ----------

    /** The physical facts of ONE company on ONE server: never shared. */
    public static Map<String, String> encodeLocalSlice(Company co) {
        Map<String, String> m = new TreeMap<>();
        m.put("id", co.id().toString());
        List<String> claims = new ArrayList<>(co.claims());
        claims.sort(String::compareTo);
        m.put("claims", String.join(",", claims.stream().map(RecordCodec::enc).toList()));
        List<String> ll = new ArrayList<>();
        co.claimLandlords().forEach((k, v) -> ll.add(enc(k) + "=" + v));
        ll.sort(String::compareTo);
        m.put("claim-landlords", String.join(";", ll));
        List<String> ev = new ArrayList<>();
        co.evictionDeadlines().forEach((k, v) -> ev.add(enc(k) + "=" + v));
        ev.sort(String::compareTo);
        m.put("eviction-deadlines", String.join(";", ev));
        m.put("hq", enc(co.hqKey()));
        m.put("has-home", Boolean.toString(co.hasHome()));
        if (co.hasHome()) {
            m.put("home.world", enc(co.homeWorld()));
            m.put("home.x", d(co.homeX()));
            m.put("home.y", d(co.homeY()));
            m.put("home.z", d(co.homeZ()));
            m.put("home.yaw", Float.toString(co.homeYaw()));
            m.put("home.pitch", Float.toString(co.homePitch()));
        }
        m.put("storage", co.storageData() == null ? "" : co.storageData());
        return m;
    }

    public static void applyLocalSlice(Company co, Map<String, String> m) {
        String claims = m.get("claims");
        if (claims != null && !claims.isEmpty()) {
            for (String s : claims.split(",")) {
                co.claims().add(dec(s));
            }
        }
        String ll = m.get("claim-landlords");
        if (ll != null && !ll.isEmpty()) {
            for (String e : ll.split(";")) {
                String[] kv = e.split("=", 2);
                co.claimLandlords().put(dec(kv[0]), UUID.fromString(kv[1]));
            }
        }
        String ev = m.get("eviction-deadlines");
        if (ev != null && !ev.isEmpty()) {
            for (String e : ev.split(";")) {
                String[] kv = e.split("=", 2);
                co.evictionDeadlines().put(dec(kv[0]), Long.parseLong(kv[1]));
            }
        }
        co.setHqKey(dec(m.get("hq")));
        if (pb(m, "has-home")) {
            co.setHome(dec(m.get("home.world")), pd(m, "home.x"), pd(m, "home.y"), pd(m, "home.z"),
                    (float) pd(m, "home.yaw"), (float) pd(m, "home.pitch"));
        }
        String storage = m.get("storage");
        co.setStorageData(storage == null || storage.isEmpty() ? null : storage);
    }

    // ---------- ListingRecord (20.3.2) ----------

    public static Map<String, String> encodeListing(MarketListing l) {
        Map<String, String> m = new TreeMap<>();
        m.put("id", l.companyId().toString());
        m.put("listed", Boolean.toString(l.listed()));
        m.put("listed-at", Long.toString(l.listedAt()));
        m.put("authorized", Integer.toString(l.authorized()));
        m.put("last-price", d(l.lastPrice()));
        m.put("prev-price", d(l.prevPrice()));
        m.put("payout-ratio", d(l.payoutRatio()));
        m.put("has-baseline", Boolean.toString(l.hasBaseline()));
        m.put("treasury-at-last-close", d(l.treasuryAtLastClose()));
        m.put("npc-trader", Boolean.toString(l.npcTrader()));
        m.put("capital-flow-today", d(l.capitalFlowTodayValue()));
        m.put("related-party-today", d(l.relatedPartyTodayValue()));
        m.put("last-close-date", l.lastCloseDate());
        // SPEC 31 (1.3.29) market-sim wave A fields ride the shared
        // record like every other listing field (20.3.2).
        m.put("maker-reserve", d(l.makerReserve()));
        m.put("maker-shares", Integer.toString(l.makerShares()));
        m.put("sentiment", d(l.sentiment()));
        m.put("sentiment-headline", enc(l.sentimentHeadline()));
        m.put("closes-since-report", Integer.toString(l.closesSinceReport()));
        List<String> h = new ArrayList<>();
        l.holdings().forEach((k, v) -> {
            if (v > 0) {
                h.add(enc(k) + "=" + v);
            }
        });
        h.sort(String::compareTo);
        m.put("holdings", String.join(";", h));
        List<String> es = new ArrayList<>();
        l.escrows().forEach((loan, shares) -> es.add(loan + "=" + shares));
        es.sort(String::compareTo);
        m.put("escrows", String.join(";", es));
        List<String> src = new ArrayList<>();
        l.escrowSources().forEach((loan, split) -> {
            List<String> parts = new ArrayList<>();
            split.forEach((k, v) -> {
                if (v > 0) {
                    parts.add(enc(k) + ":" + v);
                }
            });
            parts.sort(String::compareTo);
            src.add(loan + "=" + String.join(",", parts));
        });
        src.sort(String::compareTo);
        m.put("escrow-sources", String.join(";", src));
        m.put("earnings-ring", joinDoubles(l.earningsRing()));
        m.put("treasury-closes", joinDoubles(l.treasuryCloses()));
        m.put("net-closes", joinDoubles(l.netCloses()));
        m.put("price-history", joinDoubles(l.priceHistory()));
        List<String> cs = new ArrayList<>();
        l.controlSince().forEach((k, v) -> cs.add(enc(k) + "=" + v));
        cs.sort(String::compareTo);
        m.put("control-since", String.join(";", cs));
        List<String> tt = new ArrayList<>();
        l.tradedToday().forEach((k, v) -> {
            if (v > 0) {
                tt.add(enc(k) + "=" + v);
            }
        });
        tt.sort(String::compareTo);
        m.put("traded-today", String.join(";", tt));
        List<String> ch = new ArrayList<>();
        l.citizenHome().forEach((id, server) -> ch.add(id + "=" + server));
        ch.sort(String::compareTo);
        m.put("citizen-home", String.join(";", ch));
        // SPEC 32 (1.3.30) market-sim wave B fields ride the shared
        // record like every other listing field (20.3.2): shorts on
        // the shorted listing, bond issues/holdings/offers on the
        // issuer's record, fund cash/units on the fund book record.
        List<String> sh = new ArrayList<>();
        l.shorts().forEach((k, v) -> {
            if (v.shares() > 0) {
                sh.add(enc(k) + "=" + v.shares() + ":" + v.lentFromMaker() + ":"
                        + d(v.proceeds()) + ":" + d(v.collateral()) + ":"
                        + d(v.feesPaid()) + ":" + v.openedAt());
            }
        });
        sh.sort(String::compareTo);
        m.put("shorts", String.join(";", sh));
        List<String> bi = new ArrayList<>();
        for (MarketListing.BondIssue b : l.bondIssues()) {
            bi.add(b.id() + "=" + d(b.faceOutstanding()) + ":" + d(b.inventoryFace()) + ":"
                    + d(b.couponPercent()) + ":" + b.termDays() + ":" + b.issuedAt() + ":"
                    + b.closesElapsed() + ":" + b.closesSinceCoupon() + ":" + b.status() + ":"
                    + b.missedCloses() + ":" + d(b.arrearsCoupon()) + ":"
                    + d(b.arrearsPrincipal()) + ":" + d(b.recovered()));
        }
        bi.sort(String::compareTo);
        m.put("bond-issues", String.join(";", bi));
        List<String> bh = new ArrayList<>();
        l.bondHoldings().forEach((issue, holders) -> holders.forEach((k, v) -> {
            if (v > 0) {
                bh.add(issue + "=" + enc(k) + ":" + d(v));
            }
        }));
        bh.sort(String::compareTo);
        m.put("bond-holdings", String.join(";", bh));
        List<String> bo = new ArrayList<>();
        for (MarketListing.BondOffer o : l.bondOffers()) {
            if (o.face() > 0 && o.issueId() != null) {
                bo.add(o.id() + "=" + o.issueId() + ":" + enc(o.sellerKey()) + ":"
                        + d(o.face()) + ":" + d(o.pricePerFace()));
            }
        }
        bo.sort(String::compareTo);
        m.put("bond-offers", String.join(";", bo));
        m.put("fund-cash", d(l.fundCash()));
        List<String> fu = new ArrayList<>();
        l.fundUnits().forEach((k, v) -> {
            if (v > 0) {
                fu.add(enc(k) + "=" + d(v));
            }
        });
        fu.sort(String::compareTo);
        m.put("fund-units", String.join(";", fu));

        // SPEC 33 (1.3.31) wave C fields ride the shared record like
        // every other listing field (20.3.2): options on the
        // underlying, futures/spot on the futures book, proxy fight
        // on the target, bank confidence on the bank's record.
        List<String> oc = new ArrayList<>();
        for (MarketListing.OptionContract o : l.options()) {
            if (o.contracts() > 0) {
                oc.add(o.id() + "=" + enc(o.writerKey()) + ":" + enc(o.buyerKey()) + ":"
                        + (o.call() ? "1" : "0") + ":" + o.contracts() + ":"
                        + d(o.strike()) + ":" + d(o.premium()) + ":" + d(o.escrow()) + ":"
                        + o.termDays() + ":" + o.closesElapsed() + ":" + o.status());
            }
        }
        oc.sort(String::compareTo);
        m.put("options", String.join(";", oc));
        List<String> fc = new ArrayList<>();
        for (MarketListing.FutureContract f : l.futures()) {
            if (f.contracts() > 0) {
                fc.add(f.id() + "=" + enc(f.holderKey()) + ":" + enc(f.commodity()) + ":"
                        + (f.longSide() ? "1" : "0") + ":" + f.contracts() + ":"
                        + d(f.entrySpot()) + ":" + d(f.margin()) + ":"
                        + f.termDays() + ":" + f.closesElapsed() + ":" + f.status());
            }
        }
        fc.sort(String::compareTo);
        m.put("futures", String.join(";", fc));
        List<String> sp = new ArrayList<>();
        l.spotPrices().forEach((k, v) -> {
            if (v != null && v > 0) {
                sp.add(enc(k) + "=" + d(v));
            }
        });
        sp.sort(String::compareTo);
        m.put("spot-prices", String.join(";", sp));
        m.put("futures-closes", Long.toString(l.futuresCloses()));
        if (l.proxyFight() != null) {
            MarketListing.ProxyFight fight = l.proxyFight();
            List<String> votes = new ArrayList<>();
            fight.votes().forEach((k, v) -> votes.add(enc(k) + ":" + (Boolean.TRUE.equals(v) ? "1" : "0")));
            votes.sort(String::compareTo);
            m.put("proxy-fight", enc(fight.raiderKey()) + ":"
                    + (fight.appointee() == null ? "" : fight.appointee().toString()) + ":"
                    + fight.closesLeft() + ":" + enc(fight.whiteKnightKey()) + ":"
                    + fight.startedAt() + ":" + String.join(",", votes));
        } else {
            m.put("proxy-fight", "");
        }
        m.put("proxy-cooldown-closes", Integer.toString(l.proxyCooldownCloses()));
        m.put("bank-confidence", d(l.bankConfidence()));
        m.put("crisis-closes", Integer.toString(l.crisisCloses()));
        m.put("bank-collapsed", Boolean.toString(l.bankCollapsed()));
        stamps(m, l.revision(), l.writer());
        return m;
    }

    private static String joinDoubles(List<Double> values) {
        List<String> out = new ArrayList<>();
        values.forEach(v -> out.add(Double.toString(v)));
        return String.join(",", out);
    }

    public static MarketListing decodeListing(Map<String, String> m) {
        requireStamps(m);
        MarketListing l = new MarketListing(UUID.fromString(m.get("id")));
        l.setListed(pb(m, "listed"));
        l.setListedAt(pl(m, "listed-at"));
        l.setAuthorized(pi(m, "authorized"));
        l.setLastPrice(pd(m, "last-price"));
        l.setPrevPrice(pd(m, "prev-price"));
        l.setPayoutRatio(pd(m, "payout-ratio"));
        l.setHasBaseline(pb(m, "has-baseline"));
        l.setTreasuryAtLastClose(pd(m, "treasury-at-last-close"));
        l.setNpcTrader(pb(m, "npc-trader"));
        l.setCapitalFlowToday(pd(m, "capital-flow-today"));
        l.setRelatedPartyToday(pd(m, "related-party-today"));
        l.setLastCloseDate(m.getOrDefault("last-close-date", ""));
        // SPEC 31 fields: absent on pre-1.3.29 records (defaults 0/""),
        // malformed values degrade to the default, never sink the record.
        l.setMakerReserve(pdSafe(m, "maker-reserve"));
        l.setMakerShares(piSafe(m, "maker-shares"));
        l.setSentiment(pdSafe(m, "sentiment"));
        try {
            l.setSentimentHeadline(decOrEmpty(m.get("sentiment-headline")));
        } catch (IllegalArgumentException e) {
            l.setSentimentHeadline("");
        }
        l.setClosesSinceReport(piSafe(m, "closes-since-report"));
        String h = m.get("holdings");
        if (h != null && !h.isEmpty()) {
            for (String e : h.split(";")) {
                String[] kv = e.split("=", 2);
                l.holdings().put(dec(kv[0]), Integer.parseInt(kv[1]));
            }
        }
        String es = m.get("escrows");
        if (es != null && !es.isEmpty()) {
            for (String e : es.split(";")) {
                String[] kv = e.split("=", 2);
                l.escrows().put(UUID.fromString(kv[0]), Integer.parseInt(kv[1]));
            }
        }
        String src = m.get("escrow-sources");
        if (src != null && !src.isEmpty()) {
            for (String e : src.split(";")) {
                String[] kv = e.split("=", 2);
                Map<String, Integer> split = new java.util.HashMap<>();
                if (!kv[1].isEmpty()) {
                    for (String p : kv[1].split(",")) {
                        String[] pv = p.split(":", 2);
                        split.put(dec(pv[0]), Integer.parseInt(pv[1]));
                    }
                }
                l.escrowSources().put(UUID.fromString(kv[0]), split);
            }
        }
        parseDoubles(m.get("earnings-ring"), l.earningsRing());
        parseDoubles(m.get("treasury-closes"), l.treasuryCloses());
        parseDoubles(m.get("net-closes"), l.netCloses());
        parseDoubles(m.get("price-history"), l.priceHistory());
        String cs = m.get("control-since");
        if (cs != null && !cs.isEmpty()) {
            for (String e : cs.split(";")) {
                String[] kv = e.split("=", 2);
                l.controlSince().put(dec(kv[0]), Long.parseLong(kv[1]));
            }
        }
        String tt = m.get("traded-today");
        if (tt != null && !tt.isEmpty()) {
            for (String e : tt.split(";")) {
                String[] kv = e.split("=", 2);
                l.tradedToday().put(dec(kv[0]), Integer.parseInt(kv[1]));
            }
        }
        String ch = m.get("citizen-home");
        if (ch != null && !ch.isEmpty()) {
            for (String e : ch.split(";")) {
                String[] kv = e.split("=", 2);
                l.citizenHome().put(UUID.fromString(kv[0]), kv[1]);
            }
        }
        // SPEC 32 fields: absent on pre-1.3.30 records (empty books),
        // malformed entries degrade to skipped, never sink the record.
        decodeWaveB(m, l);
        decodeWaveC(m, l);
        l.setRevision(pl(m, "revision"));
        l.setWriter(m.get("writer"));
        return l;
    }

    private static void parseDoubles(String v, List<Double> out) {
        if (v != null && !v.isEmpty()) {
            for (String s : v.split(",")) {
                out.add(Double.parseDouble(s));
            }
        }
    }

    // ---------- ContractRecord (section 22, 1.3.19) ----------

    /**
     * The whole contract (SPEC section 6) as one shared shard: every
     * field the other server needs to render and settle the contract
     * honestly - poster, terms, pay, the delivery stamp (origin town
     * + chest point) and the origin-server tag (22.2). The escrow is
     * NOT a field: it was withdrawn from the poster at post time and
     * the reward figure on this record is the whole of it (22.4).
     */
    public static Map<String, String> encodeContract(
            com.argutus.companies.model.Contract ct) {
        Map<String, String> m = new TreeMap<>();
        m.put("id", ct.id().toString());
        m.put("poster-type", ct.posterType().name());
        m.put("poster-id", ct.posterId().toString());
        m.put("poster-name", enc(ct.posterName()));
        m.put("poster-gov", enc(ct.posterGov()));
        m.put("kind", ct.kind().name());
        m.put("item", enc(ct.item()));
        m.put("amount", Integer.toString(ct.amount()));
        m.put("delivered", Integer.toString(ct.delivered()));
        m.put("description", enc(ct.description()));
        m.put("reward", d(ct.reward()));
        m.put("state", ct.state().name());
        m.put("acceptor-company", ct.acceptorCompany() == null ? "" : ct.acceptorCompany().toString());
        m.put("acceptor-player", ct.acceptorPlayer() == null ? "" : ct.acceptorPlayer().toString());
        m.put("open-to-individuals", Boolean.toString(ct.openToIndividuals()));
        m.put("created-at", Long.toString(ct.createdAt()));
        m.put("expires-at", Long.toString(ct.expiresAt()));
        m.put("accepted-at", Long.toString(ct.acceptedAt()));
        m.put("completion-requested", Boolean.toString(ct.completionRequested()));
        m.put("gift-declared", Boolean.toString(ct.giftDeclared()));
        m.put("origin-town", enc(ct.originTown()));
        m.put("delivery-point", enc(ct.deliveryPoint()));
        m.put("origin-server", ct.originServer() == null ? "" : ct.originServer());
        // Section 24 (1.3.22): deposit tax lots, "factionId|gov|units"
        // joined by ';' (empty faction/gov = wilderness lot).
        StringBuilder lots = new StringBuilder();
        for (com.argutus.companies.model.Contract.TaxLot lot : ct.taxLots()) {
            if (lots.length() > 0) lots.append(';');
            lots.append(lot.factionId() == null ? "" : lot.factionId().toString())
                    .append('|').append(lot.governmentId() == null ? "" : lot.governmentId())
                    .append('|').append(lot.units());
        }
        m.put("tax-lots", lots.toString());
        stamps(m, ct.revision(), ct.writer());
        return m;
    }

    public static com.argutus.companies.model.Contract decodeContract(Map<String, String> m) {
        requireStamps(m);
        com.argutus.companies.model.Contract ct = com.argutus.companies.model.Contract.restore(
                UUID.fromString(m.get("id")),
                com.argutus.companies.model.Contract.PosterType.valueOf(m.get("poster-type")),
                UUID.fromString(m.get("poster-id")),
                dec(m.get("poster-name")),
                dec(m.get("poster-gov")),
                com.argutus.companies.model.Contract.Kind.valueOf(m.get("kind")),
                decOrEmpty(m.get("item")),
                pi(m, "amount"),
                decOrEmpty(m.get("description")),
                pd(m, "reward"),
                pb(m, "open-to-individuals"),
                pl(m, "created-at"),
                pl(m, "expires-at"));
        ct.setDelivered(pi(m, "delivered"));
        ct.setState(com.argutus.companies.model.Contract.State.valueOf(
                m.getOrDefault("state", "OPEN")));
        ct.setAcceptorCompany(pu(m, "acceptor-company"));
        ct.setAcceptorPlayer(pu(m, "acceptor-player"));
        ct.setAcceptedAt(pl(m, "accepted-at"));
        ct.setCompletionRequested(pb(m, "completion-requested"));
        ct.setGiftDeclared(pb(m, "gift-declared"));
        ct.setOriginTown(dec(m.get("origin-town")));
        ct.setDeliveryPoint(dec(m.get("delivery-point")));
        String origin = m.getOrDefault("origin-server", "");
        ct.setOriginServer(origin.isEmpty() ? null : origin);
        // Section 24: old shards carry no tax-lots field - they load
        // with no lots and the delivered count is the legacy share.
        String lots = m.getOrDefault("tax-lots", "");
        if (!lots.isEmpty()) {
            java.util.List<com.argutus.companies.model.Contract.TaxLot> parsed = new java.util.ArrayList<>();
            for (String entry : lots.split(";")) {
                String[] f = entry.split("\\|", -1);
                if (f.length != 3) continue;
                try {
                    int units = Integer.parseInt(f[2]);
                    if (units <= 0) continue;
                    parsed.add(new com.argutus.companies.model.Contract.TaxLot(
                            f[0].isEmpty() ? null : UUID.fromString(f[0]),
                            f[1].isEmpty() ? null : f[1], units));
                } catch (IllegalArgumentException ignored) {
                    // one malformed lot never sinks the record
                }
            }
            ct.setTaxLots(parsed);
        }
        ct.setRevision(pl(m, "revision"));
        ct.setWriter(m.get("writer"));
        return ct;
    }

    /** SPEC 32 wave B decode: every entry is independently malformed-safe. */
    private static void decodeWaveB(Map<String, String> m, MarketListing l) {
        String sh = m.get("shorts");
        if (sh != null && !sh.isEmpty()) {
            for (String e : sh.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":");
                    MarketListing.ShortPosition pos = new MarketListing.ShortPosition();
                    pos.setShares(Integer.parseInt(f[0]));
                    pos.setLentFromMaker(Integer.parseInt(f[1]));
                    pos.setProceeds(Double.parseDouble(f[2]));
                    pos.setCollateral(Double.parseDouble(f[3]));
                    pos.setFeesPaid(Double.parseDouble(f[4]));
                    pos.setOpenedAt(Long.parseLong(f[5]));
                    String key = dec(kv[0]);
                    if (key != null && pos.shares() > 0) {
                        l.shorts().put(key, pos);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        String bi = m.get("bond-issues");
        if (bi != null && !bi.isEmpty()) {
            for (String e : bi.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":");
                    MarketListing.BondIssue b = new MarketListing.BondIssue();
                    b.setId(UUID.fromString(kv[0]));
                    b.setFaceOutstanding(Double.parseDouble(f[0]));
                    b.setInventoryFace(Double.parseDouble(f[1]));
                    b.setCouponPercent(Double.parseDouble(f[2]));
                    b.setTermDays(Integer.parseInt(f[3]));
                    b.setIssuedAt(Long.parseLong(f[4]));
                    b.setClosesElapsed(Integer.parseInt(f[5]));
                    b.setClosesSinceCoupon(Integer.parseInt(f[6]));
                    b.setStatus(f[7]);
                    b.setMissedCloses(Integer.parseInt(f[8]));
                    b.setArrearsCoupon(Double.parseDouble(f[9]));
                    b.setArrearsPrincipal(Double.parseDouble(f[10]));
                    b.setRecovered(Double.parseDouble(f[11]));
                    l.bondIssues().add(b);
                } catch (RuntimeException ignored) {
                }
            }
        }
        String bh = m.get("bond-holdings");
        if (bh != null && !bh.isEmpty()) {
            for (String e : bh.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":", 2);
                    String key = dec(f[0]);
                    double face = Double.parseDouble(f[1]);
                    if (key != null && face > 0) {
                        l.bondHoldings().computeIfAbsent(UUID.fromString(kv[0]),
                                k -> new java.util.HashMap<>()).put(key, face);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        String bo = m.get("bond-offers");
        if (bo != null && !bo.isEmpty()) {
            for (String e : bo.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":");
                    MarketListing.BondOffer o = new MarketListing.BondOffer();
                    o.setId(UUID.fromString(kv[0]));
                    o.setIssueId(UUID.fromString(f[0]));
                    o.setSellerKey(decOrEmpty(f[1]));
                    o.setFace(Double.parseDouble(f[2]));
                    o.setPricePerFace(Double.parseDouble(f[3]));
                    if (o.face() > 0 && !o.sellerKey().isEmpty()) {
                        l.bondOffers().add(o);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        l.setFundCash(pdSafe(m, "fund-cash"));
        String fu = m.get("fund-units");
        if (fu != null && !fu.isEmpty()) {
            for (String e : fu.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String key = dec(kv[0]);
                    double units = Double.parseDouble(kv[1]);
                    if (key != null && units > 0 && !Double.isNaN(units)
                            && !Double.isInfinite(units)) {
                        l.fundUnits().put(key, units);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    /** SPEC 33 wave C decode: every entry is independently malformed-safe. */
    private static void decodeWaveC(Map<String, String> m, MarketListing l) {
        String oc = m.get("options");
        if (oc != null && !oc.isEmpty()) {
            for (String e : oc.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":");
                    MarketListing.OptionContract o = new MarketListing.OptionContract();
                    o.setId(UUID.fromString(kv[0]));
                    o.setWriterKey(decOrEmpty(f[0]));
                    o.setBuyerKey(decOrEmpty(f[1]));
                    o.setCall("1".equals(f[2]));
                    o.setContracts(Integer.parseInt(f[3]));
                    o.setStrike(Double.parseDouble(f[4]));
                    o.setPremium(Double.parseDouble(f[5]));
                    o.setEscrow(Double.parseDouble(f[6]));
                    o.setTermDays(Integer.parseInt(f[7]));
                    o.setClosesElapsed(Integer.parseInt(f[8]));
                    o.setStatus(f[9]);
                    if (o.contracts() > 0 && !o.writerKey().isEmpty()) {
                        l.options().add(o);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        String fc = m.get("futures");
        if (fc != null && !fc.isEmpty()) {
            for (String e : fc.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String[] f = kv[1].split(":");
                    MarketListing.FutureContract fut = new MarketListing.FutureContract();
                    fut.setId(UUID.fromString(kv[0]));
                    fut.setHolderKey(decOrEmpty(f[0]));
                    fut.setCommodity(decOrEmpty(f[1]));
                    fut.setLongSide("1".equals(f[2]));
                    fut.setContracts(Integer.parseInt(f[3]));
                    fut.setEntrySpot(Double.parseDouble(f[4]));
                    fut.setMargin(Double.parseDouble(f[5]));
                    fut.setTermDays(Integer.parseInt(f[6]));
                    fut.setClosesElapsed(Integer.parseInt(f[7]));
                    fut.setStatus(f[8]);
                    if (fut.contracts() > 0 && !fut.holderKey().isEmpty()
                            && !fut.commodity().isEmpty()) {
                        l.futures().add(fut);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        String sp = m.get("spot-prices");
        if (sp != null && !sp.isEmpty()) {
            for (String e : sp.split(";")) {
                try {
                    String[] kv = e.split("=", 2);
                    String key = dec(kv[0]);
                    double v = Double.parseDouble(kv[1]);
                    if (key != null && v > 0 && !Double.isNaN(v) && !Double.isInfinite(v)) {
                        l.spotPrices().put(key, v);
                    }
                } catch (RuntimeException ignored) {
                }
            }
        }
        try {
            l.setFuturesCloses(Long.parseLong(m.getOrDefault("futures-closes", "0")));
        } catch (RuntimeException ignored) {
        }
        String pf = m.get("proxy-fight");
        if (pf != null && !pf.isEmpty()) {
            try {
                String[] f = pf.split(":", 6);
                MarketListing.ProxyFight fight = new MarketListing.ProxyFight();
                fight.setRaiderKey(decOrEmpty(f[0]));
                if (!f[1].isEmpty()) {
                    fight.setAppointee(UUID.fromString(f[1]));
                }
                fight.setClosesLeft(Integer.parseInt(f[2]));
                fight.setWhiteKnightKey(decOrEmpty(f[3]));
                fight.setStartedAt(Long.parseLong(f[4]));
                if (f.length > 5 && !f[5].isEmpty()) {
                    for (String v : f[5].split(",")) {
                        String[] pv = v.split(":", 2);
                        String key = dec(pv[0]);
                        if (key != null) {
                            fight.votes().put(key, "1".equals(pv[1]));
                        }
                    }
                }
                if (!fight.raiderKey().isEmpty()) {
                    l.setProxyFight(fight);
                }
            } catch (RuntimeException ignored) {
            }
        }
        l.setProxyCooldownCloses(piSafe(m, "proxy-cooldown-closes"));
        l.setBankConfidence(m.containsKey("bank-confidence")
                ? pdSafe(m, "bank-confidence") : -1);
        l.setCrisisCloses(piSafe(m, "crisis-closes"));
        l.setBankCollapsed(Boolean.parseBoolean(m.getOrDefault("bank-collapsed", "false")));
    }
}
