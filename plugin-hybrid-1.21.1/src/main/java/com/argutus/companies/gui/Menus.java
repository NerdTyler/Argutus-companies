package com.argutus.companies.gui;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.BankManager;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.MarketManager;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.logic.BankMath;
import com.argutus.companies.logic.DonationMath;
import com.argutus.companies.logic.Industries;
import com.argutus.companies.logic.MarketMath;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import com.argutus.companies.model.CreditEntry;
import com.argutus.companies.model.DepositAccount;
import com.argutus.companies.model.Loan;
import com.argutus.companies.model.LoanApplication;
import com.argutus.companies.model.MarketListing;
import com.argutus.companies.model.Role;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The GUI layer (SPEC section 13A): /company opens the hub and every
 * management flow is completable through inventory menus. Buttons are
 * ItemStacks tagged with an action id in their persistent data; one
 * click handler routes them all into the same CompanyManager service
 * layer the commands use. Destructive actions route through a
 * confirmation screen. Long lists paginate at 45 entries.
 */
public final class Menus implements Listener {

    private static final int PAGE_SIZE = 45;

    private final ArgutusCompanies plugin;
    private final Prompts prompts;
    private final NamespacedKey actionKey;
    private final Map<UUID, Runnable> pendingConfirms = new ConcurrentHashMap<>();
    private final Map<UUID, ContractWizard> wizards = new ConcurrentHashMap<>();
    private final Map<UUID, BankWizard> bankWizards = new ConcurrentHashMap<>();
    private final Map<UUID, CharterWizard> charterWizards = new ConcurrentHashMap<>();

    /** Sovereign-charter wizard state (SPEC 28 GUI flow). */
    static final class CharterWizard {
        String town;
        String government;
        boolean secede;
        boolean dissolve;
    }

    /** Loan-application wizard state (SPEC section 18.12 apply flow). */
    static final class BankWizard {
        UUID bankId;
        double amount;
        int days = 30;
        double rate = 0.005;
        Loan.CollateralType collateral = Loan.CollateralType.NONE;
        String collateralRef;
        double equityPct;
        String purpose = "";
        Loan.PartyType borrower = Loan.PartyType.PLAYER;
    }

    private BankManager bank() {
        return plugin.bank();
    }

    private MarketManager market() {
        return plugin.market();
    }

    public void openBank(Player player) {
        Company co = own(player);
        open(player, holder(co != null && co.isBank() ? "bank" : "borrower", co));
    }

    /** Contract-posting wizard state (SPEC section 6 via GUI). */
    static final class ContractWizard {
        Contract.PosterType posterType = Contract.PosterType.PLAYER;
        Contract.Kind kind = Contract.Kind.DELIVERY;
        String item;
        int amount;
        double reward;
        String description = "";
        boolean openToIndividuals;
    }

    public Menus(ArgutusCompanies plugin, Prompts prompts) {
        this.plugin = plugin;
        this.prompts = prompts;
        this.actionKey = new NamespacedKey(plugin, "action");
    }

    private CompanyManager manager() {
        return plugin.manager();
    }

    // ---------- item helpers (PickMenu house style) ----------

    private ItemStack item(Material material, String name, List<String> lore, String action) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(CompanyManager.color(name));
            if (lore != null && !lore.isEmpty()) {
                List<String> colored = new ArrayList<>();
                for (String line : lore) {
                    colored.add(CompanyManager.color("&7" + line));
                }
                meta.setLore(colored);
            }
            if (action != null) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private ItemStack head(UUID player, String name, List<String> lore, String action) {
        ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
        if (stack.getItemMeta() instanceof SkullMeta meta) {
            meta.setOwningPlayer(Bukkit.getOfflinePlayer(player));
            meta.setDisplayName(CompanyManager.color(name));
            if (lore != null && !lore.isEmpty()) {
                List<String> colored = new ArrayList<>();
                for (String line : lore) {
                    colored.add(CompanyManager.color("&7" + line));
                }
                meta.setLore(colored);
            }
            if (action != null) {
                meta.getPersistentDataContainer().set(actionKey, PersistentDataType.STRING, action);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private String actionOf(ItemStack stack) {
        if (stack == null || stack.getItemMeta() == null) {
            return null;
        }
        return stack.getItemMeta().getPersistentDataContainer().get(actionKey, PersistentDataType.STRING);
    }

    // ---------- generic screen plumbing ----------

    private Inventory build(Player player, MenuHolder holder, String title, int size) {
        Inventory inv = Bukkit.createInventory(holder, size, CompanyManager.color(title));
        holder.setInventory(inv);
        return inv;
    }

    private void footer(MenuHolder holder, Inventory inv, String backAction) {
        int size = inv.getSize();
        if (holder.page > 0) {
            inv.setItem(size - 9, item(Material.ARROW, "&e← Previous page", null, "page:prev"));
        }
        inv.setItem(size - 5, item(Material.BARRIER, "&cBack", null, backAction));
        // GUI-flow fix wave (1.3.10, audit S1): the Next arrow renders
        // only when a further page exists. Screens note their list
        // (noteList, called by pageSlice and the windowed screens);
        // an unnoted screen keeps the historical always-render.
        // Tail fix (1.3.11, re-audit NEW-1): the two non-list screens
        // that use this footer (loan detail, market company page) now
        // note an EMPTY list, so the arrow stays down there too — no
        // render-only buttons anywhere.
        if (nextArrowShown(holder.listTotal, holder.page, holder.listPageSize)) {
            inv.setItem(size - 1, item(Material.ARROW, "&eNext page →", null, "page:next"));
        }
    }

    /** Whether the footer draws its Next arrow (pure; unit-pinned). */
    static boolean nextArrowShown(int listTotal, int page, int listPageSize) {
        return listTotal < 0 || hasNextPage(page, listPageSize, listTotal);
    }

    /** Whether a list paged at pageSize has a page after this one (pure; unit-pinned). */
    static boolean hasNextPage(int page, int pageSize, int total) {
        return pageSize > 0 && total > 0 && (page + 1) * pageSize < total;
    }

    /** The last valid page index for a list (pure; unit-pinned). */
    static int clampPage(int page, int total, int pageSize) {
        if (total <= 0 || pageSize <= 0) {
            return 0;
        }
        int pages = (total + pageSize - 1) / pageSize;
        return Math.min(Math.max(0, page), pages - 1);
    }

    /** Record the list a screen is paging, so the footer can tell whether a next page exists. */
    private void noteList(MenuHolder holder, int total, int pageSize) {
        holder.listTotal = total;
        holder.listPageSize = pageSize;
    }

    private void backBar(Inventory inv, String backAction) {
        inv.setItem(inv.getSize() - 1, item(Material.BARRIER, "&cBack", null, backAction));
    }

    private <T> List<T> pageSlice(List<T> all, MenuHolder holder) {
        // 1.3.10 (audit S1): the page itself clamps to the list, so
        // paging forward can never land on a blank page — the same
        // discipline the windowed screens (windowRange) already had.
        holder.page = clampPage(holder.page, all.size(), PAGE_SIZE);
        noteList(holder, all.size(), PAGE_SIZE);
        int from = Math.min(holder.page * PAGE_SIZE, all.size());
        int to = Math.min(from + PAGE_SIZE, all.size());
        return all.subList(from, to);
    }

    private void result(Player player, String error, MenuHolder backTo) {
        if (error != null) {
            manager().msg(player, "&c" + error);
        }
        open(player, backTo);
    }

    /** Open (or re-open) the screen described by the holder. */
    public void open(Player player, MenuHolder holder) {
        switch (holder.screen) {
            case "hub" -> screenHub(player, holder);
            case "info" -> screenInfo(player, holder);
            case "members" -> screenMembers(player, holder);
            case "member" -> screenMember(player, holder);
            case "players" -> screenPlayers(player, holder);
            case "treasury" -> screenTreasury(player, holder);
            case "land" -> screenLand(player, holder);
            case "claims" -> screenClaims(player, holder);
            case "industry" -> screenIndustry(player, holder);
            case "governance" -> screenGovernance(player, holder);
            case "candidates" -> screenCandidates(player, holder);
            case "contracts" -> screenContracts(player, holder);
            case "contract" -> screenContract(player, holder);
            case "post" -> screenPost(player, holder);
            case "picker" -> screenPicker(player, holder);
            case "espionage" -> screenEspionage(player, holder);
            case "rival" -> screenRival(player, holder);
            case "state-target" -> screenStateTarget(player, holder);
            case "view" -> screenView(player, holder);
            case "bank" -> screenBank(player, holder);
            case "bank-apps" -> screenBankApps(player, holder);
            case "bank-book" -> screenBankBook(player, holder);
            case "bank-ledger" -> screenBankLedger(player, holder);
            case "market" -> screenMarket(player, holder);
            case "market-portfolio" -> screenMarketPortfolio(player, holder);
            case "market-company" -> screenMarketCompany(player, holder);
            case "borrower" -> screenBorrower(player, holder);
            case "bank-apply" -> screenBankApply(player, holder);
            case "bank-loan" -> screenBankLoan(player, holder);
            case "bank-credit" -> screenBankCredit(player, holder);
            case "confirm" -> screenConfirm(player, holder);
            case "charter" -> screenCharter(player, holder);
            case "charter-history" -> screenCharterHistory(player, holder);
            default -> screenHub(player, holder);
        }
    }

    public void openHub(Player player) {
        open(player, new MenuHolder("hub"));
    }

    private MenuHolder holder(String screen, Company co) {
        MenuHolder h = new MenuHolder(screen);
        if (co != null) {
            h.companyId = co.id();
        }
        return h;
    }

    private Company own(Player player) {
        return manager().companyOf(player.getUniqueId());
    }

    private Company subject(MenuHolder holder, Player player) {
        if (holder.companyId != null) {
            Company co = manager().byId(holder.companyId);
            if (co != null) {
                return co;
            }
        }
        return own(player);
    }

    /**
     * Pin 18 (20.13): the GUI leg resolves a typed company name
     * through CompanyManager.nameMatches - the text leg's helper -
     * so an ambiguous bare name refuses HERE exactly as in chat.
     * The refusal (both matches, with collision tags and short
     * UUIDs) is messaged from here; the raw match list goes back to
     * the caller (0 = unknown, whose not-found wording is the
     * caller's own; 1 = the company; 2+ = ambiguous, already told).
     */
    private List<Company> typedCompanyMatches(Player player, String name) {
        List<Company> matches = manager().nameMatches(name);
        if (com.argutus.companies.logic.CrossServerMath.nameResolution(matches.size()) == 2) {
            manager().msg(player, "&c\"" + name + "\" is ambiguous - it matches more than one company:");
            for (Company m : matches) {
                manager().msg(player, "&c  " + manager().displayNameOf(m)
                        + " (" + m.id().toString().substring(0, 8) + ")");
            }
            manager().msg(player, "&cUse the [Hybrid]/[Vanilla] tag or the short UUID to pick one.");
        }
        return matches;
    }

    // ---------- stock market screens (SPEC 19.12) ----------

    private void screenMarket(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&e📈 Stock market", 54);
        List<Company> listed = market().listedCompanies();
        int slot = 0;
        for (Company co : pageSlice(listed, holder)) {
            MarketListing l = market().listing(co);
            double chg = l.prevPrice() > 0 ? (l.lastPrice() - l.prevPrice()) / l.prevPrice() * 100.0 : 0;
            int mine = l.sharesOf(new MarketMath.Holder(MarketMath.HolderType.PLAYER, player.getUniqueId()).key());
            inv.setItem(slot++, item(Material.SUNFLOWER, "&f" + manager().displayNameOf(co),
                    List.of(CompanyManager.money(l.lastPrice()) + "/share (" + String.format("%+.1f", chg) + "% at the close)",
                            l.outstanding() + " shares out · " + l.poolShares() + " in the pool · escrowed " + l.escrowedShares(),
                            "Treasury " + CompanyManager.money(co.treasury()),
                            mine > 0 ? "You hold " + mine + " shares" : "You hold none",
                            "Click to open the trading page"), "mk-open:" + co.id()));
        }
        if (listed.isEmpty()) {
            inv.setItem(4, item(Material.PAPER, "&fNo companies are listed yet",
                    List.of("A CEO lists their company from its page in this hub,",
                            "or with /company market listcompany."), null));
        }
        Company ownCo = own(player);
        if (ownCo != null) {
            inv.setItem(48, item(Material.NAME_TAG, "&eMy company: " + manager().displayNameOf(ownCo),
                    List.of("Open its market page (listing desk for the CEO)"), "mk-open:" + ownCo.id()));
        }
        inv.setItem(50, item(Material.CHEST, "&eMy portfolio", List.of("Holdings for the selected actor"), "open:market-portfolio"));
        // SPEC 32 tiles: realm index fund + wave B readout, the GUI
        // twin of /company market index.
        inv.setItem(45, item(Material.GOLD_BLOCK, "&eBuy index units",
                List.of(market().indexLine(), "Cap-weighted over listed companies; the fund holds actual shares"), "mk-indexbuy"));
        inv.setItem(46, item(Material.IRON_BLOCK, "&eRedeem index units",
                List.of(market().indexPositionLine(marketHolder(player, holder))), "mk-indexsell"));
        inv.setItem(47, item(Material.PAPER, "&eMarket wave B",
                List.of(market().marketWaveBLine(),
                        "Text: /company market short|cover|margin|bond|index"), null));
        // SPEC 33 tiles: commodity futures + wave C readout, the
        // GUI twin of /company market future|option|proxy|bank.
        inv.setItem(51, item(Material.WHEAT, "&eCommodity futures",
                List.of(market().futuresLine(),
                        market().futurePositionLine(marketHolder(player, holder)),
                        "Text: /company market future long|short <wheat|iron|gold> <contracts>"), "mk-future"));
        inv.setItem(52, item(Material.PAPER, "&eMarket wave C",
                List.of(market().futuresLine(),
                        "Options/proxy/bank-run desks live on each company page",
                        "Text: /company market option|future|proxy|bank"), null));
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenMarketPortfolio(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&e📈 Portfolio", 54);
        MarketMath.Holder mh = marketHolder(player, holder);
        // 1.3.13 (quality pass): one cfg() snapshot per render. cfg()
        // rebuilds the ~20-field record from config on every call; the
        // row loop below used to rebuild it TWICE PER HOLDING (control
        // + board-seat checks). Config cannot change mid-render.
        MarketMath.Config cfg = market().cfg();
        String mode = holder.purpose == null ? "self" : holder.purpose;
        inv.setItem(4, item(Material.PAPER, "&fActing as: " + market().holderName(mh),
                List.of("Mode: " + mode + " - the button below cycles self / company / faction"), null));
        // Full-audit V-09: holdings page at PORTFOLIO_PAGE (slots
        // 9-44) on the shared window — past the 36th holding the old
        // render silently dropped the rest while the total below
        // still summed them. The total still sums EVERY holding;
        // the footer arrows now reach them all, like text portfolio.
        List<Company> held = new ArrayList<>();
        double total = 0;
        for (Company co : market().listedCompanies()) {
            MarketListing l = market().listing(co);
            int shares = l.sharesOf(mh.key());
            if (shares <= 0) {
                continue;
            }
            held.add(co);
            total += shares * l.lastPrice();
        }
        boolean any = !held.isEmpty();
        int[] win = windowRange(held.size(), PORTFOLIO_PAGE, holder.page);
        holder.page = win[2];
        int slot = 9;
        for (int i = win[0]; i < win[1]; i++) {
            Company co = held.get(i);
            MarketListing l = market().listing(co);
            int shares = l.sharesOf(mh.key());
            double value = shares * l.lastPrice();
            String controlNote = MarketMath.isControl(shares, l.outstanding(), cfg) ? " · &cCONTROL stake"
                    : MarketMath.isBoardSeat(shares, l.outstanding(), cfg) ? " · board-seat stake" : "";
            inv.setItem(slot++, item(Material.SUNFLOWER, "&f" + manager().displayNameOf(co),
                    List.of(shares + " shares · worth " + CompanyManager.money(value) + controlNote,
                            "Click to open the trading page"), "mk-open:" + co.id()));
        }
        if (!any) {
            inv.setItem(22, item(Material.PAPER, "&fNo holdings", List.of("Buy shares from the listings page."), null));
        } else {
            inv.setItem(5, item(Material.GOLD_INGOT, "&eTotal value " + CompanyManager.money(total), null, null));
        }
        inv.setItem(48, item(Material.COMPASS, "&eActor: " + mode, List.of("Cycle self / company / faction"), "mk-mode"));
        noteList(holder, held.size(), PORTFOLIO_PAGE);
        footer(holder, inv, "open:market");
        player.openInventory(inv);
    }

    private void screenMarketCompany(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&e📈 " + (co == null ? "Company" : manager().displayNameOf(co)), 54);
        // Tail fix (1.3.11, re-audit NEW-1): this page pages nothing —
        // note an empty list so the footer draws no dead Next arrow.
        noteList(holder, 0, PAGE_SIZE);
        if (co == null) {
            footer(holder, inv, "open:market");
            player.openInventory(inv);
            return;
        }
        MarketListing l = market().listing(co);
        MarketMath.Holder mh = marketHolder(player, holder);
        // 1.3.13 (quality pass): one cfg() snapshot per render (see
        // screenMarketPortfolio) — this page used to rebuild it per use.
        MarketMath.Config cfg = market().cfg();
        String mode = holder.purpose == null ? "self" : holder.purpose;
        boolean listed = l != null && l.listed();
        List<String> head = new ArrayList<>();
        if (listed) {
            double chg = l.prevPrice() > 0 ? (l.lastPrice() - l.prevPrice()) / l.prevPrice() * 100.0 : 0;
            double avgE = MarketMath.average(l.earningsRing());
            head.add("Price " + CompanyManager.money(l.lastPrice()) + "/share (" + String.format("%+.1f", chg) + "% at the close)");
            head.add("Outstanding " + l.outstanding() + " of " + l.authorized() + " · escrowed (pledges) " + l.escrowedShares());
            // Full-audit V-08: window-avg treasury and the Majority
            // holder line — text market info prints both for the same
            // company; the GUI page now reads the same field set.
            double avgT = l.treasuryCloses().isEmpty() ? co.treasury() : MarketMath.average(l.treasuryCloses());
            head.add("Treasury " + CompanyManager.money(co.treasury()) + " · window-avg treasury "
                    + CompanyManager.money(avgT) + " · avg daily earnings " + CompanyManager.money(avgE));
            head.add("Debt " + CompanyManager.money(market().debtOf(co)) + " · dividend payout ratio " + l.payoutRatio());
            head.add("Controller: " + market().holderName(MarketMath.Holder.parse(market().controllerKey(co))));
            String majority = MarketMath.majorityHolder(l.holdings());
            if (majority != null) {
                MarketMath.Holder mhMaj = MarketMath.Holder.parse(majority);
                head.add("Majority holder: " + (mhMaj == null ? majority : market().holderName(mhMaj))
                        + " (" + l.sharesOf(majority) + " shares)");
            }
            String citizens = market().citizenStakeLine(l);
            if (citizens != null) {
                head.add(citizens + " (via ArgutusNPCs)");
            }
            // SPEC 31: company/NPC-company holders named beside the
            // citizen stake, exactly as text market info prints them.
            String companies = market().companyHoldersLine(l);
            if (companies != null) {
                head.add(companies);
            }
            int mine = l.sharesOf(mh.key());
            head.add("As " + market().holderName(mh) + " you hold " + mine + " shares"
                    + (MarketMath.isControl(mine, l.outstanding(), cfg) ? " (CONTROL)" : ""));
        } else {
            head.add("Not listed on the stock market.");
            head.add("Treasury " + CompanyManager.money(co.treasury()));
        }
        inv.setItem(4, item(Material.PAPER, "&f" + manager().displayNameOf(co), head, null));
        if (listed) {
            inv.setItem(20, item(Material.EMERALD, "&aBuy shares",
                    List.of("New shares issue into the treasury at the close price + spread"), "mk-buy"));
            inv.setItem(22, item(Material.REDSTONE, "&cSell shares",
                    List.of("The treasury redeems at the close price - spread"), "mk-sell"));
            inv.setItem(24, item(Material.COMPASS, "&eActor: " + mode,
                    List.of("Trading as " + market().holderName(mh), "Click to cycle self / company / faction"), "mk-mode"));
            inv.setItem(29, item(Material.OAK_SIGN, "&eClaim a board seat",
                    List.of("Needs a " + cfg.boardSeatPercent() + "% stake held by the actor"), "mk-board"));
            inv.setItem(31, item(Material.NETHERITE_SWORD, "&cExercise control (takeover)",
                    List.of("Needs >50% held through a full close; installs your CEO",
                            "Runs through the board pushout machinery (SPEC 19.8)"), "mk-control"));
            inv.setItem(33, item(Material.CHEST, "&ePortfolio", null, "open:market-portfolio"));
            // SPEC 31 tile: earnings report + market maker + sentiment,
            // the GUI twin of /company market earnings.
            inv.setItem(35, item(Material.BOOK, "&eEarnings & market maker",
                    List.of(market().earningsReportLine(co.id()),
                            market().marketMakerLine(co.id()),
                            "Text: /company market earnings " + manager().displayNameOf(co)), null));
            // SPEC 32 tiles: shorts/margin + bonds, GUI twins of
            // /company market short|cover|margin|bond.
            inv.setItem(36, item(Material.ARROW, "&cShort shares",
                    List.of("Borrow and sell; proceeds + margin held in escrow",
                            "Daily borrow fee; below maintenance at a close = liquidation"), "mk-short"));
            inv.setItem(37, item(Material.SHIELD, "&aCover short",
                    List.of(market().marginLine(mh, co)), "mk-cover"));
            inv.setItem(38, item(Material.PAPER, "&eBuy bonds",
                    List.of(market().bondLine(co.id()).equals("none")
                                    ? "No live issue - buying auto-issues at the credit-priced coupon"
                                    : market().bondLine(co.id()),
                            "Proceeds go to the issuer treasury"), "mk-bondbuy"));
            inv.setItem(39, item(Material.ENDER_EYE, "&eShorts, margin & bonds",
                    List.of(market().shortInterestLine(co),
                            market().marginLine(mh, co),
                            market().bondOffersLine(co.id()),
                            "Text: /company market margin|bond " + manager().displayNameOf(co)), null));
            // SPEC 33 tiles: options, proxy fight, bank run - GUI
            // twins of /company market option|proxy|bank.
            inv.setItem(45, item(Material.LIME_DYE, "&aBuy call options",
                    List.of(market().optionQuoteLine(co, true, 1)), "mk-optcall"));
            inv.setItem(46, item(Material.RED_DYE, "&cBuy put options",
                    List.of(market().optionQuoteLine(co, false, 1)), "mk-optput"));
            inv.setItem(47, item(Material.FEATHER, "&eWrite options",
                    List.of("Post escrow, earn the premium at sale",
                            market().optionLine(mh, co)), "mk-optwrite"));
            inv.setItem(48, item(Material.NETHERITE_SWORD, "&eProxy fight",
                    List.of(market().proxyLine(co.id()),
                            "Vote, start, white-knight, pill or buyback"), "mk-proxy"));
            inv.setItem(50, item(Material.ENDER_EYE, "&eOptions, proxy & bank",
                    List.of(market().optionLine(mh, co),
                            market().proxyLine(co.id()),
                            market().bankRunLine(co.id())), null));
            inv.setItem(51, item(Material.BELL, "&cPanic withdrawal",
                    List.of(market().bankRunLine(co.id()),
                            "Withdraw all your deposits; queued where frozen"), "mk-bankpanic"));
            inv.setItem(52, item(Material.GOLD_BLOCK, "&eBail out this bank",
                    List.of("Faction leadership: faction treasury covers the shortfall",
                            market().bankRunLine(co.id())), "mk-bankbailout"));
        } else {
            // Bonds do not need a listing: an unlisted issuer's page
            // still carries the bond desk.
            inv.setItem(20, item(Material.PAPER, "&eBuy bonds",
                    List.of(market().bondLine(co.id()).equals("none")
                                    ? "No live issue - buying auto-issues at the credit-priced coupon"
                                    : market().bondLine(co.id())), "mk-bondbuy"));
            inv.setItem(22, item(Material.ENDER_EYE, "&eBonds",
                    List.of(market().bondOffersLine(co.id()),
                            "Text: /company market bond info " + manager().displayNameOf(co)), null));
            // SPEC 33: bank-run desk does not need a listing either.
            inv.setItem(24, item(Material.BELL, "&cPanic withdrawal",
                    List.of(market().bankRunLine(co.id()),
                            "Withdraw all your deposits; queued where frozen"), "mk-bankpanic"));
            inv.setItem(26, item(Material.GOLD_BLOCK, "&eBail out this bank",
                    List.of("Faction leadership: faction treasury covers the shortfall",
                            market().bankRunLine(co.id())), "mk-bankbailout"));
            inv.setItem(28, item(Material.ENDER_EYE, "&eBank confidence",
                    List.of(market().bankRunLine(co.id()),
                            "Text: /company market bank info " + manager().displayNameOf(co)), null));
        }
        Company ownCo = own(player);
        if (ownCo != null && ownCo.id().equals(co.id()) && co.roleOf(player.getUniqueId()) == Role.CEO) {
            inv.setItem(44, item(Material.WRITABLE_BOOK, "&eIssue bonds",
                    List.of("New issue at the credit-priced coupon (CEO)",
                            "Custom terms: /company market bond issue <face> <coupon%> <term>"), "mk-bondissue"));
            if (!listed) {
                inv.setItem(40, item(Material.WRITABLE_BOOK, "&aList this company",
                        List.of("Founder allocation + pledge conversion (SPEC 19.3)"), "mk-list"));
            } else {
                MarketMath.SqueezeQuote sq = market().squeezeQuote(co);
                List<String> delistLore = sq != null && sq.minorityShares() > 0
                        ? List.of("Squeeze-out: force-buy " + sq.minorityShares() + " minority shares",
                                "Costs YOU " + CompanyManager.money(sq.totalCost()) + " personally at the close price",
                                "Escrowed pledge shares are unaffected")
                        : List.of("You hold every non-escrowed share",
                                "Escrowed pledge shares are unaffected");
                inv.setItem(40, item(Material.BARRIER, "&cDelist this company", delistLore, "mk-delist"));
                inv.setItem(42, item(Material.GOLD_NUGGET, "&eDividend policy",
                        List.of("Payout ratio now " + l.payoutRatio() + " of measured average daily profit"), "mk-dividend"));
            }
        }
        footer(holder, inv, "open:market");
        player.openInventory(inv);
    }

    // ---------- confirmation ----------

    private void confirm(Player player, String title, List<String> lines, Runnable action, MenuHolder backTo) {
        pendingConfirms.put(player.getUniqueId(), action);
        MenuHolder h = new MenuHolder("confirm");
        h.companyId = backTo.companyId;
        h.purpose = title;
        player.setMetadata("argutus-confirm-lines", new org.bukkit.metadata.FixedMetadataValue(plugin, lines));
        player.setMetadata("argutus-confirm-back", new org.bukkit.metadata.FixedMetadataValue(plugin, backTo.screen));
        // Tail fix (1.3.11, re-audit S2/NEW-2): the exact back holder
        // rides along, so a confirm exit can land on the caller's own
        // holder — a parent with its list page intact — instead of
        // only a fresh copy of the named screen. Call sites that pass
        // a fresh holder see no change: that object IS the fresh copy.
        player.setMetadata("argutus-confirm-back-holder", new org.bukkit.metadata.FixedMetadataValue(plugin, backTo));
        open(player, h);
    }

    /** The holder a confirm exit reopens: the exact back holder the confirm was armed with, when one was stored. */
    private MenuHolder confirmReturn(Player player, MenuHolder confirmHolder) {
        if (player.hasMetadata("argutus-confirm-back-holder")) {
            Object v = player.getMetadata("argutus-confirm-back-holder").get(0).value();
            if (v instanceof MenuHolder backHolder) {
                return backHolder;
            }
        }
        String back = player.hasMetadata("argutus-confirm-back")
                ? player.getMetadata("argutus-confirm-back").get(0).asString() : "hub";
        return holder(back, subject(confirmHolder, player));
    }

    private void screenConfirm(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&cConfirm: " + holder.purpose, 27);
        @SuppressWarnings("unchecked")
        List<String> lines = player.hasMetadata("argutus-confirm-lines")
                ? (List<String>) player.getMetadata("argutus-confirm-lines").get(0).value() : List.of();
        inv.setItem(4, item(Material.PAPER, "&f" + holder.purpose, lines, null));
        inv.setItem(11, item(Material.GREEN_WOOL, "&aCONFIRM", List.of("This cannot be undone lightly."), "confirm-yes"));
        inv.setItem(15, item(Material.RED_WOOL, "&cCancel", null, "confirm-no"));
        player.openInventory(inv);
    }

    // ---------- click routing ----------

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() != event.getInventory()) {
            return;
        }
        String action = actionOf(event.getCurrentItem());
        if (action == null) {
            return;
        }
        dispatch(player, holder, action, event.getClick());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof MenuHolder) {
            event.setCancelled(true);
        }
    }

    private void dispatch(Player player, MenuHolder holder, String action, ClickType click) {
        String[] parts = action.split(":", 2);
        String cmd = parts[0];
        String arg = parts.length > 1 ? parts[1] : "";
        switch (cmd) {
            case "open" -> {
                // 1.3.10 (audit S5/S6/S2): when the named screen is
                // the one this screen was opened FROM, Back returns
                // to that exact holder — its list page and subject
                // intact — instead of a fresh page-0 copy. Otherwise
                // the new screen remembers its opener as its parent.
                if (arg.startsWith("picker-")) {
                    String purpose = arg.substring("picker-".length());
                    if (holder.parent != null && "picker".equals(holder.parent.screen)
                            && purpose.equals(holder.parent.purpose)) {
                        open(player, holder.parent);
                    } else {
                        MenuHolder h = new MenuHolder("picker");
                        h.purpose = purpose;
                        h.parent = holder;
                        open(player, h);
                    }
                } else if (holder.parent != null && arg.equals(holder.parent.screen)) {
                    open(player, holder.parent);
                } else {
                    MenuHolder h = holder(arg, subject(holder, player));
                    h.parent = holder;
                    open(player, h);
                }
            }
            case "page" -> {
                holder.page += "next".equals(arg) ? 1 : -1;
                if (holder.page < 0) {
                    holder.page = 0;
                }
                open(player, holder);
            }
            case "page2" -> {
                holder.subPage += "next".equals(arg) ? 1 : -1;
                if (holder.subPage < 0) {
                    holder.subPage = 0;
                }
                open(player, holder);
            }
            case "confirm-yes" -> {
                Runnable run = pendingConfirms.remove(player.getUniqueId());
                if (run != null) {
                    run.run();
                }
                open(player, confirmReturn(player, holder));
            }
            case "confirm-no" -> {
                pendingConfirms.remove(player.getUniqueId());
                open(player, confirmReturn(player, holder));
            }
            default -> dispatchAction(player, holder, cmd, arg, click);
        }
    }

    // ---------- 1.3.5 parity seams (pure decisions the screens render; unit-pinned) ----------

    /**
     * Bank application click modes (SPEC 18.12 parity): the bank screen
     * promises "Approve / counter / decline" and the text leg has all
     * three verbs, so the application item carries all three too —
     * click approves, right/middle-click counters, shift-click declines.
     */
    static String bankAppClick(boolean sneaking, ClickType click) {
        if (sneaking) {
            return "decline";
        }
        if (click == ClickType.RIGHT || click == ClickType.MIDDLE) {
            return "counter";
        }
        return "approve";
    }

    /**
     * Whose pending applications the borrower screen shows: the player
     * themself, their company, or their FACTION. Mirrors the signer set
     * BankManager.authorizeBorrower accepts — a faction borrower id
     * matches neither the player's UUID nor their company id, so before
     * this fix a faction application could never render its confirm
     * button even though the wizard offers faction borrowing.
     */
    public static boolean borrowerAppVisible(Loan.PartyType borrowerType, UUID borrowerId,
                                      UUID playerId, UUID companyId, UUID factionId) {
        if (borrowerId.equals(playerId)) {
            return true;
        }
        if (companyId != null && borrowerId.equals(companyId)) {
            return true;
        }
        return borrowerType == Loan.PartyType.FACTION && factionId != null && borrowerId.equals(factionId);
    }

    /**
     * Whether the borrower screen offers the R12 capital-waiver act
     * beside an application's confirm button: a faction application
     * pledging its capital claim that has not yet recorded the waiver.
     */
    public static boolean capitalWaiverOffered(LoanApplication a) {
        return a.borrowerType() == Loan.PartyType.FACTION
                && a.collateralType() == Loan.CollateralType.CLAIM
                && a.collateralRef() != null && a.collateralRef().startsWith("capital:")
                && !a.capitalWaiver();
    }

    /** Buttons the borrower screen's pending-confirmation row owns: slots 27-44. */
    static final int CONFIRM_ROW_BUTTONS = 18;

    /**
     * The [from, to, page] window of pending applications one
     * confirm-row page shows (pre-deploy NEW-2): applications stay
     * whole — a confirm and its capital-waiver button never split
     * across pages — filling the row's 18 buttons greedily in order.
     * A page past the end clamps to the last page.
     */
    static int[] confirmRowRange(List<Integer> buttonCounts, int page) {
        int n = buttonCounts.size();
        if (n == 0) {
            return new int[]{0, 0, 0};
        }
        List<Integer> starts = new ArrayList<>();
        int i = 0;
        while (i < n) {
            starts.add(i);
            int used = 0;
            while (i < n && used + buttonCounts.get(i) <= CONFIRM_ROW_BUTTONS) {
                used += buttonCounts.get(i);
                i++;
            }
            if (used == 0) {
                i++; // a single oversized entry still gets its own page
            }
        }
        int p = Math.min(Math.max(0, page), starts.size() - 1);
        int from = starts.get(p);
        int to = p + 1 < starts.size() ? starts.get(p + 1) : n;
        return new int[]{from, to, p};
    }

    /** Loan slots the borrower screen's loan list owns: 0-26 (the
     *  pending-confirmation row owns 27-44, the fixed buttons 45-47). */
    static final int BORROWER_LOAN_PAGE = 27;

    /** Holding slots the portfolio screen owns: 9-44. */
    static final int PORTFOLIO_PAGE = 36;

    /**
     * The [from, to, page] window of a flat list paged at pageSize
     * (full-audit fix wave, 1.3.8): a page past the end clamps to the
     * last page, so a list rendered into a bounded slot region can
     * never write past its region or silently drop its tail — the
     * borrower screen's loans (V-05, paged at BORROWER_LOAN_PAGE so
     * the confirmation row never overwrites them) and the portfolio
     * (V-09, paged at PORTFOLIO_PAGE) both page on this window.
     */
    static int[] windowRange(int total, int pageSize, int page) {
        if (total <= 0 || pageSize <= 0) {
            return new int[]{0, 0, 0};
        }
        int pages = (total + pageSize - 1) / pageSize;
        int p = Math.min(Math.max(0, page), pages - 1);
        int from = p * pageSize;
        return new int[]{from, Math.min(from + pageSize, total), p};
    }

    /**
     * Whether the member screen renders Fire (full-audit V-02): the
     * render mirrors CompanyManager.fire's rule exactly — a BOARD+
     * viewer, a non-CEO member target, never oneself, and a board
     * target only for the CEO ("Only the CEO can fire a board
     * member."). The manager gate still fires at execution on both
     * legs; the button simply stops offering an act it cannot do.
     */
    static boolean fireOffered(Role viewer, Role target, boolean self) {
        return viewer != null && viewer.atLeast(Role.BOARD)
                && target != null && target != Role.CEO && !self
                && (target != Role.BOARD || viewer == Role.CEO);
    }

    /**
     * Prompt amount acceptance: money-moving prompts stay positive-only;
     * the wage prompt alone accepts 0, because 0 disables payday (the
     * rule the text leg and the treasury lore already state).
     */
    static boolean amountAccepted(double value, boolean allowZero) {
        return allowZero ? value >= 0 : value > 0;
    }

    /**
     * Execution gates (re-audit N-01/N-02, pre-deploy NEW-1): the role
     * rule each text case enforces at execution, consulted by the GUI
     * handlers at the act itself (at dispatch and again inside the
     * callback, where the mutation happens), not only where the
     * buttons render. Wage and dividend policy have no manager method
     * — both legs set the field directly — so their predicates live
     * here: wage is CEO/board ("Only the CEO and board set wages."),
     * dividend is CEO alone ("Only the CEO sets the dividend
     * policy."). Disband's gate lives in the manager
     * (CompanyManager.disbandByCeo, CEO alone, "Only the CEO can
     * disband the company."); disbandAllowed mirrors it for the
     * dispatch-time check, and the confirm callback runs the manager
     * gate itself.
     */
    static boolean wageAllowed(Role role) {
        return role != null && role.atLeast(Role.BOARD);
    }

    static boolean dividendAllowed(Role role) {
        return role == Role.CEO;
    }

    static boolean disbandAllowed(Role role) {
        return role == Role.CEO;
    }

    /**
     * Picker membership rule: the browse picker is the text company
     * list's twin and shows EVERY company, your own included; the
     * state / spy / mole pickers exclude your own company (you cannot
     * act on, spy on, or secretly serve yourself).
     */
    static boolean pickerIncludesOwn(String purpose) {
        return purpose == null || "browse".equals(purpose);
    }

    /** Banks shown per loan-apply picker page (slots 9-26 of the wizard screen). */
    static final int BANK_PICKER_PAGE = 18;

    static <T> List<T> bankPickerSlice(List<T> all, int page) {
        // 1.3.10 (audit S1): clamp like every other list — paging the
        // bank picker forward can no longer land on a blank page.
        int p = clampPage(page, all.size(), BANK_PICKER_PAGE);
        int from = Math.min(p * BANK_PICKER_PAGE, all.size());
        int to = Math.min(from + BANK_PICKER_PAGE, all.size());
        return all.subList(from, to);
    }

    /**
     * The caller's real faction rank label (FactionsHook levels:
     * 3 leader, 2 officer, 1 member, 0 recruit, -1 not a member) —
     * the state screen prints this, never a blanket "Officer+".
     */
    static String factionRankLabel(int rankLevel) {
        return switch (rankLevel) {
            case 3 -> "Leader";
            case 2 -> "Officer+";
            case 1 -> "Member";
            case 0 -> "Recruit";
            default -> "Not a member";
        };
    }

    // ---------- 1.3.10 GUI-flow seams (pure decisions the screens render; unit-pinned) ----------

    /**
     * The borrower screen's fixed chrome (audit L4): the loan list
     * pages at BORROWER_LOAN_PAGE (slots 0-26), the pending-
     * confirmation row owns 27-44 with its own pager arrows at
     * 48/52 — so the screen's fixed buttons live at 45/46/47, its
     * Back at 49, and the LOAN pager's arrows at 50/53. The old
     * layout ran the shared footer last, whose Previous arrow wrote
     * into slot size-9 = 45 and silently replaced Apply whenever
     * the borrower paged their loans forward. No two entries here
     * may ever share a slot (pinned).
     */
    static Map<String, Integer> borrowerSlots() {
        Map<String, Integer> slots = new LinkedHashMap<>();
        slots.put("apply", 45);
        slots.put("deposit", 46);
        slots.put("credit", 47);
        slots.put("confirmPrev", 48);
        slots.put("back", 49);
        slots.put("loansPrev", 50);
        slots.put("confirmNext", 52);
        slots.put("loansNext", 53);
        return slots;
    }

    /**
     * Contract-detail render gates (audit S3): Confirm completion
     * and Cancel render ONLY for the contract's poster — the same
     * test CompanyManager.isContractPoster enforces at execution —
     * and Cancel only while the contract is still cancellable
     * (OPEN or ACCEPTED). Everyone else reads the detail without
     * live buttons that only refuse after a confirm dialog.
     */
    static boolean contractConfirmOffered(Contract.State state, boolean completionRequested, boolean poster) {
        return poster && state == Contract.State.ACCEPTED && completionRequested;
    }

    static boolean contractCancelOffered(Contract.State state, boolean poster) {
        return poster && (state == Contract.State.OPEN || state == Contract.State.ACCEPTED);
    }

    /** Industry render gate (audit S8): CompanyManager.setIndustry is CEO-only; the items offer the act only to the CEO. */
    static boolean industryActionOffered(Role role) {
        return role == Role.CEO;
    }

    /**
     * Bank-officer render gate (audit S8): BankManager's deposit
     * rate is set by the bank's CEO/board (bankOfficer), so the
     * bank screen offers Set deposit rate only to them. NAMED
     * CHOICE: the credit lookup and the citizen-microloan toggle
     * stay offered to every bank member — both legs let every
     * member use them today (the manager and the text command
     * carry no role gate), so hiding them in the GUI alone would
     * break leg parity instead of fixing a refusal.
     */
    static boolean bankOfficerActionsOffered(Role role) {
        return role != null && role.atLeast(Role.BOARD);
    }

    /** Contract-wizard readiness (audit S9): a reward, plus cargo for a delivery. */
    static boolean postReady(ContractWizard w) {
        return w.reward > 0 && (w.kind != Contract.Kind.DELIVERY || (w.item != null && w.amount > 0));
    }

    /** What the contract wizard still lacks, in the order the screen lists it (audit S9). */
    static List<String> postMissing(ContractWizard w) {
        List<String> missing = new ArrayList<>();
        if (w.reward <= 0) {
            missing.add("set a reward");
        }
        if (w.kind == Contract.Kind.DELIVERY && (w.item == null || w.amount <= 0)) {
            missing.add("set the cargo (item and amount)");
        }
        return missing;
    }

    /** Whether the wizard's "Paying as" cycle may land on a poster type for this player (audit S9). */
    static boolean posterTypeAvailable(Contract.PosterType type, boolean hasCompany, boolean hasFaction) {
        return switch (type) {
            case PLAYER -> true;
            case COMPANY -> hasCompany;
            case FACTION -> hasFaction;
        };
    }

    /** The next AVAILABLE poster type in the cycle — unavailable types are skipped, never landed on (audit S9). */
    static Contract.PosterType nextPosterType(Contract.PosterType current, boolean hasCompany, boolean hasFaction) {
        Contract.PosterType next = current;
        for (int i = 0; i < 3; i++) {
            next = switch (next) {
                case PLAYER -> Contract.PosterType.COMPANY;
                case COMPANY -> Contract.PosterType.FACTION;
                case FACTION -> Contract.PosterType.PLAYER;
            };
            if (posterTypeAvailable(next, hasCompany, hasFaction)) {
                return next;
            }
        }
        return Contract.PosterType.PLAYER;
    }

    /**
     * Market nominee picker purpose (audit S7): the control /
     * board-seat flows pick their nominee in the heads picker like
     * invite and buyout-appointee do, carrying the wizard's actor
     * mode through the picker in the purpose string
     * ("mk-control:company"). Parsed back by marketNominee.
     */
    static String marketNomineePurpose(boolean control, String mode) {
        return (control ? "mk-control:" : "mk-board:") + (mode == null ? "self" : mode);
    }

    /** Parse a market-nominee purpose into {kind, mode}; null for any other purpose. */
    static String[] marketNominee(String purpose) {
        if (purpose == null) {
            return null;
        }
        if (purpose.startsWith("mk-control:")) {
            return new String[]{"control", purpose.substring("mk-control:".length())};
        }
        if (purpose.startsWith("mk-board:")) {
            return new String[]{"board", purpose.substring("mk-board:".length())};
        }
        return null;
    }

    // ---------- hub & info ----------

    /**
     * The hub's clickable buttons as data: action id -> slot, per branch
     * (SPEC 13A/16 parity — every public board the text commands offer
     * must be reachable from BOTH hub branches; no company is required
     * to work the contracts board, browse companies, bank, or invest).
     * screenHub places its items at exactly these slots, and the layout
     * lives here as data so the parity rule is testable without a
     * server. Conditional buttons appear only under their flag: the
     * invite under hasInvite, Leave under a non-CEO member.
     */
    static Map<String, Integer> hubSlots(boolean member, boolean hasInvite, boolean ceo) {
        Map<String, Integer> slots = new LinkedHashMap<>();
        if (!member) {
            slots.put("create", 20);
            if (hasInvite) {
                slots.put("accept-invite", 22);
            }
            slots.put("open:contracts", 23);
            slots.put("open:picker-browse", 24);
            slots.put("openbank", 26);
            slots.put("openmarket", 28);
            // 1.3.10 (audit L3): state actions ride the guest branch
            // too, at the SAME slot as the member branch — the flow
            // resolves the actor's FACTION, never their company, so
            // a company-less faction leader (the player who grants
            // tenancy, charters and guarantees) gets the door.
            slots.put("open:picker-state", 31);
        } else {
            slots.put("open:info", 4);
            slots.put("open:members", 19);
            slots.put("open:treasury", 20);
            slots.put("open:land", 21);
            slots.put("open:industry", 22);
            slots.put("open:contracts", 23);
            slots.put("open:governance", 24);
            slots.put("open:espionage", 25);
            slots.put("openmarket", 26);
            // SPEC 27: company towns ride the member hub; only the
            // CEO's tile is enabled (others explain CEO-only).
            slots.put("company-towns", 27);
            slots.put("storage", 28);
            slots.put("sell", 29);
            slots.put("home", 30);
            slots.put("open:picker-state", 31);
            slots.put("open:picker-browse", 32);
            if (!ceo) {
                slots.put("leave", 33);
            }
            slots.put("openbank", 34);
            // SPEC 28: sovereign charter rides the member hub next
            // to company towns; only the CEO's tile is enabled.
            slots.put("charter-faction", 35);
            // SPEC 30: charter rent/renewal/tax-farm terms for members.
            slots.put("charter-history", 36);
        }
        return slots;
    }

    private void screenHub(Player player, MenuHolder holder) {
        Company co = own(player);
        Inventory inv = build(player, holder, co == null ? "&6🏢 Companies" : "&6🏢 " + manager().displayNameOf(co), 54);
        if (co == null) {
            boolean hasInvite = manager().invites().containsKey(player.getUniqueId());
            Map<String, Integer> slots = hubSlots(false, hasInvite, false);
            inv.setItem(4, item(Material.PAPER, "&fYou have no company",
                    List.of("Found one to become its CEO,", "or accept an invite to join one."), null));
            inv.setItem(slots.get("create"), item(Material.EMERALD, "&aFound a company",
                    List.of("Costs " + CompanyManager.money(plugin.getConfig().getDouble("company.founding-cost", 250)),
                            "You become its CEO."), "create"));
            if (hasInvite) {
                inv.setItem(slots.get("accept-invite"), item(Material.WRITABLE_BOOK, "&eAccept company invite",
                        List.of("You have a pending invite."), "accept-invite"));
            }
            inv.setItem(slots.get("open:contracts"), item(Material.WRITABLE_BOOK, "&eContracts board",
                    List.of("You do not need to belong to a company to work the board"), "open:contracts"));
            inv.setItem(slots.get("open:picker-browse"), item(Material.BOOK, "&eBrowse companies", null, "open:picker-browse"));
            inv.setItem(slots.get("openbank"), item(Material.GOLD_BLOCK, "&eBanking & loans",
                    List.of("My loans, apply, deposit accounts"), "openbank"));
            inv.setItem(slots.get("openmarket"), item(Material.SUNFLOWER, "&eStock market",
                    List.of("Trade shares in listed companies (SPEC 19)",
                            "You do not need to belong to a company to invest"), "openmarket"));
            inv.setItem(slots.get("open:picker-state"), item(Material.IRON_SWORD, "&eState actions",
                    List.of("For faction leadership: act on a company",
                            "You do not need a company - state actions need a faction"), "open:picker-state"));
        } else {
            Role role = co.roleOf(player.getUniqueId());
            Map<String, Integer> slots = hubSlots(true, false, role == Role.CEO);
            inv.setItem(slots.get("open:info"), item(Material.PAPER, "&f" + manager().displayNameOf(co),
                    List.of("Your role: " + role.display(),
                            "Treasury: " + CompanyManager.money(co.treasury()),
                            "Claims: " + co.claims().size() + "/" + manager().claimCap(co)
                                    + " · Tier " + manager().tierOf(co),
                            co.inDebt() ? "&cIN DEBT: " + CompanyManager.money(co.debt()) : "In good standing",
                            co.striking() ? "&cTHE COMPANY IS ON STRIKE" : "Workforce: working"), "open:info"));
            inv.setItem(slots.get("open:members"), item(Material.PLAYER_HEAD, "&eMembers", List.of(co.memberCount() + " member(s)"), "open:members"));
            inv.setItem(slots.get("open:treasury"), item(Material.GOLD_INGOT, "&eTreasury & wages", null, "open:treasury"));
            inv.setItem(slots.get("open:land"), item(Material.GRASS_BLOCK, "&eLand & HQ", null, "open:land"));
            inv.setItem(slots.get("open:industry"), item(Material.IRON_PICKAXE, "&eIndustry", List.of("Current: " + (co.industry() == null ? "none" : co.industry())), "open:industry"));
            inv.setItem(slots.get("open:contracts"), item(Material.WRITABLE_BOOK, "&eContracts board", null, "open:contracts"));
            inv.setItem(slots.get("open:governance"), item(Material.GOLDEN_HELMET, "&eGovernance", List.of("Pushout, strikes, disband"), "open:governance"));
            inv.setItem(slots.get("openbank"), item(Material.GOLD_BLOCK, co.isBank() ? "&eBank" : "&eBanking & loans",
                    List.of(co.isBank() ? "Vault, loan book, applications, deposits" : "My loans, apply, deposit accounts"), "openbank"));
            inv.setItem(slots.get("openmarket"), item(Material.SUNFLOWER, "&eStock market",
                    List.of("Valuation-priced shares in every listed company (SPEC 19)",
                            "Buys issue into the treasury; sells redeem from it",
                            "The spread goes to the HQ faction treasury (or endowment fund) - dividends pay at the daily close"), "openmarket"));
            inv.setItem(slots.get("open:espionage"), item(Material.SPYGLASS, "&eEspionage", null, "open:espionage"));
            // SPEC 27 company towns: the CEO's tile opens the NPCs
            // town surface; everyone else sees why it is CEO-only.
            // The charter endowment is named, not priced - its amount
            // is ArgutusNPCs' config, and it moves company treasury
            // -> town purse (no burned money).
            boolean townsOn = manager().companyTownsEnabled();
            inv.setItem(slots.get("company-towns"), item(Material.BELL,
                    (role == Role.CEO && townsOn ? "&e" : "&7") + "Company towns",
                    !townsOn
                            ? List.of("Company towns are disabled on this server",
                                    "(company-towns.enabled)")
                            : role == Role.CEO
                            ? List.of("Found and administer a company town (SPEC 27)",
                                    "The charter endowment moves from the company",
                                    "treasury into the town purse - never burned",
                                    "Host faction law and taxes still apply",
                                    "Click to open your company towns")
                            : List.of("Only the CEO administers company towns",
                                    "The charter endowment moves from the company",
                                    "treasury into the town purse - never burned",
                                    "Ask your CEO to found or run the town"),
                    "company-towns"));
            // SPEC 28 sovereign charter: CEO-enabled tile, others
            // see why it is CEO-only (the company-towns pattern).
            boolean charterOn = manager().companyCharterEnabled();
            inv.setItem(slots.get("charter-faction"), item(Material.NETHER_STAR,
                    (role == Role.CEO && charterOn ? "&e" : "&7") + "Charter sovereign faction",
                    !charterOn
                            ? List.of("Company charters are disabled on this server",
                                    "(company-charter.enabled)")
                            : role == Role.CEO
                            ? List.of("Charter a company town into a sovereign faction (SPEC 28)",
                                    "Company-friendly governments only: "
                                            + String.join(", ", manager().charterGovernments()),
                                    "25,000 from the treasury endows the new faction",
                                    "State-linked, or dissolve the company into it",
                                    "Click to begin the charter")
                            : List.of("Only the CEO can charter a sovereign faction",
                                    "25,000 from the treasury endows the new faction",
                                    "Ask your CEO to charter the town"),
                    "charter-faction"));
            inv.setItem(slots.get("charter-history"), item(Material.WRITABLE_BOOK,
                    "&eCharter rent & tax farm",
                    List.of("Charter terms, rent due, renewal demands (SPEC 30)",
                            "Rent is mandatory coin to the sovereign treasury"
                                    + (manager().charterTokenRentEnabled()
                                            ? "; token tribute also accepted" : ""),
                            co.charters().isEmpty() ? "No charter held yet"
                                    : co.charters().size() + " charter(s) held",
                            role == Role.CEO ? "Click to pay rent / negotiate renewal"
                                    : "Click to view terms (CEO pays and negotiates)"),
                    "charter-history"));
            inv.setItem(slots.get("storage"), item(Material.CHEST, "&eCompany storage", null, "storage"));
            inv.setItem(slots.get("sell"), item(Material.EMERALD, "&eSell industry goods", List.of("The company exchange (market rate)"), "sell"));
            inv.setItem(slots.get("home"), item(Material.ENDER_PEARL, "&eCompany home", null, "home"));
            inv.setItem(slots.get("open:picker-state"), item(Material.IRON_SWORD, "&eState actions", List.of("For faction leadership: act on a company"), "open:picker-state"));
            inv.setItem(slots.get("open:picker-browse"), item(Material.BOOK, "&eBrowse companies", null, "open:picker-browse"));
            if (role != Role.CEO) {
                inv.setItem(slots.get("leave"), item(Material.OAK_DOOR, "&cLeave company", null, "leave"));
            }
        }
        player.openInventory(inv);
    }

    // ---------- SPEC 28 sovereign charter screen ----------

    /**
     * The charter flow mirrors the command: pick the town (chat
     * prompt), pick a company-friendly government, toggle secede /
     * dissolve, then the shared confirm screen quotes the 25,000
     * endowment, the secession note and the state-linked vs
     * dissolve choice before anything executes.
     */
    private void screenCharter(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6Charter sovereign faction", 54);
        CharterWizard w = charterWizards.computeIfAbsent(player.getUniqueId(),
                k -> new CharterWizard());
        List<String> governments = manager().charterGovernments();
        if (w.government == null && !governments.isEmpty()) {
            w.government = governments.get(0);
        }
        inv.setItem(4, item(Material.NETHER_STAR, "&fCharter a sovereign faction",
                List.of("Town: " + (w.town == null ? "(not chosen)" : w.town),
                        "Government: " + (w.government == null ? "(none available)" : w.government),
                        "Secede: " + (w.secede ? "YES - carve the land from its host at a cost"
                                : "no - host consent / lawful land only"),
                        "Company: " + (w.dissolve ? "DISSOLVE into the faction on success"
                                : "state-linked (survives)"),
                        "Cost: 25,000 endows the new faction's treasury",
                        co == null ? "" : "Treasury now: " + CompanyManager.money(co.treasury())),
                null));
        inv.setItem(19, item(Material.BELL, "&eTown: " + (w.town == null ? "choose" : w.town),
                List.of("Click and type the company town's name in chat"), "charter-town"));
        int slot = 20;
        for (String gov : governments) {
            if (slot > 28) {
                break; // picker shows the first nine; the command takes any listed government
            }
            String reason = com.argutus.companies.logic.CompanyCharterMath
                    .GOVERNMENT_REASONS.get(gov);
            inv.setItem(slot++, item(gov.equals(w.government) ? Material.EMERALD : Material.PAPER,
                    (gov.equals(w.government) ? "&a" : "&e") + gov,
                    List.of(reason == null ? "Company-friendly by server config" : reason,
                            gov.equals(w.government) ? "Selected" : "Click to select"),
                    "charter-gov:" + gov));
        }
        if (governments.isEmpty()) {
            inv.setItem(20, item(Material.BARRIER, "&cNo charterable government",
                    List.of("The local company-friendly list and ArgutusNPCs disagree",
                            "or ArgutusNPCs is absent / predates charters"), null));
        }
        inv.setItem(30, item(w.secede ? Material.TNT : Material.SHIELD,
                "&eSecede from host: " + (w.secede ? "YES" : "no"),
                List.of("YES carves the town's land out of its host faction",
                        "at a secession cost routed to the host",
                        "No needs host consent / lawful land (judged by ArgutusNPCs)",
                        "Click to toggle"), "charter-secede"));
        inv.setItem(31, item(w.dissolve ? Material.WITHER_ROSE : Material.OAK_SAPLING,
                "&eDissolve company into faction: " + (w.dissolve ? "YES" : "no"),
                List.of("YES: on success the company dissolves into the faction",
                        "(a failed charter leaves it untouched)",
                        "No: the company survives state-linked",
                        "Click to toggle"), "charter-dissolve"));
        inv.setItem(32, item(Material.NETHER_STAR, "&aReview the charter",
                List.of("Shows the full quote and asks for confirmation",
                        "Nothing executes from this screen"), "charter-proceed"));
        noteList(holder, 0, PAGE_SIZE);
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }


    // ---------- SPEC 30 charter-history screen ----------

    /**
     * Charter terms for the caller's company: per charter, the rent
     * contract and farm ledger, with CEO buttons to pay rent (coin,
     * plus token when enabled) and to answer a renewal demand
     * (accept/counter/relocate, relocate behind a confirm). Every
     * click re-judges the CEO gate in dispatch.
     */
    private void screenCharterHistory(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6Charter rent & tax farm", 54);
        if (co == null) {
            inv.setItem(22, item(Material.PAPER, "&fYou have no company", null, null));
            backBar(inv, "open:hub");
            player.openInventory(inv);
            return;
        }
        manager().ensureCharterTerms(co);
        boolean ceo = co.roleOf(player.getUniqueId()) == Role.CEO;
        inv.setItem(4, item(Material.WRITABLE_BOOK, "&f" + manager().displayNameOf(co),
                manager().charterTermsLines(co), null));
        int row = 9;
        for (UUID factionId : co.charters()) {
            if (row > 36) {
                break; // further charters ride the command's terms list
            }
            var t = co.charterTerms().get(factionId);
            if (t == null) {
                continue;
            }
            var f = manager().factions() == null ? null : manager().factions().byId(factionId, null);
            String fname = f == null ? "sovereign" : f.name();
            inv.setItem(row, item(Material.PAPER, "&f" + fname + " (" + t.governmentId() + ")",
                    List.of("State: " + t.state() + " · violations " + t.violations(),
                            "Rent: " + CompanyManager.money(t.rentAmount()) + " to " + fname
                                    + " treasury"
                                    + (t.arrears() > 0 ? " · ARREARS "
                                            + CompanyManager.money(t.arrears()) : ""),
                            t.farmSharePercent() > 0
                                    ? "Tax farm: keep " + t.farmSharePercent() + "% of "
                                            + t.farmTerritory() + " taxes"
                                            + (t.farmSuspended() ? " (SUSPENDED)" : "")
                                    : "No tax farm"),
                    null));
            if (ceo) {
                inv.setItem(row + 2, item(Material.GOLD_INGOT, "&ePay rent (coin)",
                        List.of("Pays " + CompanyManager.money(
                                        t.arrears() > 0 ? t.arrears() : t.rentAmount())
                                + " to " + fname + " treasury"), "ch-rent:" + factionId));
                if (manager().charterTokenRentEnabled()) {
                    var tok = manager().charterTokenFor(t.governmentId());
                    inv.setItem(row + 3, item(Material.LEATHER, "&ePay rent (token)",
                            List.of("Token tribute: " + tok.count() + "x " + tok.material()
                                    + " from your inventory",
                                    "Coin rent is always accepted instead"),
                            "ch-token:" + factionId));
                }
                if (t.demandOpen()) {
                    inv.setItem(row + 5, item(Material.EMERALD, "&aRenew: accept",
                            List.of("Fee " + CompanyManager.money(t.demandFee())
                                            + " + first rent at x" + t.demandRentMultiplier()
                                            + " to " + fname + " treasury",
                                    String.valueOf(t.demandConditions())),
                            "ch-renew-accept:" + factionId));
                    inv.setItem(row + 6, item(Material.SPYGLASS, "&eRenew: counter",
                            List.of("Small fee; a landed counter halves the concessions",
                                    t.counterUsed() ? "Counter already tabled" : "One counter per renewal"),
                            "ch-renew-counter:" + factionId));
                    inv.setItem(row + 7, item(Material.OAK_DOOR, "&cRenew: relocate",
                            List.of("Ends the charter; HQ grace runs in " + fname + " land"),
                            "ch-renew-relocate:" + factionId));
                }
            }
            row += 9;
        }
        if (co.charters().isEmpty()) {
            inv.setItem(22, item(Material.PAPER, "&fNo charter held",
                    List.of("Faction leadership grants charters (state actions);",
                            "the first rent period is charged at grant"), null));
        }
        noteList(holder, 0, PAGE_SIZE);
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- banking screens (SPEC section 18.12) ----------

    private void screenBank(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null || !co.isBank()) {
            screenBorrower(player, holder);
            return;
        }
        Inventory inv = build(player, holder, "&6🏦 Bank - " + manager().displayNameOf(co), 54);
        inv.setItem(4, item(Material.GOLD_BLOCK, "&f" + manager().displayNameOf(co) + " vault",
                List.of("Treasury: " + CompanyManager.money(co.treasury()),
                        "Deposits (liabilities): " + CompanyManager.money(bank().totalDeposits(co.id())),
                        "Equity: " + CompanyManager.money(bank().equity(co)),
                        "Reserve required: " + CompanyManager.money(BankMath.requiredReserve(bank().totalDeposits(co.id()), bank().cfg()))
                                + " · OK: " + bank().reserveOk(co),
                        "Lendable: " + CompanyManager.money(bank().lendable(co)),
                        "Charter: " + bank().hasBankingCharter(co) + " · Frozen: " + co.bankFrozen(),
                        "Rate cap here: " + bank().effectiveCap(co) + "/day · Deposit rate: " + co.bankDepositRate() + "/day",
                        "Guarantee: " + (co.depositGuaranteeFaction() == null ? "none (R8)" : "faction-guaranteed")), null));
        inv.setItem(20, item(Material.WRITABLE_BOOK, "&eApplication queue", List.of("Approve / counter / decline"), "open:bank-apps"));
        inv.setItem(21, item(Material.BOOK, "&eLoan book", List.of("Every loan this bank holds"), "open:bank-book"));
        inv.setItem(22, item(Material.CHEST, "&eDeposit ledger", List.of("Who holds deposits here"), "open:bank-ledger"));
        inv.setItem(23, item(Material.PAPER, "&eCredit-record lookup", List.of("Look up a borrower before lending"), "bk-credit-ask"));
        // 1.3.10 (audit S8): the deposit rate is a bank-officer act
        // (the manager gates it CEO/board) — only officers are
        // offered the button. Credit lookup and the microloan
        // toggle stay for every member: both legs let any member
        // run them (named choice, see bankOfficerActionsOffered).
        if (bankOfficerActionsOffered(co.roleOf(player.getUniqueId()))) {
            inv.setItem(24, item(Material.EMERALD, "&eSet deposit rate", List.of("Per-day rate paid to depositors"), "bk-setrate"));
        }
        inv.setItem(25, item(Material.REDSTONE, "&eCitizen microloans: " + (co.microloansEnabled() ? "ON" : "OFF"),
                List.of("Player banks may switch microloans off"), "bk-micro-toggle"));
        inv.setItem(31, item(Material.GOLD_INGOT, "&eBorrower page", List.of("This bank as a borrower / depositor"), "open:borrower"));
        noteList(holder, 0, PAGE_SIZE);
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenBankApps(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6🏦 Applications", 54);
        if (co != null) {
            List<LoanApplication> mine = new ArrayList<>();
            for (LoanApplication a : bank().applications().values()) {
                if (co.id().equals(a.bankCompanyId())) {
                    mine.add(a);
                }
            }
            int slot = 0;
            for (LoanApplication a : pageSlice(mine, holder)) {
                inv.setItem(slot++, item(Material.WRITABLE_BOOK, "&f[" + a.shortId() + "] " + a.borrowerName(),
                        List.of(a.state() + " · " + CompanyManager.money(a.amount()) + " over " + a.termDays() + "d",
                                "Rate " + a.ratePerDay() + "/day · Total owed " + CompanyManager.money(BankMath.totalOwed(a.amount(), a.ratePerDay(), a.termDays())),
                                "Collateral: " + a.collateralType() + " · Purpose: " + a.purpose(),
                                "Click: approve · Right-click: counter · Shift-click: decline"), "bk-app:" + a.id()));
            }
            if (mine.isEmpty()) {
                inv.setItem(4, item(Material.PAPER, "&fNo open applications", null, null));
            }
        }
        footer(holder, inv, "open:bank");
        player.openInventory(inv);
    }

    private void screenBankBook(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6🏦 Loan book", 54);
        if (co != null) {
            List<Loan> mine = new ArrayList<>();
            for (Loan l : bank().loans().values()) {
                if (l.creditorType() == Loan.PartyType.COMPANY && co.id().equals(l.creditorId())) {
                    mine.add(l);
                }
            }
            int slot = 0;
            for (Loan l : pageSlice(mine, holder)) {
                inv.setItem(slot++, item(Material.BOOK, "&f[" + l.shortId() + "] " + l.borrowerName(),
                        List.of(l.state() + " · remaining " + CompanyManager.money(l.remaining()),
                                "Missed " + CompanyManager.money(l.missedAmount()) + " · penalty " + CompanyManager.money(l.penaltyAccrued()),
                                "Collateral: " + l.collateralType()), "bk-loan:" + l.id()));
            }
            if (mine.isEmpty()) {
                inv.setItem(4, item(Material.PAPER, "&fThe loan book is empty", null, null));
            }
        }
        footer(holder, inv, "open:bank");
        player.openInventory(inv);
    }

    private void screenBankLedger(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6🏦 Deposit ledger", 54);
        if (co != null) {
            List<DepositAccount> accounts = bank().accountsOf(co.id());
            int slot = 0;
            for (DepositAccount d : pageSlice(accounts, holder)) {
                inv.setItem(slot++, item(Material.CHEST, "&f" + d.ownerName(),
                        List.of("Balance: " + CompanyManager.money(d.balance())), null));
            }
            if (accounts.isEmpty()) {
                // 1.3.10 (audit S4): an empty ledger explains itself.
                inv.setItem(4, item(Material.PAPER, "&fNo deposit accounts yet",
                        List.of("Deposits appear here once someone banks with " + manager().displayNameOf(co) + "."), null));
            }
        }
        footer(holder, inv, "open:bank");
        player.openInventory(inv);
    }

    private void screenBorrower(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&6🏦 Banking & loans", 54);
        List<Loan> mine = new ArrayList<>();
        Company co = own(player);
        for (Loan l : bank().loans().values()) {
            boolean personal = (l.borrowerType() == Loan.PartyType.PLAYER || l.borrowerType() == Loan.PartyType.CITIZEN)
                    && l.borrowerId().equals(player.getUniqueId());
            boolean companyLoan = co != null && l.borrowerType() == Loan.PartyType.COMPANY && co.id().equals(l.borrowerId());
            if (personal || companyLoan) {
                mine.add(l);
            }
        }
        // Full-audit V-05: the loans page at BORROWER_LOAN_PAGE (27),
        // not pageSlice's 45 — the confirmation row below owns slots
        // 27-44 and overwrote loans 28-45 of the old first page,
        // which no page then displayed. The row's own pager
        // (holder.subPage) and this list's (holder.page, footer
        // arrows) are independent, as before.
        int[] loanWin = windowRange(mine.size(), BORROWER_LOAN_PAGE, holder.page);
        holder.page = loanWin[2];
        int slot = 0;
        for (int i = loanWin[0]; i < loanWin[1]; i++) {
            Loan l = mine.get(i);
            inv.setItem(slot++, item(Material.BOOK, "&f[" + l.shortId() + "] " + l.creditorName(),
                    List.of(l.state() + " · remaining " + CompanyManager.money(l.remaining()) + " of "
                                    + CompanyManager.money(l.totalOwedLocked()),
                            "Next installment at the 04:00 cycle · missed " + CompanyManager.money(l.missedAmount()),
                            "Click for cure / prepay"), "bk-loan:" + l.id()));
        }
        if (mine.isEmpty()) {
            inv.setItem(4, item(Material.PAPER, "&fYou have no loans", List.of("Apply below - the full price is shown before you sign."), null));
        }
        // 1.3.10 (audit L4): the screen's chrome is laid out from
        // borrowerSlots() — the fixed buttons, the confirmation
        // row's pager and the LOAN pager's arrows each own their
        // slot, so paging the loans can never overwrite Apply (the
        // shared footer wrote its Previous arrow into slot 45).
        Map<String, Integer> chrome = borrowerSlots();
        inv.setItem(chrome.get("apply"), item(Material.WRITABLE_BOOK, "&aApply for a loan", List.of("Pick a bank, amount, term, collateral"), "open:bank-apply"));
        inv.setItem(chrome.get("deposit"), item(Material.CHEST, "&eDeposit / withdraw", List.of("At a bank - deposits are liabilities, not escrow"), "bk-deposit-pick"));
        inv.setItem(chrome.get("credit"), item(Material.PAPER, "&eMy credit record", List.of("Permanent - completions, cures, defaults"), "bk-mycredit"));
        // Pending confirmations for this borrower (player, own company, or
        // own faction — the signer set BankManager.authorizeBorrower accepts)
        FactionsHook.FactionInfo myFaction = manager().factions() == null ? null
                : manager().factions().factionOf(player.getUniqueId());
        List<LoanApplication> pending = new ArrayList<>();
        for (LoanApplication a : bank().applications().values()) {
            boolean mine2 = borrowerAppVisible(a.borrowerType(), a.borrowerId(), player.getUniqueId(),
                    co == null ? null : co.id(), myFaction == null ? null : myFaction.id());
            if (mine2 && (a.state() == LoanApplication.State.AWAITING_CONFIRM || a.state() == LoanApplication.State.COUNTERED)) {
                pending.add(a);
            }
        }
        // The row owns slots 27-44 only (pre-deploy NEW-2): the fixed
        // Apply / Deposit / My-credit buttons sit at 45-47, so the row pages on its own counter
        // (holder.subPage, arrows at 48/52) and never writes past 44.
        List<Integer> rowButtons = new ArrayList<>();
        for (LoanApplication a : pending) {
            rowButtons.add(capitalWaiverOffered(a) ? 2 : 1);
        }
        int[] range = confirmRowRange(rowButtons, holder.subPage);
        holder.subPage = range[2];
        int cSlot = 27;
        for (int i = range[0]; i < range[1]; i++) {
            LoanApplication a = pending.get(i);
            inv.setItem(cSlot++, item(Material.EMERALD, "&aConfirm application [" + a.shortId() + "]",
                    List.of("Total owed " + CompanyManager.money(BankMath.totalOwed(a.amount(), a.ratePerDay(), a.termDays()))
                            + " - click to see & sign"), "bk-confirmapp:" + a.id()));
            // R12 capital waiver (text leg: bank waivecapital): a faction
            // application pledging its capital claim cannot sign until the
            // waiver act is recorded — offer the act beside the confirm.
            if (capitalWaiverOffered(a)) {
                inv.setItem(cSlot++, item(Material.WRITABLE_BOOK, "&eWaive capital claim [" + a.shortId() + "]",
                        List.of("R12: record the formal waiver so the capital claim can be pledged",
                                "Per-loan and irrevocable - recorded on the faction's credit record"),
                        "bk-waive:" + a.id()));
            }
        }
        if (range[2] > 0) {
            inv.setItem(chrome.get("confirmPrev"), item(Material.ARROW, "&e← More confirmations", null, "page2:prev"));
        }
        if (range[1] < pending.size()) {
            inv.setItem(chrome.get("confirmNext"), item(Material.ARROW, "&eMore confirmations →", null, "page2:next"));
        }
        // The loan pager's own band (borrowerSlots): Previous only
        // past page 0, Next only when a further loan page exists,
        // Back to the bank screen when the borrower page was opened
        // from it, else the hub (audit S1/S2).
        if (holder.page > 0) {
            inv.setItem(chrome.get("loansPrev"), item(Material.ARROW, "&e← Previous page (loans)", null, "page:prev"));
        }
        inv.setItem(chrome.get("back"), item(Material.BARRIER, "&cBack", null,
                holder.parent != null ? "open:" + holder.parent.screen : "open:hub"));
        if (hasNextPage(holder.page, BORROWER_LOAN_PAGE, mine.size())) {
            inv.setItem(chrome.get("loansNext"), item(Material.ARROW, "&eNext page (loans) →", null, "page:next"));
        }
        player.openInventory(inv);
    }

    private void screenBankApply(Player player, MenuHolder holder) {
        BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
        Inventory inv = build(player, holder, "&6🏦 Apply for a loan", 54);
        Company bankCo = w.bankId == null ? null : manager().byId(w.bankId);
        inv.setItem(4, item(Material.GOLD_BLOCK, "&f" + (bankCo == null ? "Pick a bank" : manager().displayNameOf(bankCo)),
                List.of("Click a bank below"), null));
        List<Company> banks = new ArrayList<>();
        for (Company c : manager().companies().values()) {
            if (c.isBank()) {
                banks.add(c);
            }
        }
        holder.page = clampPage(holder.page, banks.size(), BANK_PICKER_PAGE);
        noteList(holder, banks.size(), BANK_PICKER_PAGE);
        int slot = 9;
        for (Company c : bankPickerSlice(banks, holder.page)) {
            inv.setItem(slot++, item(Material.GOLD_BLOCK, "&f" + manager().displayNameOf(c),
                    List.of("Charter: " + bank().hasBankingCharter(c) + " · Frozen: " + c.bankFrozen(),
                            "Rate cap here: " + bank().effectiveCap(c) + "/day"), "bk-pickbank:" + c.id()));
        }
        inv.setItem(28, item(Material.PAPER, "&eAmount: " + CompanyManager.money(w.amount), List.of("Click to type an amount"), "bk-wz-amount"));
        inv.setItem(29, item(Material.CLOCK, "&eTerm: " + w.days + " days", List.of("Click to type days (1-90)"), "bk-wz-days"));
        inv.setItem(30, item(Material.EMERALD, "&eRate: " + w.rate + "/day", List.of("Click to type a rate - clamped to the usury cap"), "bk-wz-rate"));
        inv.setItem(31, item(Material.IRON_CHESTPLATE, "&eCollateral: " + w.collateral, List.of("Click to cycle none/claim/item/equity/revenue"), "bk-wz-collateral"));
        inv.setItem(32, item(Material.NAME_TAG, "&ePurpose: " + (w.purpose.isEmpty() ? "(none)" : w.purpose), List.of("Click to type a purpose tag"), "bk-wz-purpose"));
        inv.setItem(33, item(Material.PLAYER_HEAD, "&eBorrower: " + w.borrower, List.of("Click to cycle personal / my company / my faction / citizen microloan"), "bk-wz-borrower"));
        if (bankCo != null && w.amount > 0) {
            inv.setItem(40, item(Material.LIME_WOOL, "&aSubmit application",
                    List.of("Total owed if signed: " + CompanyManager.money(BankMath.totalOwed(w.amount, BankMath.clampRate(w.rate, bank().effectiveCap(bankCo)), w.days)),
                            "Origination fee (to the bank): " + CompanyManager.money(BankMath.originationFee(w.amount, bank().cfg())),
                            "Nothing is final until the bank approves AND you confirm the priced terms."), "bk-wz-submit"));
        }
        footer(holder, inv, "open:borrower");
        player.openInventory(inv);
    }

    private void screenBankLoan(Player player, MenuHolder holder) {
        Loan l = holder.loanId == null ? null : bank().loans().get(holder.loanId);
        Inventory inv = build(player, holder, "&6🏦 Loan", 54);
        if (l == null) {
            inv.setItem(4, item(Material.PAPER, "&fThat loan no longer exists", null, null));
        } else {
            inv.setItem(4, item(Material.BOOK, "&fLoan [" + l.shortId() + "]",
                    List.of(l.borrowerName() + " owes " + l.creditorName(),
                            "State: " + l.state() + " · Principal " + CompanyManager.money(l.principal()),
                            "Total owed " + CompanyManager.money(l.totalOwedLocked()) + " · Paid " + CompanyManager.money(l.paidTotal()),
                            "Missed " + CompanyManager.money(l.missedAmount()) + " · Penalty " + CompanyManager.money(l.penaltyAccrued()),
                            "Cure cost: " + CompanyManager.money(BankMath.cureAmount(l.missedAmount(), l.penaltyAccrued())),
                            "Collateral: " + l.collateralType() + (l.courtOrder() ? " · COURT ORDER on file" : ""),
                            l.justiceFiled() ? "A Justice case is open on this default." : "No Justice case."), null));
            inv.setItem(20, item(Material.EMERALD, "&aPrepay", List.of("Interest only on days elapsed - never on time you didn't use"), "bk-prepay:" + l.id()));
            inv.setItem(21, item(Material.LIME_WOOL, "&aCure", List.of("Pay missed amounts + accrued penalty in full"), "bk-cure:" + l.id()));
            inv.setItem(22, item(Material.PAPER, "&eSell this loan", List.of("Creditor only: pick the buyer bank in chat"), "bk-sell:" + l.id()));
            inv.setItem(23, item(Material.IRON_SWORD, "&cExecute equity pledge", List.of("R11: DEFAULTED + Justice court order only - installs the CEO"), "bk-execute:" + l.id()));
            // §71 (1.3.14): the write-off twin of the text forgive verb —
            // rendered only where the manager's own refusal set can pass
            // (DonationMath.writeOffSurface); the CEO gate is enforced
            // again inside BankManager.forgiveLoan at execution.
            if (DonationMath.writeOffSurface(
                    l.borrowerType().name(), l.creditorType().name(), l.open())) {
                inv.setItem(24, item(Material.GOLD_INGOT, "&eForgive loan (gift, §71)",
                        List.of("Creditor CEO only: forgives the outstanding "
                                + CompanyManager.money(DonationMath.writeOffValue(l.totalOwedLocked(), l.paidTotal()))
                                + " as a gift - the debt dies"), "bk-forgive:" + l.id()));
            }
        }
        // Tail fix (1.3.11, re-audit NEW-1): the loan detail pages
        // nothing — note an empty list so the footer draws no dead
        // Next arrow.
        noteList(holder, 0, PAGE_SIZE);
        // 1.3.10 (audit S2): Back follows the entry point — the
        // borrower page when the borrower opened it, the bank's Loan
        // book when an officer did.
        footer(holder, inv, holder.parent != null ? "open:" + holder.parent.screen : "open:borrower");
        player.openInventory(inv);
    }

    private void screenBankCredit(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&6🏦 Credit record", 54);
        Company co = own(player);
        // Every borrower identity the viewer carries: personal, citizen
        // microloan, own company, own faction (the text credit lookup
        // resolves all four; the record screen must not hide two of them).
        List<CreditEntry> entries = new ArrayList<>(bank().creditOf(Loan.PartyType.PLAYER, player.getUniqueId()));
        entries.addAll(bank().creditOf(Loan.PartyType.CITIZEN, player.getUniqueId()));
        if (co != null) {
            entries.addAll(bank().creditOf(Loan.PartyType.COMPANY, co.id()));
        }
        FactionsHook.FactionInfo creditFaction = manager().factions() == null ? null
                : manager().factions().factionOf(player.getUniqueId());
        if (creditFaction != null) {
            entries.addAll(bank().creditOf(Loan.PartyType.FACTION, creditFaction.id()));
        }
        int slot = 0;
        for (CreditEntry e : pageSlice(entries, holder)) {
            inv.setItem(slot++, item(Material.PAPER, "&f" + e.kind() + " - " + e.borrowerName(),
                    List.of(e.detail(), e.outstandingDefault() > 0 ? "Outstanding: " + CompanyManager.money(e.outstandingDefault()) : "Settled"), null));
        }
        if (entries.isEmpty()) {
            inv.setItem(4, item(Material.PAPER, "&fClean record - no entries", null, null));
        }
        footer(holder, inv, "open:borrower");
        player.openInventory(inv);
    }

    /**
     * The conditional state lines the text info printer reports for a
     * company (SPEC 13A parity): monopoly, blessing, vassal,
     * certification, freeze, suspension, parent, strike — under the
     * same conditions, in the same order, from the same reads. Both
     * GUI info screens (own-company info and the browse view) render
     * this same set, so no leg can narrow it again (pre-deploy NEW-3).
     */
    private List<String> stateLines(Company co) {
        List<String> lines = new ArrayList<>();
        if (co.monopolyFaction() != null && co.monopolyExpiresAt() > System.currentTimeMillis()) {
            lines.add("Monopoly: " + co.monopolyIndustry() + " (expires in "
                    + (co.monopolyExpiresAt() - System.currentTimeMillis()) / 86_400_000 + "d)");
        }
        if (co.blessedBy() != null) {
            lines.add("Blessed by a Theocracy (faith premium)");
        }
        if (co.vassalOf() != null) {
            lines.add("Vassal company (Feudal land grants)");
        }
        if (co.certified(System.currentTimeMillis())) {
            lines.add("Technocracy CERTIFIED (efficiency boosts)");
        }
        if (co.expansionFrozen()) {
            lines.add("&cExpansion frozen (failed audit)");
        }
        if (co.tradeSuspended()) {
            lines.add("&cTrade suspended (declared unholy)");
        }
        if (co.parentCompany() != null) {
            Company parent = manager().byId(co.parentCompany());
            lines.add("Subsidiary of " + (parent == null ? "another company" : manager().displayNameOf(parent)));
        }
        if (co.striking()) {
            lines.add("&cON STRIKE - demand " + CompanyManager.money(manager().strikeDemand(co)));
        }
        return lines;
    }

    private void screenInfo(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6🏢 " + manager().displayNameOf(co), 27);
        String hqGov = manager().hqGovernment(co);
        List<String> lore = new ArrayList<>(List.of(
                "CEO: " + manager().playerName(co.ceo()),
                // Full-audit V-01: the employees figure text info and
                // the browse view both print — own-info was the only
                // one of the three info legs missing it.
                "Members: " + co.memberCount() + " (board " + co.board().size()
                        + ", employees " + co.employees().size() + ")",
                "Industry: " + (co.industry() == null ? "none" : Industries.byId(co.industry()).display()),
                "Treasury: " + CompanyManager.money(co.treasury()),
                "Claims: " + co.claims().size() + "/" + manager().claimCap(co) + " · Tier " + manager().tierOf(co),
                "HQ government: " + (hqGov == null ? "none (wilderness)" : hqGov),
                "Wage: " + CompanyManager.money(co.wage()) + " per payday"));
        if (co.inDebt()) {
            lore.add("&cDebt: " + CompanyManager.money(co.debt()));
        }
        lore.addAll(stateLines(co));
        inv.setItem(13, item(Material.PAPER, "&f" + manager().displayNameOf(co), lore, null));
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- members ----------

    private void screenMembers(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Members of " + manager().displayNameOf(co), 54);
        List<UUID> members = new ArrayList<>(co.allMembers());
        members.sort((a, b) -> {
            Role ra = co.roleOf(a);
            Role rb = co.roleOf(b);
            int byRole = Integer.compare(rb == null ? 0 : rb.level(), ra == null ? 0 : ra.level());
            return byRole != 0 ? byRole : manager().playerName(a).compareToIgnoreCase(manager().playerName(b));
        });
        int slot = 0;
        for (UUID member : pageSlice(members, holder)) {
            Role r = co.roleOf(member);
            inv.setItem(slot++, head(member, "&f" + manager().playerName(member),
                    List.of("Role: " + (r == null ? "?" : r.display()),
                            manager().isMole(member) && co.roleOf(player.getUniqueId()) == Role.CEO
                                    ? "&8(Your security suspects nothing.)" : "Click to manage"),
                    "member:" + member));
        }
        Role myRole = co.roleOf(player.getUniqueId());
        if (myRole != null && myRole.atLeast(Role.BOARD)) {
            inv.setItem(48, item(Material.WRITABLE_BOOK, "&aInvite a player", null, "invite-open"));
        }
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenMember(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null || holder.memberId == null) {
            openHub(player);
            return;
        }
        UUID target = holder.memberId;
        Role targetRole = co.roleOf(target);
        Role myRole = co.roleOf(player.getUniqueId());
        Inventory inv = build(player, holder, "&6" + manager().playerName(target), 27);
        inv.setItem(4, head(target, "&f" + manager().playerName(target),
                List.of("Role: " + (targetRole == null ? "not a member" : targetRole.display()),
                        // 1.3.10 (audit L2): the actions below act on
                        // the member's record — say so when they are
                        // offline, so the CEO knows the click lands.
                        Bukkit.getPlayer(target) != null ? "Online now"
                                : "Offline — appoint / remove / fire act on their record now"), null));
        if (myRole == Role.CEO && targetRole == Role.EMPLOYEE) {
            inv.setItem(11, item(Material.GOLDEN_HELMET, "&eAppoint to board", null, "promote:" + target));
        }
        if (myRole == Role.CEO && targetRole == Role.BOARD) {
            inv.setItem(11, item(Material.LEATHER_HELMET, "&eRemove from board", null, "demote:" + target));
        }
        // Full-audit V-02: the render follows the manager's rule
        // (Menus.fireOffered) — a board viewer no longer sees Fire
        // against a board target the manager would refuse.
        if (fireOffered(myRole, targetRole, target.equals(player.getUniqueId()))) {
            inv.setItem(15, item(Material.BARRIER, "&cFire", List.of("Removes them from the company"), "fire:" + target));
        }
        backBar(inv, "open:members");
        player.openInventory(inv);
    }

    private void screenPlayers(Player player, MenuHolder holder) {
        Inventory inv = build(player, holder, "&6Choose a player", 54);
        List<Player> online = new ArrayList<>(Bukkit.getOnlinePlayers());
        online.remove(player);
        if ("invite".equals(holder.purpose)) {
            online.removeIf(p -> manager().companyOf(p.getUniqueId()) != null);
        }
        if ("appointee".equals(holder.purpose)) {
            Company targetCo = holder.companyId == null ? null : manager().byId(holder.companyId);
            online.removeIf(p -> {
                Company theirs = manager().companyOf(p.getUniqueId());
                return theirs != null && theirs != targetCo;
            });
        }
        int slot = 0;
        for (Player p : pageSlice(online, holder)) {
            inv.setItem(slot++, head(p.getUniqueId(), "&f" + p.getName(),
                    List.of("Click to select"), "player:" + p.getUniqueId()));
        }
        if (online.isEmpty()) {
            inv.setItem(22, item(Material.PAPER, "&fNo eligible players online", null, null));
        }
        // 1.3.10 (audit S6): Back returns to the screen that opened
        // the picker (members for invite, the rival screen for the
        // buyout appointee, the market page for a nominee) — never a
        // bare hub that abandons the flow mid-way.
        footer(holder, inv, holder.parent != null ? "open:" + holder.parent.screen : "open:hub");
        player.openInventory(inv);
    }

    // ---------- treasury ----------

    private void screenTreasury(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Treasury - " + manager().displayNameOf(co), 27);
        List<String> lore = new ArrayList<>(List.of(
                "Balance: " + CompanyManager.money(co.treasury()),
                "Payday wage per member: " + CompanyManager.money(co.wage()),
                "Members: " + co.memberCount() + " (payroll " + CompanyManager.money(co.wage() * co.memberCount()) + ")"));
        if (co.inDebt()) {
            lore.add("&cDebt: " + CompanyManager.money(co.debt()) + " - claims and bonuses frozen");
        }
        if (co.unpaidWages()) {
            lore.add("&cLast payday FAILED - the crew may strike");
        }
        inv.setItem(4, item(Material.GOLD_INGOT, "&f" + manager().displayNameOf(co) + " treasury", lore, null));
        inv.setItem(10, item(Material.EMERALD, "&aDeposit", List.of("From your wallet"), "deposit"));
        Role role = co.roleOf(player.getUniqueId());
        if (role != null && role.atLeast(Role.BOARD)) {
            inv.setItem(12, item(Material.REDSTONE, "&cWithdraw", List.of("To your wallet"), "withdraw"));
            inv.setItem(14, item(Material.WRITABLE_BOOK, "&eSet payday wage", List.of("CEO/board; 0 disables payday"), "wage"));
        }
        if (co.inDebt() && role != null && role.atLeast(Role.BOARD)) {
            inv.setItem(16, item(Material.PAPER, "&ePay debt", null, "debt-pay"));
            inv.setItem(17, item(Material.GOLD_NUGGET, "&ePay ALL debt", null, "debt-pay-all"));
        }
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- land ----------

    private void screenLand(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Land - " + manager().displayNameOf(co), 27);
        String here = CompanyManager.chunkKey(player.getLocation());
        Company ownerHere = manager().companyAt(here);
        FactionsHook.FactionInfo landlord = manager().factions() == null ? null
                : manager().factions().claimOwnerAt(player.getLocation(), player.getUniqueId());
        List<String> lore = new ArrayList<>(List.of(
                "Claims: " + co.claims().size() + "/" + manager().claimCap(co),
                "You stand in: " + (ownerHere == null ? "unclaimed land" : manager().displayNameOf(ownerHere) + "'s claim"),
                "Faction territory: " + (landlord == null ? "wilderness"
                        : landlord.name() + " (" + landlord.governmentId() + ")"),
                "Tenancy with this faction: " + (landlord == null ? "-"
                        : co.tenancyGrants().contains(landlord.id()) ? "GRANTED" : "not granted"),
                "Charter with this faction: " + (landlord == null ? "-"
                        : co.charters().contains(landlord.id()) ? "HELD" : "not held")));
        inv.setItem(4, item(Material.MAP, "&fLand overview", lore, null));
        Role role = co.roleOf(player.getUniqueId());
        if (role != null && role.atLeast(Role.BOARD)) {
            inv.setItem(10, item(Material.GRASS_BLOCK, "&aClaim this chunk", null, "claim"));
            inv.setItem(12, item(Material.DIRT, "&cUnclaim this chunk", null, "unclaim"));
        }
        if (role == Role.CEO) {
            inv.setItem(14, item(Material.BEACON, "&eMake this the HQ", null, "sethq"));
            inv.setItem(15, item(Material.RED_BED, "&eSet company home here", null, "sethome"));
        }
        inv.setItem(16, item(Material.BOOK, "&eAll claims", null, "open:claims"));
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenClaims(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Claims of " + manager().displayNameOf(co), 54);
        List<String> claims = new ArrayList<>(co.claims());
        claims.sort(String::compareTo);
        int slot = 0;
        long now = System.currentTimeMillis();
        for (String key : pageSlice(claims, holder)) {
            String[] parts = key.split(":");
            List<String> lore = new ArrayList<>();
            lore.add("Chunk " + parts[1] + ", " + parts[2] + " in " + parts[0]);
            if (key.equals(co.hqKey())) {
                lore.add("&6★ HQ");
            }
            UUID landlordId = co.claimLandlords().get(key);
            if (landlordId != null && manager().factions() != null) {
                FactionsHook.FactionInfo landlord = manager().factions().byId(landlordId, null);
                lore.add("Landlord: " + (landlord == null ? "a dissolved faction"
                        : landlord.name() + " (" + landlord.governmentId() + ")"));
            } else {
                lore.add("Wilderness claim");
            }
            Long deadline = co.evictionDeadlines().get(key);
            if (deadline != null) {
                lore.add("&cEVICTION in " + Math.max(0, (deadline - now) / 86_400_000) + " day(s)");
            }
            inv.setItem(slot++, item(Material.GRASS_BLOCK, "&f" + key, lore, null));
        }
        footer(holder, inv, "open:land");
        player.openInventory(inv);
    }

    // ---------- industry ----------

    private static final Map<String, Material> INDUSTRY_ICONS = Map.of(
            "miner", Material.IRON_PICKAXE,
            "woodcutter", Material.IRON_AXE,
            "digger", Material.IRON_SHOVEL,
            "farmer", Material.WHEAT,
            "fisher", Material.FISHING_ROD,
            "hunter", Material.IRON_SWORD,
            "banking", Material.GOLD_INGOT,
            "builder", Material.BRICKS);

    /**
     * The industry screen's icon for a job id (1.3.18): banking had no
     * entry in the old inline map, so icons.get("banking") handed null
     * to item(...) and the screen died on new ItemStack(null). Any
     * unmapped id — including a future industry — falls back to PAPER,
     * so this screen can never crash that way again.
     */
    static Material industryIcon(String jobId) {
        if (jobId == null) {
            return Material.PAPER;
        }
        return INDUSTRY_ICONS.getOrDefault(jobId.toLowerCase(), Material.PAPER);
    }

    private void screenIndustry(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Industry - " + manager().displayNameOf(co), 27);
        int slot = 10;
        // 1.3.10 (audit S8): only the CEO is offered the set action
        // (the manager refuses everyone else) — non-CEOs see the
        // industries as information, with the gate stated.
        boolean canSet = industryActionOffered(co.roleOf(player.getUniqueId()));
        for (Industries.Industry ind : Industries.ALL) {
            boolean current = ind.jobId().equals(co.industry());
            // 1.3.18: a null skill (banking — a chartered company
            // capability, not a Core job) must not render "Skill: null".
            List<String> lore = ind.skillName() != null
                    ? List.of("Skill: " + ind.skillName(),
                            "Bonus XP for this work on company land",
                            current ? "Current industry"
                                    : canSet ? "Click to set (CEO)" : "Only the CEO sets the industry")
                    : List.of(ind.jobId().equals("builder")
                                    ? "Construction and build competition"
                                    : "Company loans and accounts",
                            "No skill bonus — a company capability",
                            current ? "Current industry"
                                    : canSet ? "Click to set (CEO)" : "Only the CEO sets the industry");
            inv.setItem(slot++, item(industryIcon(ind.jobId()),
                    (current ? "&a★ " : "&f") + ind.display(),
                    lore,
                    canSet && !current ? "industry:" + ind.jobId() : null));
        }
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- governance ----------

    private void screenGovernance(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Governance - " + manager().displayNameOf(co), 27);
        Role role = co.roleOf(player.getUniqueId());
        if (co.pushoutActive()) {
            inv.setItem(4, item(Material.PAPER, "&fPushout in progress",
                    List.of("Candidate: " + manager().playerName(co.pushoutCandidate()),
                            "Votes: " + co.pushoutVotes().size() + " of " + co.board().size() + " board members"), null));
            if (role == Role.BOARD) {
                inv.setItem(11, item(Material.GREEN_WOOL, "&aVote for the pushout", null, "pushout-vote"));
            }
        } else if (role == Role.BOARD) {
            inv.setItem(11, item(Material.RED_WOOL, "&cCall a board pushout",
                    List.of("Pick a successor from the board;", "a majority deposes the CEO"), "pushout-open"));
        }
        if (co.striking()) {
            inv.setItem(13, item(Material.PAPER, "&fON STRIKE",
                    List.of("Strikers: " + co.strikers().size(),
                            "Demand: " + CompanyManager.money(manager().strikeDemand(co))), null));
            if (role != null && role.atLeast(Role.BOARD)) {
                inv.setItem(20, item(Material.EMERALD, "&aSettle the strike", null, "strike-settle"));
            }
            if (role == Role.CEO) {
                inv.setItem(22, item(Material.BARRIER, "&cFire the strikers", null, "strike-fire"));
            }
        } else if (role == Role.EMPLOYEE) {
            inv.setItem(13, item(Material.OAK_SIGN, "&eCall a strike",
                    List.of("Needs a majority of employees;",
                            "and a grievance (missed pay / no wage)"), "strike-call"));
        }
        // Collectivization vote (called by a Collective faction).
        if (role == Role.EMPLOYEE) {
            inv.setItem(15, item(Material.RED_BANNER, "&eCollectivization vote",
                    List.of("Only active if a Collective called one"), "collectivize-vote"));
        }
        if (role == Role.CEO) {
            inv.setItem(24, item(Material.TNT, "&cDisband the company", null, "disband"));
        }
        // 1.3.10 (audit S4): never a bare back-bar — a viewer with
        // no live governance business (e.g. a non-member subject, or
        // a board member with no vote, strike or pushout running)
        // gets told what this room is for instead of a blank grid.
        boolean any = false;
        for (int s = 0; s < 26; s++) {
            if (inv.getItem(s) != null) {
                any = true;
                break;
            }
        }
        if (!any) {
            inv.setItem(13, item(Material.PAPER, "&fNothing needs the board right now",
                    List.of("Pushouts, strike settlements and collectivization",
                            "votes appear here when they are live."), null));
        }
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenCandidates(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Pick the successor", 27);
        int slot = 10;
        for (UUID boardMember : co.board()) {
            inv.setItem(slot++, head(boardMember, "&f" + manager().playerName(boardMember),
                    List.of("Board member - click to name as successor"), "candidate:" + boardMember));
        }
        if (co.board().isEmpty()) {
            inv.setItem(13, item(Material.PAPER, "&fThe board is empty - appoint board members first", null, null));
        }
        backBar(inv, "open:governance");
        player.openInventory(inv);
    }

    // ---------- espionage hub ----------

    private void screenEspionage(Player player, MenuHolder holder) {
        Company co = own(player);
        Inventory inv = build(player, holder, "&6Espionage", 27);
        if (co != null && co.roleOf(player.getUniqueId()) == Role.CEO) {
            inv.setItem(11, item(Material.SPYGLASS, "&eTarget a rival company",
                    List.of("Intel and siphon missions"), "open:picker-spy"));
        }
        if (co != null && co.roleOf(player.getUniqueId()) == Role.EMPLOYEE) {
            inv.setItem(13, item(Material.ENDER_EYE, "&eBecome a mole",
                    List.of("Secretly report to another company's CEO.",
                            "Nobody is notified."), "open:picker-mole"));
        }
        if (manager().isMole(player.getUniqueId())) {
            inv.setItem(15, item(Material.BARRIER, "&cEnd mole service", null, "mole-end"));
        }
        if (co == null) {
            inv.setItem(13, item(Material.PAPER, "&fJoin a company to play the espionage game", null, null));
        } else if (co.roleOf(player.getUniqueId()) == Role.BOARD && !manager().isMole(player.getUniqueId())) {
            // 1.3.10 (audit S4): the board used to get a bare
            // back-bar here — the CEO orders missions and moles come
            // from the employee ranks; the board watches.
            inv.setItem(13, item(Material.PAPER, "&fThe board watches the espionage game",
                    List.of("The CEO orders intel and siphon missions;",
                            "moles are recruited from the employee ranks."), null));
        }
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- contracts ----------

    private String contractTitle(Contract ct) {
        return (ct.kind() == Contract.Kind.DELIVERY ? "📦 " : "🛠 ") + ct.description();
    }

    private List<String> contractLore(Contract ct) {
        List<String> lore = new ArrayList<>();
        lore.add("Poster: " + ct.posterName() + (ct.stateContract() ? " (state, " + ct.posterGov() + ")" : ""));
        if (ct.originTown() != null) {
            lore.add("Origin: " + ct.originLine());
        }
        // Section 22 (1.3.19): one board across both servers - the
        // origin-server tag says where the contract was posted, and
        // for a delivery contract viewed from the OTHER server it
        // says where the designated chest physically is.
        if (ct.originServer() != null) {
            lore.add("Posted on: " + ct.originServer());
            String here = manager().serverId();
            if (here != null && !here.equals(ct.originServer())
                    && ct.kind() == Contract.Kind.DELIVERY) {
                lore.add("Its delivery chest is on the " + ct.originServer()
                        + " server - travel there to deliver");
            }
        }
        lore.add("Reward: " + CompanyManager.money(ct.reward()));
        if (ct.kind() == Contract.Kind.DELIVERY) {
            lore.add("Deliver: " + ct.delivered() + "/" + ct.amount() + " × " + ct.item());
            if (ct.deliveryLine() != null) {
                lore.add("Deliver to: " + ct.deliveryLine());
            }
        }
        lore.add("State: " + ct.state());
        if (ct.giftDeclared()) {
            lore.add("GIFT-DECLARED (§71): payout waived - escrow refunds to the poster on completion");
        }
        long left = ct.expiresAt() - System.currentTimeMillis();
        lore.add("Expires in " + Math.max(0, left / 3_600_000) + "h");
        lore.add("ID: " + ct.id().toString().substring(0, 8));
        return lore;
    }

    private void screenContracts(Player player, MenuHolder holder) {
        manager().refreshContracts(); // the board renders the shared book, not the cache (22.2)
        Inventory inv = build(player, holder, "&6Contracts board", 54);
        List<Contract> all = new ArrayList<>(manager().contracts().values());
        all.sort((a, b) -> Long.compare(b.createdAt(), a.createdAt()));
        int slot = 0;
        for (Contract ct : pageSlice(all, holder)) {
            Material icon = ct.state() == Contract.State.OPEN ? Material.PAPER
                    : ct.state() == Contract.State.ACCEPTED ? Material.WRITABLE_BOOK : Material.MAP;
            inv.setItem(slot++, item(icon, "&f" + contractTitle(ct), contractLore(ct), "contract:" + ct.id()));
        }
        if (all.isEmpty()) {
            inv.setItem(22, item(Material.PAPER, "&fThe board is empty - post the first contract", null, null));
        }
        inv.setItem(48, item(Material.EMERALD, "&aPost a contract", null, "post-open"));
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenContract(Player player, MenuHolder holder) {
        Contract ct = holder.contractId == null ? null : manager().contracts().get(holder.contractId);
        if (ct == null) {
            open(player, holder("contracts", null));
            return;
        }
        manager().refreshContract(ct); // detail renders the fresh record (22.2)
        Inventory inv = build(player, holder, "&6Contract", 27);
        inv.setItem(4, item(Material.PAPER, "&f" + contractTitle(ct), contractLore(ct), null));
        Company co = own(player);
        boolean mine = co != null && co.id().equals(ct.acceptorCompany());
        boolean myAccept = ct.acceptorPlayer() != null && ct.acceptorPlayer().equals(player.getUniqueId());
        if (ct.state() == Contract.State.OPEN) {
            inv.setItem(11, item(Material.GREEN_WOOL, "&aAccept contract", null, "ct-accept:" + ct.id()));
            // §71 (1.3.14): the gift-flag twin of Accept — faction-posted
            // contracts only (the manager enforces CEO + company at
            // execution; the flag is irrevocable once set).
            if (ct.posterType() == Contract.PosterType.FACTION) {
                inv.setItem(17, item(Material.GOLD_INGOT, "&eAccept as GIFT (§71)",
                        List.of("CEO only, declared at acceptance, irrevocable",
                                "On completion the payout is waived and refunds to the poster"), "ct-accept-gift:" + ct.id()));
            }
        }
        if (ct.state() == Contract.State.ACCEPTED && (mine || myAccept)) {
            if (ct.kind() == Contract.Kind.DELIVERY) {
                inv.setItem(11, item(Material.CHEST, "&aDeliver items", List.of("Delivers what you carry"), "ct-deliver:" + ct.id()));
            } else {
                inv.setItem(11, item(Material.GREEN_WOOL, "&aMark work done", List.of("The poster must confirm"), "ct-done:" + ct.id()));
            }
        }
        // 1.3.10 (audit S3): Confirm and Cancel are the POSTER's
        // acts — rendered only for the poster. Cancel used to render
        // unconditionally, for every viewer and every state.
        boolean poster = manager().isContractPoster(player, ct);
        if (contractConfirmOffered(ct.state(), ct.completionRequested(), poster)) {
            inv.setItem(13, item(Material.EMERALD, "&aConfirm completion (poster)", null, "ct-confirm:" + ct.id()));
        }
        if (contractCancelOffered(ct.state(), poster)) {
            inv.setItem(15, item(Material.RED_WOOL, "&cCancel (poster only)", null, "ct-cancel:" + ct.id()));
        }
        backBar(inv, "open:contracts");
        player.openInventory(inv);
    }

    private void screenPost(Player player, MenuHolder holder) {
        ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
        Inventory inv = build(player, holder, "&6Post a contract", 27);
        inv.setItem(10, item(Material.PLAYER_HEAD, "&ePaying as: " + wz.posterType,
                List.of("Click to cycle: you / your company / your faction"), "wz-poster"));
        inv.setItem(11, item(Material.CHEST, "&eKind: " + wz.kind,
                List.of("DELIVERY = items, auto-checked", "SERVICE = work, poster confirms"), "wz-kind"));
        inv.setItem(12, item(Material.LEVER, "&eOpen to individuals: " + (wz.openToIndividuals ? "YES" : "NO"),
                null, "wz-open"));
        if (wz.kind == Contract.Kind.DELIVERY) {
            inv.setItem(13, item(Material.PAPER, "&eCargo: " + (wz.item == null ? "not set" : wz.amount + " × " + wz.item),
                    List.of("Click to set item and amount"), "wz-item"));
        }
        inv.setItem(14, item(Material.GOLD_INGOT, "&eReward: " + (wz.reward <= 0 ? "not set" : CompanyManager.money(wz.reward)),
                List.of("Click to set - held in escrow"), "wz-reward"));
        inv.setItem(15, item(Material.NAME_TAG, "&eDescription: " + (wz.description.isBlank() ? "not set" : wz.description),
                List.of("Click to set"), "wz-desc"));
        // 1.3.10 (audit S9): the POST button reflects readiness —
        // ready shows the live button; not ready shows what is
        // still missing (the wz-post click still explains, loudly).
        if (postReady(wz)) {
            inv.setItem(16, item(Material.EMERALD, "&aPOST CONTRACT", List.of("Escrow is charged immediately"), "wz-post"));
        } else {
            inv.setItem(16, item(Material.GRAY_DYE, "&7POST CONTRACT - not ready",
                    List.of("Still needed: " + String.join(", ", postMissing(wz))), "wz-post"));
        }
        backBar(inv, "open:contracts");
        player.openInventory(inv);
    }

    // ---------- generic company picker + rival + state + view ----------

    private void screenPicker(Player player, MenuHolder holder) {
        String title = switch (holder.purpose == null ? "" : holder.purpose) {
            case "state" -> "&6State actions - pick a company";
            case "spy" -> "&6Espionage - pick a target";
            case "mole" -> "&6Serve which company?";
            default -> "&6Companies";
        };
        Inventory inv = build(player, holder, title, 54);
        Company own = own(player);
        List<Company> all = new ArrayList<>(manager().companies().values());
        if (!pickerIncludesOwn(holder.purpose)) {
            all.removeIf(c -> own != null && c.id().equals(own.id()));
        }
        all.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
        int slot = 0;
        for (Company co : pageSlice(all, holder)) {
            List<String> lore = new ArrayList<>(List.of(
                    "CEO: " + manager().playerName(co.ceo()),
                    "Industry: " + (co.industry() == null ? "none" : co.industry()),
                    "Claims: " + co.claims().size() + " · Members: " + co.memberCount()));
            if (co.inDebt()) {
                lore.add("&cIN DEBT: " + CompanyManager.money(co.debt()) + " - buyout possible");
            }
            inv.setItem(slot++, item(Material.BOOK, "&f" + manager().displayNameOf(co), lore, "pick:" + co.id()));
        }
        if (all.isEmpty()) {
            inv.setItem(22, item(Material.PAPER, "&fNo companies to show", null, null));
        }
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenRival(Player player, MenuHolder holder) {
        Company target = subject(holder, player);
        Company mine = own(player);
        if (target == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Target: " + manager().displayNameOf(target), 27);
        inv.setItem(4, item(Material.BOOK, "&f" + manager().displayNameOf(target),
                List.of("CEO: " + manager().playerName(target.ceo()),
                        "Industry: " + (target.industry() == null ? "none" : target.industry()),
                        "Claims: " + target.claims().size()), null));
        if (mine != null && mine.roleOf(player.getUniqueId()) == Role.CEO) {
            inv.setItem(11, item(Material.SPYGLASS, "&eIntel mission",
                    List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.intel-cost", 100)),
                            "Fee paid to the target HQ faction (or its endowment fund)"), "intel:" + target.id()));
            inv.setItem(13, item(Material.GOLD_INGOT, "&eTreasury siphon",
                    List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.siphon-cost", 250)),
                            "Cost paid to the target HQ faction (or its endowment fund)",
                            "Steals " + plugin.getConfig().getDouble("espionage.siphon-percent", 10) + "% if it lands"), "siphon:" + target.id()));
        }
        if (target.inDebt()) {
            inv.setItem(15, item(Material.EMERALD, "&aBuy the debt - SEIZE (appoint a CEO)", null, "buyout-seize:" + target.id()));
            inv.setItem(16, item(Material.TNT, "&cBuy the debt - DISSOLVE", null, "buyout-dissolve:" + target.id()));
        }
        backBar(inv, "open:picker-spy");
        player.openInventory(inv);
    }

    private void screenStateTarget(Player player, MenuHolder holder) {
        Company target = subject(holder, player);
        if (target == null) {
            openHub(player);
            return;
        }
        FactionsHook.FactionInfo f = manager().factions() == null ? null : manager().factions().factionOf(player.getUniqueId());
        Inventory inv = build(player, holder, "&6State actions: " + manager().displayNameOf(target), 54);
        if (f == null) {
            inv.setItem(22, item(Material.PAPER, "&fYou are not in a faction - state actions need one", null, null));
            backBar(inv, "open:hub");
            player.openInventory(inv);
            return;
        }
        String gov = f.governmentId();
        boolean leader = player.getUniqueId().equals(f.leader());
        boolean officerPlus = f.rankLevelOfCaller() >= 2;
        List<String> header = new ArrayList<>(List.of(
                "Your faction: " + f.name() + " (" + gov + ")",
                "Your rank: " + factionRankLabel(f.rankLevelOfCaller()),
                "Tenancy granted: " + target.tenancyGrants().contains(f.id()),
                "Charter held: " + target.charters().contains(f.id()),
                "Operates in your land: " + target.claimLandlords().containsValue(f.id())));
        inv.setItem(4, item(Material.PAPER, "&f" + manager().displayNameOf(target), header, null));
        int slot = 19;
        if (officerPlus) {
            inv.setItem(slot++, item(Material.OAK_SIGN, "&eGrant tenancy", null, "st-tenancy-grant:" + target.id()));
            inv.setItem(slot++, item(Material.BARRIER, "&cRevoke tenancy (eviction)", null, "st-tenancy-revoke:" + target.id()));
            if (target.isBank()) {
                boolean guaranteed = f.id().equals(target.depositGuaranteeFaction());
                inv.setItem(slot++, item(Material.SHIELD, "&eGuarantee deposits (R8)",
                        List.of(guaranteed ? "Your faction already guarantees deposits at this bank"
                                        : "Your faction underwrites deposits here - attaches to your own charters only"),
                        "st-guarantee:" + target.id()));
            }
        } else {
            // The managers gate tenancy/guarantee at Officer+; the screen
            // says so instead of offering buttons that only error out.
            inv.setItem(slot++, item(Material.PAPER, "&7Tenancy & guarantees need Officer+ rank",
                    List.of("Your rank: " + factionRankLabel(f.rankLevelOfCaller())
                            + " - leadership acts stay with faction leadership"), null));
        }
        if (!com.argutus.companies.logic.CharterHistoryMath.charterless(gov)) {
            // SPEC 30: every charter-granting government offers the
            // grant; the first rent period is charged to the company.
            inv.setItem(slot++, item(Material.WRITABLE_BOOK, "&eGrant charter",
                    List.of("First rent " + CompanyManager.money(manager().charterRentFor(gov))
                                    + " charged to the company, paid to your treasury",
                            "Rent repeats; renewal negotiation follows (SPEC 30)"),
                    "st-charter-grant:" + target.id()));
            inv.setItem(slot++, item(Material.BARRIER, "&cRevoke charter",
                    com.argutus.companies.logic.CharterHistoryMath.irrevocable(gov)
                            ? List.of("A republic charter is irrevocable (SPEC 30)") : null,
                    "st-charter-revoke:" + target.id()));
            if (officerPlus && target.charters().contains(f.id())) {
                var terms = target.charterTerms().get(f.id());
                boolean farming = terms != null && terms.farmSharePercent() > 0;
                inv.setItem(slot++, item(Material.GOLD_INGOT,
                        farming ? "&eTax farm: " + terms.farmSharePercent() + "% held"
                                : "&eGrant tax farm",
                        List.of(farming
                                        ? "Ledger: collected " + CompanyManager.money(terms.farmCollected())
                                                + ", kept " + CompanyManager.money(terms.farmKept())
                                                + ", remitted " + CompanyManager.money(terms.farmRemitted())
                                        : "They keep the default share of taxes collected",
                                farming ? "Click to re-grant at the default share"
                                        : "through company paths and remit the rest to you"),
                        "st-farm-grant:" + target.id()));
                if (farming) {
                    inv.setItem(slot++, item(Material.BARRIER, "&cRevoke tax farm", null,
                            "st-farm-revoke:" + target.id()));
                }
            }
        }
        if ("monarchy".equals(gov) && leader) {
            inv.setItem(slot++, item(Material.GOLDEN_APPLE, "&eGrant monopoly", List.of("For the company's industry, expiring"), "st-monopoly:" + target.id()));
        }
        if ("theocracy".equals(gov)) {
            inv.setItem(slot++, item(Material.ENCHANTED_BOOK, "&eBless this company", null, "st-bless:" + target.id()));
            if (leader) {
                inv.setItem(slot++, item(Material.WITHER_ROSE, "&cToggle UNHOLY declaration", null, "st-unholy:" + target.id()));
            }
        }
        if ("feudal".equals(gov)) {
            inv.setItem(slot++, item(Material.IRON_CHESTPLATE, "&eTake as vassal company", null, "st-vassal:" + target.id()));
        }
        if ("junta".equals(gov) && leader) {
            inv.setItem(slot++, item(Material.IRON_SWORD, "&cRequisition claims", List.of("Seizes non-HQ claims in your land, compensated"), "st-requisition:" + target.id()));
        }
        if ("fascist".equals(gov) && leader) {
            inv.setItem(slot++, item(Material.TNT, "&4NATIONALIZE", List.of("Seizes the treasury and dissolves the company"), "st-nationalize:" + target.id()));
        }
        if ("collective".equals(gov) && leader) {
            inv.setItem(slot++, item(Material.RED_BANNER, "&cCall collectivization", List.of("The target's employees vote"), "st-collectivize:" + target.id()));
        }
        backBar(inv, "open:picker-state");
        player.openInventory(inv);
    }

    private void screenView(Player player, MenuHolder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6🏢 " + manager().displayNameOf(co), 27);
        // The browse view is text info's twin (pre-deploy NEW-3): the
        // same field set the text printer reports for the same company
        // — treasury, wage, debt and every conditional state line —
        // from the same reads.
        List<String> lore = new ArrayList<>(List.of(
                "CEO: " + manager().playerName(co.ceo()),
                "Members: " + co.memberCount() + " (board " + co.board().size()
                        + ", employees " + co.employees().size() + ")",
                "Industry: " + (co.industry() == null ? "none" : Industries.byId(co.industry()).display())
                        + " · Tier " + manager().tierOf(co),
                "Treasury: " + CompanyManager.money(co.treasury())
                        + " · Wage: " + CompanyManager.money(co.wage())
                        + (co.inDebt() ? " · &cDebt: " + CompanyManager.money(co.debt()) : ""),
                "Claims: " + co.claims().size() + "/" + manager().claimCap(co)
                        + " · HQ government: " + (manager().hqGovernment(co) == null
                        ? "wilderness" : manager().hqGovernment(co))));
        lore.addAll(stateLines(co));
        inv.setItem(13, item(Material.BOOK, "&f" + manager().displayNameOf(co), lore, null));
        backBar(inv, "open:picker-browse");
        player.openInventory(inv);
    }

    // ---------- action dispatch (all remaining button actions) ----------

    /** The holder a market screen acts for, from the holder's actor-mode word (self/company/faction). */
    private MarketMath.Holder marketHolder(Player player, MenuHolder holder) {
        String mode = holder.purpose == null ? "self" : holder.purpose;
        MarketMath.Holder h = market().resolveHolder(player, mode);
        return h != null ? h : new MarketMath.Holder(MarketMath.HolderType.PLAYER, player.getUniqueId());
    }

    /**
     * A chat prompt launched from a screen (GUI-flow fix wave
     * 1.3.10, audit L1): cancelling or letting it expire returns
     * the player to returnTo instead of stranding them in plain
     * chat — the Prompts layer runs the reopen as its onCancel.
     */
    private void askReturn(Player player, String question, MenuHolder returnTo,
                           java.util.function.Consumer<String> callback) {
        prompts.ask(player, question, callback,
                returnTo == null ? null : () -> open(player, returnTo));
    }

    private void reopen(Player player, MenuHolder returnTo) {
        if (returnTo != null) {
            open(player, returnTo);
        }
    }

    /**
     * Where a bank-loan screen's prompt/confirm exits land (tail fix
     * 1.3.11, re-audit S2): the exact parent holder the screen's own
     * Back returns to — the Loan book or the borrower page, its page
     * intact — never a fresh borrower page. A cold open (no parent)
     * keeps the historical borrower page. Pure; unit-pinned.
     */
    static MenuHolder loanReturn(MenuHolder loanHolder, UUID companyId) {
        if (loanHolder.parent != null) {
            return loanHolder.parent;
        }
        MenuHolder h = new MenuHolder("borrower");
        h.companyId = companyId;
        return h;
    }

    private void promptShares(Player player, String question, MenuHolder returnTo,
                              java.util.function.IntConsumer callback) {
        askReturn(player, question, returnTo, text -> {
            try {
                int v = Integer.parseInt(text.trim());
                if (v <= 0) {
                    manager().msg(player, "&cShare count must be positive.");
                    reopen(player, returnTo);
                    return;
                }
                callback.accept(v);
            } catch (NumberFormatException e) {
                manager().msg(player, "&cThat is not a whole number.");
                reopen(player, returnTo);
            }
        });
    }

    private void promptAmount(Player player, String question, MenuHolder returnTo,
                              java.util.function.DoubleConsumer callback) {
        promptAmount(player, question, false, returnTo, callback);
    }

    private void promptAmount(Player player, String question, boolean allowZero, MenuHolder returnTo,
                              java.util.function.DoubleConsumer callback) {
        askReturn(player, question, returnTo, text -> {
            try {
                double value = Double.parseDouble(text);
                if (!amountAccepted(value, allowZero)) {
                    manager().msg(player, allowZero ? "&cAmount cannot be negative." : "&cAmount must be positive.");
                    reopen(player, returnTo);
                    return;
                }
                callback.accept(value);
            } catch (NumberFormatException e) {
                manager().msg(player, "&cThat is not a number.");
                reopen(player, returnTo);
            }
        });
    }

    private Player online(String uuidText) {
        try {
            return Bukkit.getPlayer(UUID.fromString(uuidText));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Parse an action argument as a member record id (1.3.10, audit L2); null when malformed. */
    private static UUID uuidOrNull(String text) {
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException | NullPointerException e) {
            return null;
        }
    }

    /** The contract detail screen for a contract (1.3.10, audit S10 landing). */
    private static MenuHolder contractDetail(Contract ct) {
        MenuHolder h = new MenuHolder("contract");
        h.contractId = ct.id();
        return h;
    }

    private void dispatchAction(Player player, MenuHolder holder, String cmd, String arg, ClickType click) {
        Company co = subject(holder, player);
        switch (cmd) {
            case "company-towns" -> {
                // SPEC 27: CEO-only, judged fresh at the click (the
                // tile's enabled state is render-time). The town
                // surface itself is NPCs-side, reached through the
                // /company town forwarding leg.
                if (!manager().companyTownsEnabled()) {
                    manager().msg(player, "&c"
                            + com.argutus.companies.logic.CompanyTownMath.DISABLED_REFUSAL);
                    openHub(player);
                } else if (co == null || co.roleOf(player.getUniqueId()) != Role.CEO) {
                    manager().msg(player, "&cOnly the CEO administers company towns.");
                    openHub(player);
                } else {
                    player.closeInventory();
                    player.performCommand("company town list");
                }
            }
            case "charter-faction", "charter-town", "charter-gov",
                    "charter-secede", "charter-dissolve", "charter-proceed" -> {
                // SPEC 28: CEO-only, judged fresh at every click.
                if (!manager().companyCharterEnabled()) {
                    manager().msg(player, "&c"
                            + com.argutus.companies.logic.CompanyCharterMath.DISABLED_REFUSAL);
                    openHub(player);
                } else if (co == null || co.roleOf(player.getUniqueId()) != Role.CEO) {
                    manager().msg(player, "&cOnly the CEO can charter a sovereign faction.");
                    openHub(player);
                } else if (cmd.equals("charter-faction")) {
                    MenuHolder h = holder("charter", co);
                    h.parent = holder;
                    open(player, h);
                } else {
                    CharterWizard w = charterWizards.computeIfAbsent(
                            player.getUniqueId(), k -> new CharterWizard());
                    switch (cmd) {
                        case "charter-town" -> askReturn(player,
                                "Type the company town's name (or id) to charter:",
                                holder("charter", co), text -> {
                                    w.town = text == null ? null : text.trim();
                                    open(player, holder("charter", co));
                                });
                        case "charter-gov" -> {
                            if (manager().charterGovernments().contains(arg)) {
                                w.government = arg;
                            }
                            open(player, holder("charter", co));
                        }
                        case "charter-secede" -> {
                            w.secede = !w.secede;
                            open(player, holder("charter", co));
                        }
                        case "charter-dissolve" -> {
                            w.dissolve = !w.dissolve;
                            open(player, holder("charter", co));
                        }
                        case "charter-proceed" -> {
                            if (w.town == null || w.town.isBlank() || w.government == null) {
                                manager().msg(player,
                                        "&cChoose a town and a government first.");
                                open(player, holder("charter", co));
                            } else {
                                var parse = new com.argutus.companies.logic
                                        .CompanyCharterMath.Parse(w.town, w.government,
                                                w.secede, w.dissolve, true);
                                confirm(player, "Charter sovereign faction",
                                        com.argutus.companies.logic.CompanyCharterMath
                                                .confirmLines(manager().displayNameOf(co), parse, co.treasury()),
                                        () -> {
                                            for (String line : manager()
                                                    .charterFaction(player, co, parse)) {
                                                manager().msg(player, line);
                                            }
                                            charterWizards.remove(player.getUniqueId());
                                        },
                                        holder("hub", co));
                            }
                        }
                        default -> openHub(player);
                    }
                }
            }
            case "charter-history" -> {
                MenuHolder h = holder("charter-history", co);
                h.parent = holder;
                open(player, h);
            }
            case "ch-rent", "ch-token", "ch-renew-accept", "ch-renew-counter",
                    "ch-renew-relocate" -> {
                // SPEC 30: CEO-only, judged fresh at every click.
                MenuHolder backTo = holder("charter-history", co);
                if (co == null || co.roleOf(player.getUniqueId()) != Role.CEO) {
                    manager().msg(player, "&cOnly the CEO pays charter rent and negotiates renewal.");
                    open(player, backTo);
                } else {
                    UUID factionId = uuidOrNull(arg);
                    switch (cmd) {
                        case "ch-rent" -> {
                            manager().msg(player, manager().payCharterRentFor(player, co, factionId, false));
                            open(player, backTo);
                        }
                        case "ch-token" -> {
                            manager().msg(player, manager().payCharterRentFor(player, co, factionId, true));
                            open(player, backTo);
                        }
                        case "ch-renew-accept" -> {
                            manager().msg(player, manager().renewCharterFor(co, factionId, "accept"));
                            open(player, backTo);
                        }
                        case "ch-renew-counter" -> {
                            manager().msg(player, manager().renewCharterFor(co, factionId, "counter"));
                            open(player, backTo);
                        }
                        case "ch-renew-relocate" -> confirm(player, "Relocate: end the charter?",
                                List.of("The charter ends; an HQ in the sovereign's land",
                                        "must move within the grace period."),
                                () -> manager().msg(player,
                                        manager().renewCharterFor(co, factionId, "relocate")),
                                backTo);
                        default -> open(player, backTo);
                    }
                }
            }
            case "openbank" -> openBank(player);
            case "openmarket" -> {
                MenuHolder h = new MenuHolder("market");
                h.purpose = "self";
                open(player, h);
            }
            case "mk-open" -> {
                try {
                    MenuHolder h = new MenuHolder("market-company");
                    h.companyId = UUID.fromString(arg);
                    h.purpose = holder.purpose == null ? "self" : holder.purpose;
                    h.parent = holder;
                    open(player, h);
                } catch (IllegalArgumentException ignored) {
                }
            }
            case "mk-mode" -> {
                String cur = holder.purpose == null ? "self" : holder.purpose;
                holder.purpose = cur.equals("self") ? "company" : cur.equals("company") ? "faction" : "self";
                open(player, holder);
            }
            case "mk-buy", "mk-sell" -> {
                boolean buy = cmd.equals("mk-buy");
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                promptShares(player, "How many shares of " + manager().displayNameOf(co) + " to " + (buy ? "buy" : "sell")
                        + " (as " + market().holderName(mh) + ")? Type a whole number.", backTo, shares -> {
                    MarketListing l = market().listing(co);
                    double price = l == null ? 0 : l.lastPrice();
                    List<String> lines = new ArrayList<>();
                    lines.add((buy ? "Buy " : "Sell ") + shares + " shares of " + manager().displayNameOf(co));
                    lines.add("At the close price " + CompanyManager.money(price) + "/share");
                    if (buy) {
                        var quote = MarketMath.buyQuote(price, shares, market().cfg());
                        lines.add("You pay " + CompanyManager.money(quote.totalCost()));
                        lines.add(CompanyManager.money(quote.spread()) + " spread goes to the HQ faction treasury (or the company endowment fund)");
                    } else {
                        var quote = MarketMath.sellQuote(price, shares, market().cfg());
                        lines.add("You receive " + CompanyManager.money(quote.sellerReceives()));
                        lines.add(CompanyManager.money(quote.spread()) + " spread goes to the HQ faction treasury (or the company endowment fund)");
                    }
                    lines.add("Acting as: " + market().holderName(mh));
                    if (!buy) {
                        lines.add("Partial fills happen if the treasury cannot redeem in full.");
                    }
                    confirm(player, buy ? "Confirm purchase" : "Confirm sale", lines, () -> {
                        MarketManager.TradeResult r = buy ? market().buy(player, mh, co, shares)
                                : market().sell(player, mh, co, shares);
                        if (r.error() != null) {
                            result(player, r.error(), backTo);
                        } else {
                            manager().msg(player, "&aFilled " + r.filled() + " shares for "
                                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spread())
                                    + " spread to " + r.spreadRecipient() + ").");
                            open(player, backTo);
                        }
                    }, backTo);
                });
            }
            case "mk-short", "mk-cover" -> {
                boolean shorting = cmd.equals("mk-short");
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                promptShares(player, "How many shares of " + manager().displayNameOf(co) + " to "
                        + (shorting ? "short" : "cover") + " (as " + market().holderName(mh)
                        + ")? Type a whole number.", backTo, shares -> {
                    MarketListing l = market().listing(co);
                    double price = l == null ? 0 : l.lastPrice();
                    List<String> lines = new ArrayList<>();
                    lines.add((shorting ? "Short " : "Cover ") + shares + " shares of "
                            + manager().displayNameOf(co) + " at " + CompanyManager.money(price) + "/share");
                    lines.add(shorting
                            ? "Proceeds + initial margin sit in escrow; daily borrow fee; below maintenance at a close is liquidated."
                            : market().marginLine(mh, co));
                    lines.add("Acting as: " + market().holderName(mh));
                    confirm(player, shorting ? "Confirm short" : "Confirm cover", lines, () -> {
                        String auth = market().authorizeHolder(player, mh);
                        String error = auth != null ? auth
                                : shorting ? market().openShort(mh, co, shares)
                                : market().coverShort(mh, co, shares, false);
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-bondbuy", "mk-bondissue" -> {
                boolean issue = cmd.equals("mk-bondissue");
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                promptAmount(player, issue
                        ? "Face amount of bonds for " + manager().displayNameOf(co)
                                + " to issue at the credit-priced coupon?"
                        : "How much money of " + manager().displayNameOf(co) + " bonds to buy (as "
                                + market().holderName(mh) + ")?", backTo, amount -> {
                    List<String> lines = new ArrayList<>();
                    String bond = market().bondLine(co.id());
                    lines.add(bond.equals("none") ? "No live issue yet." : bond);
                    lines.add(issue
                            ? "Issue " + CompanyManager.money(amount) + " face; proceeds land as paper sells."
                            : "Buy up to " + CompanyManager.money(amount)
                                    + " of bonds; proceeds go to the issuer treasury.");
                    confirm(player, issue ? "Confirm bond issue" : "Confirm bond purchase", lines, () -> {
                        String error;
                        if (issue) {
                            error = co.roleOf(player.getUniqueId()) == Role.CEO
                                    ? market().issueBondDefaultTerms(co.id(), amount)
                                    : "Only the CEO issues company bonds.";
                        } else {
                            String auth = market().authorizeHolder(player, mh);
                            error = auth != null ? auth : market().buyBond(mh, co.id(), amount);
                        }
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-indexbuy", "mk-indexsell" -> {
                boolean buy = cmd.equals("mk-indexbuy");
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market");
                backTo.purpose = holder.purpose;
                promptAmount(player, "How much money of index units to " + (buy ? "buy" : "redeem")
                        + " (as " + market().holderName(mh) + ")?", backTo, amount -> {
                    List<String> lines = new ArrayList<>();
                    lines.add(market().indexLine());
                    lines.add((buy ? "Buy " : "Redeem ") + CompanyManager.money(amount)
                            + " of index units (management fee applies).");
                    lines.add(market().indexPositionLine(mh));
                    confirm(player, buy ? "Confirm index purchase" : "Confirm index redemption",
                            lines, () -> {
                                String auth = market().authorizeHolder(player, mh);
                                String error = auth != null ? auth
                                        : buy ? market().buyIndex(mh, amount)
                                        : market().sellIndex(mh, amount);
                                result(player, error, backTo);
                            }, backTo);
                });
            }
            case "mk-optcall", "mk-optput" -> {
                boolean call = cmd.equals("mk-optcall");
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                promptShares(player, "How many " + (call ? "call" : "put") + " contracts on "
                        + manager().displayNameOf(co) + " to buy (as "
                        + market().holderName(mh) + ")? Type a whole number.", backTo, contracts -> {
                    List<String> lines = new ArrayList<>();
                    lines.add(market().optionQuoteLine(co, call, contracts));
                    lines.add("Premium splits writer net / uniform HQ tax; expiry pays intrinsic from escrow.");
                    confirm(player, "Confirm option purchase", lines, () -> {
                        String auth = market().authorizeHolder(player, mh);
                        String error = auth != null ? auth
                                : market().buyOption(mh, co, call, contracts);
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-optwrite" -> {
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                askReturn(player, "Write options on " + manager().displayNameOf(co)
                        + " as " + market().holderName(mh)
                        + " - type: call|put <contracts> (escrow is drawn now).", backTo, text -> {
                    String[] parts = text.trim().toLowerCase().split("\\s+");
                    if (parts.length != 2 || (!parts[0].equals("call") && !parts[0].equals("put"))) {
                        manager().msg(player, "&cType: call|put <contracts>");
                        open(player, backTo);
                        return;
                    }
                    int contracts;
                    try {
                        contracts = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException e) {
                        manager().msg(player, "&cContract count must be a whole number.");
                        open(player, backTo);
                        return;
                    }
                    boolean call = parts[0].equals("call");
                    List<String> lines = new ArrayList<>();
                    lines.add(market().optionQuoteLine(co, call, contracts));
                    lines.add("Your escrow is drawn now; premium is priced at sale; unsold escrow returns at expiry.");
                    confirm(player, "Confirm option writing", lines, () -> {
                        String auth = market().authorizeHolder(player, mh);
                        String error = auth != null ? auth
                                : market().writeOption(mh, co, call, contracts);
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-future" -> {
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market");
                backTo.purpose = holder.purpose;
                askReturn(player, market().futuresLine() + " Type: long|short <wheat|iron|gold> <contracts> (as "
                        + market().holderName(mh) + ").", backTo, text -> {
                    String[] parts = text.trim().toLowerCase().split("\\s+");
                    if (parts.length != 3 || (!parts[0].equals("long") && !parts[0].equals("short"))) {
                        manager().msg(player, "&cType: long|short <wheat|iron|gold> <contracts>");
                        open(player, backTo);
                        return;
                    }
                    int contracts;
                    try {
                        contracts = Integer.parseInt(parts[2]);
                    } catch (NumberFormatException e) {
                        manager().msg(player, "&cContract count must be a whole number.");
                        open(player, backTo);
                        return;
                    }
                    boolean longSide = parts[0].equals("long");
                    String commodity = parts[1];
                    List<String> lines = new ArrayList<>();
                    lines.add(market().futuresLine());
                    lines.add("Open " + parts[0] + " " + contracts + " " + commodity
                            + " contract(s); margin escrowed, expiry cash-settles zero-sum.");
                    lines.add(market().futurePositionLine(mh));
                    confirm(player, "Confirm futures contract", lines, () -> {
                        String auth = market().authorizeHolder(player, mh);
                        String error = auth != null ? auth
                                : market().openFuture(mh, commodity, longSide, contracts);
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-proxy" -> {
                if (co == null) {
                    return;
                }
                MarketMath.Holder mh = marketHolder(player, holder);
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                askReturn(player, market().proxyLine(co.id())
                        + " Type: support | oppose | start | knight | pill | buyback <shares> (as "
                        + market().holderName(mh) + ").", backTo, text -> {
                    String[] parts = text.trim().toLowerCase().split("\\s+");
                    String verb = parts.length == 0 ? "" : parts[0];
                    List<String> lines = new ArrayList<>();
                    lines.add(market().proxyLine(co.id()));
                    lines.add("Action: " + text.trim() + " as " + market().holderName(mh));
                    confirm(player, "Confirm proxy action", lines, () -> {
                        String auth = market().authorizeHolder(player, mh);
                        String error;
                        if (auth != null) {
                            error = auth;
                        } else {
                            error = switch (verb) {
                                case "support" -> market().proxyVote(mh, co, true);
                                case "oppose" -> market().proxyVote(mh, co, false);
                                case "start" -> market().startProxyFight(mh, co, null);
                                case "knight" -> market().proxyWhiteKnight(mh, co);
                                case "pill" -> co.roleOf(player.getUniqueId()) == Role.CEO
                                        ? market().proxyDefensePill(co)
                                        : "Only the incumbent CEO fires the poison pill.";
                                case "buyback" -> {
                                    if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                                        yield "Only the incumbent CEO orders a proxy-defense buyback.";
                                    }
                                    int shares = 0;
                                    try {
                                        shares = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
                                    } catch (NumberFormatException ignored) {
                                    }
                                    yield shares > 0 ? market().proxyDefenseBuyback(co, shares)
                                            : "Type: buyback <shares>";
                                }
                                default -> "Type: support | oppose | start | knight | pill | buyback <shares>";
                            };
                        }
                        result(player, error, backTo);
                    }, backTo);
                });
            }
            case "mk-bankpanic" -> {
                MenuHolder backTo = new MenuHolder("market-company");
                if (co != null) {
                    backTo.companyId = co.id();
                }
                backTo.purpose = holder.purpose;
                List<String> lines = new ArrayList<>();
                if (co != null) {
                    lines.add(market().bankRunLine(co.id()));
                }
                lines.add("Withdraw ALL your deposits everywhere: paid where liquid, queued where frozen.");
                confirm(player, "Confirm panic withdrawal", lines, () -> {
                    String error = market().panicWithdraw(
                            com.argutus.companies.model.Loan.PartyType.PLAYER,
                            player.getUniqueId());
                    result(player, error, backTo);
                }, backTo);
            }
            case "mk-bankbailout" -> {
                if (co == null) {
                    return;
                }
                MenuHolder backTo = new MenuHolder("market-company");
                backTo.companyId = co.id();
                backTo.purpose = holder.purpose;
                List<String> lines = new ArrayList<>();
                lines.add(market().bankRunLine(co.id()));
                lines.add("Your faction treasury covers the full liquidity shortfall (leadership only).");
                confirm(player, "Confirm bank bailout", lines, () -> {
                    var faction = manager().factions() == null ? null
                            : manager().factions().factionOf(player.getUniqueId());
                    String error = faction == null || faction.rankLevelOfCaller() < 2
                            ? "Only faction leadership (Officer+) order a bailout."
                            : market().bailoutBank(faction.id(), co);
                    result(player, error, backTo);
                }, backTo);
            }
            case "mk-list" -> {
                if (co != null) {
                    MenuHolder backTo = new MenuHolder("market-company");
                    backTo.companyId = co.id();
                    backTo.purpose = holder.purpose;
                    confirm(player, "List " + manager().displayNameOf(co) + " on the stock market?",
                            List.of("You receive the founder allocation of shares.",
                                    "Any live equity pledge converts into escrowed shares.",
                                    "The price is set by the formula at each daily close - no one sets it by hand."),
                            () -> {
                                String err = market().listCompany(player, co);
                                result(player, err, backTo);
                            }, backTo);
                }
            }
            case "mk-delist" -> {
                if (co != null) {
                    MenuHolder backTo = new MenuHolder("market-company");
                    backTo.companyId = co.id();
                    backTo.purpose = holder.purpose;
                    // The SAME squeeze quote the text surface prints (19.12/F1).
                    MarketMath.SqueezeQuote sq = market().squeezeQuote(co);
                    List<String> lines = new ArrayList<>();
                    if (sq != null && sq.minorityShares() > 0) {
                        lines.add("SQUEEZE-OUT: force-buy " + sq.minorityShares() + " minority shares from "
                                + sq.holderCount() + " holder(s)");
                        lines.add("At the close price " + CompanyManager.money(sq.price()) + "/share");
                        lines.add("You pay " + CompanyManager.money(sq.totalCost())
                                + " from YOUR OWN balance (no spread - forced sellers get the full price)");
                        lines.add("Escrowed pledge shares are NOT bought out and survive delisting.");
                    } else {
                        lines.add("You hold every non-escrowed share yourself.");
                        lines.add("Escrowed pledge shares are unaffected.");
                    }
                    confirm(player, "Delist " + manager().displayNameOf(co) + "?", lines,
                            () -> {
                                String err = market().delistCompany(player, co);
                                result(player, err, backTo);
                            }, backTo);
                }
            }
            case "mk-dividend" -> {
                if (co != null) {
                    // Re-audit N-02: the CEO gate the text leg enforces at
                    // execution, checked here at the act — at dispatch and
                    // again inside the callback, before setPayoutRatio.
                    if (!dividendAllowed(co.roleOf(player.getUniqueId()))) {
                        manager().msg(player, "&cOnly the CEO sets the dividend policy.");
                        MenuHolder back = new MenuHolder("market-company");
                        back.companyId = co.id();
                        back.purpose = holder.purpose;
                        open(player, back);
                        return;
                    }
                    MenuHolder back = new MenuHolder("market-company");
                    back.companyId = co.id();
                    back.purpose = holder.purpose;
                    askReturn(player, "Dividend payout ratio for " + manager().displayNameOf(co)
                            + " (0 to 1 - the share of measured average daily profit paid out at each close):", back, text -> {
                        if (!dividendAllowed(co.roleOf(player.getUniqueId()))) {
                            manager().msg(player, "&cOnly the CEO sets the dividend policy.");
                            open(player, back);
                            return;
                        }
                        try {
                            double ratio = Double.parseDouble(text.trim());
                            MarketListing l = market().listing(co);
                            if (l == null || !l.listed()) {
                                manager().msg(player, "&c" + manager().displayNameOf(co) + " is not listed.");
                                open(player, back);
                                return;
                            }
                            l.setPayoutRatio(ratio);
                            market().save();
                            manager().msg(player, "&aPayout ratio set to " + l.payoutRatio() + ".");
                        } catch (NumberFormatException e) {
                            manager().msg(player, "&cThat is not a number.");
                        }
                        open(player, back);
                    });
                }
            }
            case "mk-control", "mk-board" -> {
                // 1.3.10 (audit S7): the nominee is picked in the
                // heads picker and the act confirmed, like invite and
                // the buyout appointee — no more name-in-chat with no
                // confirmation for a power act. The picker carries
                // the actor mode in its purpose (marketNomineePurpose).
                boolean control = cmd.equals("mk-control");
                if (co != null) {
                    MenuHolder h = holder("players", co);
                    h.purpose = marketNomineePurpose(control, holder.purpose);
                    h.parent = holder;
                    open(player, h);
                }
            }
            case "bk-app" -> {
                LoanApplication app = bank().applications().get(UUID.fromString(arg));
                if (app != null && co != null) {
                    switch (bankAppClick(player.isSneaking(), click)) {
                        // Tail fix (1.3.11, re-audit NEW-2): every exit
                        // from this screen — counter prompts and the
                        // approve/decline confirms alike — returns to
                        // THIS bank-apps holder, so an officer working
                        // page 2 of the queue stays on page 2.
                        case "decline" -> confirm(player, "Decline application " + app.shortId(),
                                List.of("Declines are recorded nowhere public."),
                                () -> {
                                    String err = bank().decline(player, app);
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    }
                                }, holder);
                        case "counter" -> promptAmount(player, "Counter-offer rate per day for application "
                                        + app.shortId() + " (clamped to the usury cap):", holder, rate ->
                                promptAmount(player, "Counter-offer term in days (1-"
                                        + bank().cfg().maxTermDays() + "):", holder, days -> {
                                    String err = bank().counter(player, app, rate, Math.max(1, (int) days));
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    } else {
                                        manager().msg(player, "&aCounter-offer sent on application " + app.shortId() + ".");
                                    }
                                    open(player, holder);
                                }));
                        default -> confirm(player, "Approve application " + app.shortId(),
                                List.of("Borrower: " + app.borrowerName(),
                                        "Total owed " + CompanyManager.money(BankMath.totalOwed(app.amount(), app.ratePerDay(), app.termDays())),
                                        "The borrower must still confirm the priced terms before anything signs."),
                                () -> {
                                    String err = bank().approve(player, app);
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    }
                                }, holder);
                    }
                }
            }
            case "bk-loan" -> {
                MenuHolder h = holder("bank-loan", co);
                h.loanId = UUID.fromString(arg);
                h.parent = holder;
                open(player, h);
            }
            case "bk-confirmapp" -> {
                LoanApplication app = bank().applications().get(UUID.fromString(arg));
                if (app != null) {
                    confirm(player, "Sign loan " + app.shortId(),
                            List.of("Principal " + CompanyManager.money(app.amount()),
                                    "TOTAL OWED " + CompanyManager.money(BankMath.totalOwed(app.amount(), app.ratePerDay(), app.termDays())),
                                    "Rate " + app.ratePerDay() + "/day over " + app.termDays() + " days - no compounding, no balloon",
                                    "Origination fee (to the bank): " + CompanyManager.money(BankMath.originationFee(app.amount(), bank().cfg())),
                                    "Collateral: " + app.collateralType()),
                            () -> {
                                String err = bank().confirmApplication(player, app);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder);
                }
            }
            case "bk-waive" -> {
                LoanApplication app = bank().applications().get(UUID.fromString(arg));
                if (app != null) {
                    confirm(player, "Record capital waiver " + app.shortId(),
                            List.of("R12: " + app.borrowerName() + " waives its capital-claim floor for THIS loan only.",
                                    "The act is recorded on the faction's permanent credit record and cannot be undone."),
                            () -> {
                                String err = bank().recordCapitalWaiver(player, app);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder);
                }
            }
            case "bk-prepay" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    // Tail fix (1.3.11, re-audit S2): the prompt returns
                    // where the loan screen's Back returns — the parent
                    // holder — not a fresh borrower page.
                    MenuHolder ret = loanReturn(holder, co == null ? null : co.id());
                    promptAmount(player, "Prepay how much on loan " + l.shortId() + "?", ret, amount ->
                            result(player, bank().prepay(player, l, amount), ret));
                }
            }
            case "bk-cure" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    // Tail fix (1.3.11, re-audit S2): same parent-aware
                    // return as bk-prepay, via the confirm's back holder.
                    confirm(player, "Cure loan " + l.shortId(),
                            List.of("Cure cost: " + CompanyManager.money(BankMath.cureAmount(l.missedAmount(), l.penaltyAccrued()))),
                            () -> {
                                String err = bank().cure(player, l);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, loanReturn(holder, co == null ? null : co.id()));
                }
            }
            case "bk-forgive" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    // §71 (1.3.14): the write-off twin of the text
                    // forgive verb — one manager act, confirmed first
                    // (forgiveness is one-way), returning through
                    // loanReturn like bk-cure.
                    MenuHolder ret = loanReturn(holder, co == null ? null : co.id());
                    confirm(player, "Forgive loan " + l.shortId() + " (§71 gift)",
                            List.of("Forgives the outstanding " + CompanyManager.money(
                                            DonationMath.writeOffValue(l.totalOwedLocked(), l.paidTotal())),
                                    "owed by " + l.borrowerName() + " - the debt dies, the gift books"),
                            () -> {
                                String err = bank().forgiveLoan(player, l);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, ret);
                }
            }
            case "bk-sell" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    // Audit fix (1.3.12, shipped-code audit NEW-2): the
                    // sale's exits follow bk-prepay / bk-cure /
                    // bk-execute through loanReturn — the loan
                    // screen's exact parent holder (Loan book or
                    // borrower page, page intact) — not a fresh
                    // bank-book holder, which landed an officer who
                    // opened the loan from the book's page N on page
                    // 1, and a borrower-page user on the book at all.
                    // The prompt's cancel return follows the same
                    // holder, as bk-execute's askReturn does.
                    MenuHolder ret = loanReturn(holder, co == null ? null : co.id());
                    askReturn(player, "Buyer bank name, then price (e.g. 'First Bank 4500'):", ret, text -> {
                        int cut = text.lastIndexOf(' ');
                        if (cut < 1) {
                            manager().msg(player, "&cFormat: <bank name> <price>");
                            open(player, ret);
                            return;
                        }
                        List<Company> buyerMatches = typedCompanyMatches(player, text.substring(0, cut).trim());
                        Company buyer = buyerMatches.size() == 1 ? buyerMatches.get(0) : null;
                        try {
                            double price = Double.parseDouble(text.substring(cut + 1).trim());
                            if (buyer == null) {
                                if (buyerMatches.isEmpty()) {
                                    manager().msg(player, "&cNo company with that name.");
                                }
                            } else {
                                String err = bank().sellLoan(player, l, buyer, price);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }
                        } catch (NumberFormatException e) {
                            manager().msg(player, "&cPrice must be a number.");
                        }
                        open(player, ret);
                    });
                }
            }
            case "bk-execute" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    // Tail fix (1.3.11, re-audit S2): the loan detail's
                    // third hardcoded-borrower exit follows prepay/cure
                    // to the parent holder.
                    MenuHolder ret = loanReturn(holder, co == null ? null : co.id());
                    askReturn(player, "Name the player to install as CEO (court order required):", ret, name -> {
                        Player target = Bukkit.getPlayerExact(name.trim());
                        if (target == null) {
                            manager().msg(player, "&cThat player is not online.");
                        } else {
                            String err = bank().executeEquityPushout(player, l, target);
                            if (err != null) {
                                manager().msg(player, "&c" + err);
                            }
                        }
                        open(player, ret);
                    });
                }
            }
            case "bk-setrate" -> {
                if (co != null) {
                    promptAmount(player, "New deposit rate per day (e.g. 0.001):", holder("bank", co), amount ->
                            result(player, bank().setDepositRate(player, co, amount), holder("bank", co)));
                }
            }
            case "bk-micro-toggle" -> {
                if (co != null) {
                    co.setMicroloansEnabled(!co.microloansEnabled());
                    manager().save();
                    open(player, holder("bank", co));
                }
            }
            case "bk-credit-ask" -> askReturn(player, "Credit lookup - type a player, company or faction name:", holder("bank", co), name -> {
                // Same resolver and same fields as the text leg (bank credit):
                // player, then company, then faction; lockout + outstanding debt.
                String query = name.trim();
                Player tp = Bukkit.getPlayerExact(query);
                // Pin 18: the company leg resolves through nameMatches
                // (typedCompanyMatches) - an ambiguous company name
                // refuses here, it does NOT fall through to the
                // faction leg, exactly as the text leg refuses.
                List<Company> coMatches = tp == null ? typedCompanyMatches(player, query) : List.of();
                Company target = coMatches.size() == 1 ? coMatches.get(0) : null;
                boolean companyAmbiguous = coMatches.size() > 1;
                FactionsHook.FactionInfo fac = companyAmbiguous || manager().factions() == null ? null
                        : manager().factions().byName(query, null);
                Loan.PartyType type = null;
                UUID id = null;
                String label = query;
                double arrears = 0;
                if (tp != null) {
                    type = Loan.PartyType.PLAYER;
                    id = tp.getUniqueId();
                    label = tp.getName();
                } else if (target != null) {
                    type = Loan.PartyType.COMPANY;
                    id = target.id();
                    label = manager().displayNameOf(target);
                    arrears = target.debt();
                } else if (fac != null) {
                    type = Loan.PartyType.FACTION;
                    id = fac.id();
                    label = fac.name();
                }
                if (type == null) {
                    if (!companyAmbiguous) {
                        manager().msg(player, "&cNo player, company or faction named " + query + ".");
                    }
                } else {
                    List<CreditEntry> es = bank().creditOf(type, id);
                    manager().msg(player, "Credit record for " + label + " (" + es.size() + " entries, permanent):");
                    manager().msg(player, "Lockout: " + bank().lockedOut(type, id) + " · Outstanding debt (18.14): "
                            + CompanyManager.money(bank().outstandingDebtOf(type, id, arrears)));
                    for (CreditEntry e : es) {
                        manager().msg(player, " - " + e.kind() + " · " + e.detail()
                                + (e.outstandingDefault() > 0 ? " · outstanding " + CompanyManager.money(e.outstandingDefault()) : ""));
                    }
                }
                open(player, holder("bank", co));
            });
            case "bk-mycredit" -> {
                MenuHolder h = holder("bank-credit", co);
                h.parent = holder;
                open(player, h);
            }
            // Tail fix (1.3.11, re-audit NEW-2): the borrower screen's
            // own prompt returns to THIS borrower holder (loans page
            // and confirmations sub-page intact), not a fresh one.
            case "bk-deposit-pick" -> askReturn(player, "Type: <bank name> deposit <amount>  OR  <bank name> withdraw <amount>:", holder, text -> {
                String[] parts = text.trim().split("\\s+");
                if (parts.length >= 3) {
                    String verb = parts[parts.length - 2].toLowerCase();
                    try {
                        double amount = Double.parseDouble(parts[parts.length - 1]);
                        String bankName = String.join(" ", java.util.Arrays.copyOfRange(parts, 0, parts.length - 2));
                        List<Company> bankMatches = typedCompanyMatches(player, bankName);
                        Company bankCo = bankMatches.size() == 1 ? bankMatches.get(0) : null;
                        if (bankCo == null) {
                            if (bankMatches.isEmpty()) {
                                manager().msg(player, "&cNo company named " + bankName + ".");
                            }
                        } else if (verb.equals("deposit")) {
                            manager().msg(player, "&eDeposits are LIABILITIES of the bank, not escrow. No insurance unless the chartering faction guarantees it (R8).");
                            String err = bank().depositTo(player, bankCo, amount);
                            if (err != null) {
                                manager().msg(player, "&c" + err);
                            }
                        } else if (verb.equals("withdraw")) {
                            String err = bank().withdrawFrom(player, bankCo, amount);
                            if (err != null) {
                                manager().msg(player, "&c" + err);
                            }
                        } else {
                            manager().msg(player, "&cUse deposit or withdraw.");
                        }
                    } catch (NumberFormatException e) {
                        manager().msg(player, "&cAmount must be a number.");
                    }
                } else {
                    manager().msg(player, "&cFormat: <bank name> deposit|withdraw <amount>");
                }
                open(player, holder);
            });
            // Tail fix (1.3.11, re-audit NEW-2): the wizard's exits —
            // bank pick and every field prompt — reopen THIS holder,
            // so the bank-picker page survives the round trip instead
            // of resetting to page 1 on a fresh holder.
            case "bk-pickbank" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                w.bankId = UUID.fromString(arg);
                open(player, holder);
            }
            case "bk-wz-amount" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Loan amount:", holder, amount -> {
                    w.amount = amount;
                    open(player, holder);
                });
            }
            case "bk-wz-days" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Term in days (1-90):", holder, amount -> {
                    w.days = Math.max(1, (int) amount);
                    open(player, holder);
                });
            }
            case "bk-wz-rate" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Requested rate per day (clamped to the usury cap):", holder, amount -> {
                    w.rate = amount;
                    open(player, holder);
                });
            }
            case "bk-wz-collateral" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                w.collateral = switch (w.collateral) {
                    case NONE -> Loan.CollateralType.CLAIM;
                    case CLAIM -> Loan.CollateralType.ITEM;
                    case ITEM -> Loan.CollateralType.EQUITY;
                    case EQUITY -> Loan.CollateralType.REVENUE;
                    case REVENUE -> Loan.CollateralType.NONE;
                };
                if (w.collateral == Loan.CollateralType.EQUITY) {
                    promptAmount(player, "Equity pledge percent (e.g. 30):", holder, amount -> {
                        w.equityPct = amount;
                        open(player, holder);
                    });
                } else if (w.collateral == Loan.CollateralType.CLAIM || w.collateral == Loan.CollateralType.ITEM
                        || w.collateral == Loan.CollateralType.REVENUE) {
                    askReturn(player, "Collateral reference (claim key / vault item note / revenue stream; sovereign capital = 'capital:<key>'):", holder, text -> {
                        w.collateralRef = text;
                        open(player, holder);
                    });
                } else {
                    open(player, holder);
                }
            }
            case "bk-wz-purpose" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                askReturn(player, "Purpose tag (shown on the credit record):", holder, text -> {
                    w.purpose = text;
                    open(player, holder);
                });
            }
            case "bk-wz-borrower" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                w.borrower = switch (w.borrower) {
                    case PLAYER -> Loan.PartyType.COMPANY;
                    case COMPANY -> Loan.PartyType.FACTION;
                    case FACTION -> Loan.PartyType.CITIZEN;
                    case CITIZEN -> Loan.PartyType.PLAYER;
                };
                open(player, holder);
            }
            case "bk-wz-submit" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                Company bankCo = w.bankId == null ? null : manager().byId(w.bankId);
                if (bankCo != null) {
                    UUID borrowerId = player.getUniqueId();
                    String err = null;
                    switch (w.borrower) {
                        case PLAYER, CITIZEN -> borrowerId = player.getUniqueId();
                        case COMPANY -> {
                            if (co == null) {
                                err = "You hold no company to borrow for.";
                            } else {
                                borrowerId = co.id();
                            }
                        }
                        case FACTION -> {
                            var f = manager().factions() == null ? null : manager().factions().factionOf(player.getUniqueId());
                            if (f == null) {
                                err = "You are not in a faction.";
                            } else {
                                borrowerId = f.id();
                                err = bank().directorOverspendError(borrowerId, w.amount, w.days, w.purpose, false, false);
                            }
                        }
                    }
                    if (err == null) {
                        err = bank().apply(player, bankCo, w.borrower, borrowerId,
                                w.amount, w.rate, w.days, w.collateral, w.collateralRef, w.equityPct, w.purpose);
                    }
                    if (err != null) {
                        manager().msg(player, "&c" + err);
                    } else {
                        manager().msg(player, "Application sent to " + manager().displayNameOf(bankCo) + ".");
                        bankWizards.remove(player.getUniqueId());
                    }
                }
                open(player, holder("borrower", co));
            }
            case "create" -> askReturn(player, "Type the name of your new company in chat:", holder("hub", null), name -> {
                String err = manager().createCompany(player, name);
                if (err != null) {
                    manager().msg(player, "&c" + err);
                } else {
                    manager().msg(player, "Company founded! Claim your first chunk from the Land menu to set the HQ.");
                }
                openHub(player);
            });
            case "accept-invite" -> result(player, manager().acceptInvite(player), holder("hub", null));
            case "storage" -> {
                if (co == null) {
                    openHub(player);
                } else {
                    manager().openStorage(player, co);
                }
            }
            case "sell" -> {
                if (co != null) {
                    manager().msg(player, manager().sellIndustryGoods(player, co));
                }
                openHub(player);
            }
            case "home" -> {
                if (co != null) {
                    String err = manager().homeTeleport(player, co);
                    if (err != null) {
                        result(player, err, holder("hub", null));
                    } else {
                        player.closeInventory();
                    }
                }
            }
            case "leave" -> confirm(player, "Leave " + (co == null ? "the company" : manager().displayNameOf(co)),
                    List.of("You give up your role and access."),
                    () -> {
                        String err = manager().leave(player);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, holder("hub", null));
            case "member" -> {
                MenuHolder h = holder("member", co);
                h.memberId = UUID.fromString(arg);
                h.parent = holder;
                open(player, h);
            }
            case "promote" -> {
                // 1.3.10 (audit L2): member actions run on the
                // RECORD (the manager's UUID overloads) — an offline
                // member is appointed exactly like an online one,
                // never a silent no-op behind an online-only check.
                UUID targetId = uuidOrNull(arg);
                if (co != null && targetId != null) {
                    result(player, manager().boardAdd(player, co, targetId), holder("members", co));
                }
            }
            case "demote" -> {
                UUID targetId = uuidOrNull(arg);
                if (co != null && targetId != null) {
                    result(player, manager().boardRemove(player, co, targetId), holder("members", co));
                }
            }
            case "fire" -> {
                UUID targetId = uuidOrNull(arg);
                if (co != null && targetId != null) {
                    confirm(player, "Fire " + manager().playerName(targetId),
                            List.of("Removes them from " + manager().displayNameOf(co) + ".",
                                    "Strikers fired this way cannot rejoin for a while."),
                            () -> {
                                String err = manager().fire(player, co, targetId);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("members", co));
                }
            }
            case "invite-open" -> {
                MenuHolder h = holder("players", co);
                h.purpose = "invite";
                h.parent = holder;
                open(player, h);
            }
            case "player" -> {
                Player target = online(arg);
                String[] nominee = marketNominee(holder.purpose);
                if (target == null) {
                    openHub(player);
                } else if (nominee != null && co != null) {
                    // 1.3.10 (audit S7): market control / board-seat
                    // nominee, picked in the heads picker — the act
                    // itself goes through the shared confirm screen,
                    // like every other power act in this plugin.
                    boolean control = "control".equals(nominee[0]);
                    MarketMath.Holder mh = market().resolveHolder(player, nominee[1]);
                    if (mh == null) {
                        mh = new MarketMath.Holder(MarketMath.HolderType.PLAYER, player.getUniqueId());
                    }
                    MarketMath.Holder mhF = mh;
                    MenuHolder backTo = new MenuHolder("market-company");
                    backTo.companyId = co.id();
                    backTo.purpose = nominee[1];
                    List<String> lines = control
                            ? List.of(target.getName() + " becomes CEO of " + manager().displayNameOf(co) + "; the old CEO drops to employee.",
                                    "Your stake as " + market().holderName(mhF) + " must qualify: >50% held through a full close.")
                            : List.of(target.getName() + " takes a board seat at " + manager().displayNameOf(co) + ".",
                                    "Needs a " + market().cfg().boardSeatPercent() + "% stake held by " + market().holderName(mhF) + ".");
                    confirm(player, control ? "Exercise control over " + manager().displayNameOf(co)
                                    : "Claim a board seat at " + manager().displayNameOf(co), lines,
                            () -> {
                                String err = control ? market().exerciseControl(player, mhF, co, target)
                                        : market().claimBoardSeat(player, mhF, co, target);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, backTo);
                } else if ("invite".equals(holder.purpose) && co != null) {
                    result(player, manager().invite(player, co, target), holder("members", co));
                } else if ("appointee".equals(holder.purpose) && co != null) {
                    confirm(player, "Seize " + manager().displayNameOf(co) + " via debt buyout",
                            List.of("Pays the full debt: " + CompanyManager.money(co.debt()),
                                    target.getName() + " becomes CEO; the old CEO drops to employee."),
                            () -> {
                                String err = manager().debtBuyout(player, co, "seize", target);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("hub", null));
                }
            }
            case "deposit" -> {
                if (co != null) {
                    promptAmount(player, "How much do you deposit into " + manager().displayNameOf(co) + "?", holder("treasury", co), amount ->
                            result(player, manager().depositToTreasury(player, co, amount), holder("treasury", co)));
                }
            }
            case "withdraw" -> {
                if (co != null) {
                    promptAmount(player, "How much do you withdraw from " + manager().displayNameOf(co) + "?", holder("treasury", co), amount ->
                            result(player, manager().withdrawFromTreasury(player, co, amount), holder("treasury", co)));
                }
            }
            case "wage" -> {
                if (co != null) {
                    // Re-audit N-01: the BOARD+ gate the text leg enforces
                    // at execution, checked here at the act — at dispatch
                    // and again inside the callback, where setWage runs.
                    if (!wageAllowed(co.roleOf(player.getUniqueId()))) {
                        manager().msg(player, "&cOnly the CEO and board set wages.");
                        open(player, holder("treasury", co));
                        return;
                    }
                    promptAmount(player, "New payday wage per member (0 disables payday):", true, holder("treasury", co), amount -> {
                        if (!wageAllowed(co.roleOf(player.getUniqueId()))) {
                            manager().msg(player, "&cOnly the CEO and board set wages.");
                            open(player, holder("treasury", co));
                            return;
                        }
                        if (manager().sharedRefusalOrNull() != null) {
                            // The wage lives on the shared record: refused degraded (20.10).
                            manager().msg(player, "&c" + manager().sharedRefusalOrNull());
                            open(player, holder("treasury", co));
                            return;
                        }
                        manager().refreshCompany(co);
                        co.setWage(amount);
                        manager().save();
                        manager().msg(player, "Payday wage set to " + CompanyManager.money(amount) + " per member.");
                        open(player, holder("treasury", co));
                    });
                }
            }
            case "debt-pay" -> {
                if (co != null) {
                    promptAmount(player, "How much debt do you pay off?", holder("treasury", co), amount ->
                            result(player, manager().debtPay(player, co, amount), holder("treasury", co)));
                }
            }
            case "debt-pay-all" -> {
                if (co != null) {
                    result(player, manager().debtPay(player, co, co.debt()), holder("treasury", co));
                }
            }
            case "claim" -> {
                if (co != null) {
                    result(player, manager().claim(player, co), holder("land", co));
                }
            }
            case "unclaim" -> {
                if (co != null) {
                    result(player, manager().unclaim(player, co), holder("land", co));
                }
            }
            case "sethq" -> {
                if (co != null) {
                    result(player, manager().setHq(player, co), holder("land", co));
                }
            }
            case "sethome" -> {
                if (co != null) {
                    result(player, manager().setHome(player, co), holder("land", co));
                }
            }
            case "industry" -> {
                if (co != null) {
                    result(player, manager().setIndustry(player, co, arg), holder("industry", co));
                }
            }
            case "pushout-open" -> open(player, holder("candidates", co));
            case "candidate" -> {
                // 1.3.10 (audit L2): the successor is named by record
                // too — a board member need not be online to be named.
                UUID targetId = uuidOrNull(arg);
                if (co != null && targetId != null) {
                    confirm(player, "Push out the CEO of " + manager().displayNameOf(co),
                            List.of(manager().playerName(targetId) + " takes the chair if a majority of the board votes yes.",
                                    "The CEO drops to employee."),
                            () -> {
                                String err = manager().pushoutCall(player, co, targetId);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("governance", co));
                }
            }
            case "pushout-vote" -> {
                if (co != null) {
                    result(player, manager().pushoutVote(player, co), holder("governance", co));
                }
            }
            case "strike-call" -> {
                if (co != null) {
                    result(player, manager().strikeCall(player, co), holder("governance", co));
                }
            }
            case "strike-settle" -> {
                if (co != null) {
                    confirm(player, "Settle the strike at " + manager().displayNameOf(co),
                            List.of("Pays the demand: " + CompanyManager.money(manager().strikeDemand(co)),
                                    "from the company treasury, split among the strikers."),
                            () -> {
                                String err = manager().strikeSettle(player, co);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("governance", co));
                }
            }
            case "strike-fire" -> {
                if (co != null) {
                    confirm(player, "Fire the strikers at " + manager().displayNameOf(co),
                            List.of("All striking employees are removed",
                                    "and cannot rejoin for " + plugin.getConfig().getLong("strike.rejoin-cooldown-days", 7) + " days."),
                            () -> {
                                String err = manager().strikeFire(player, co);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("governance", co));
                }
            }
            case "collectivize-vote" -> {
                if (co != null) {
                    result(player, manager().collectivizeVote(player, co), holder("governance", co));
                }
            }
            case "disband" -> {
                if (co != null) {
                    // Pre-deploy NEW-1: the CEO gate the text leg enforces
                    // at execution, checked here at the act — at dispatch
                    // and again inside the confirm callback, where the
                    // manager's gated disband runs.
                    if (!disbandAllowed(co.roleOf(player.getUniqueId()))) {
                        manager().msg(player, "&cOnly the CEO can disband the company.");
                    } else {
                        confirm(player, "DISBAND " + manager().displayNameOf(co),
                                List.of("The company, its claims and its treasury are gone.",
                                        "Escrow on its open contracts is lost."),
                                () -> {
                                    String err = manager().disbandByCeo(player, co);
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    }
                                },
                                holder("hub", null));
                    }
                }
            }
            case "pick" -> {
                Company target = manager().byId(UUID.fromString(arg));
                if (target == null) {
                    openHub(player);
                } else if ("state".equals(holder.purpose)) {
                    MenuHolder h = holder("state-target", target);
                    h.parent = holder;
                    open(player, h);
                } else if ("spy".equals(holder.purpose)) {
                    MenuHolder h = holder("rival", target);
                    h.parent = holder;
                    open(player, h);
                } else if ("mole".equals(holder.purpose)) {
                    confirm(player, "Become a mole for " + manager().displayNameOf(target),
                            List.of("You stay an employee of your current company,",
                                    "but secretly report its treasury to " + manager().displayNameOf(target) + "'s CEO.",
                                    "Nobody is notified."),
                            () -> {
                                String err = manager().moleRegister(player, target);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                } else {
                                    manager().msg(player, "You are now a mole. Say nothing.");
                                }
                            }, holder("hub", null));
                } else {
                    MenuHolder h = holder("view", target);
                    h.parent = holder;
                    open(player, h);
                }
            }
            case "intel" -> {
                Company mine = own(player);
                Company target = manager().byId(UUID.fromString(arg));
                if (mine != null && target != null) {
                    confirm(player, "Intel mission on " + manager().displayNameOf(target),
                            List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.intel-cost", 100)),
                                    "from your treasury. Attribution is possible."),
                            () -> manager().msg(player, manager().spyIntel(player, mine, target)),
                            holder("rival", target));
                }
            }
            case "siphon" -> {
                Company mine = own(player);
                Company target = manager().byId(UUID.fromString(arg));
                if (mine != null && target != null) {
                    confirm(player, "Siphon " + manager().displayNameOf(target),
                            List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.siphon-cost", 250)),
                                    "Steals a cut of their treasury if it lands.",
                                    "Failure - or even success - may expose you."),
                            () -> manager().msg(player, manager().spySiphon(player, mine, target)),
                            holder("rival", target));
                }
            }
            case "buyout-seize" -> {
                Company target = manager().byId(UUID.fromString(arg));
                if (target != null) {
                    MenuHolder h = holder("players", target);
                    h.purpose = "appointee";
                    h.parent = holder;
                    open(player, h);
                }
            }
            case "buyout-dissolve" -> {
                Company target = manager().byId(UUID.fromString(arg));
                if (target != null) {
                    confirm(player, "Dissolve " + manager().displayNameOf(target) + " via debt buyout",
                            List.of("Pays the full debt: " + CompanyManager.money(target.debt()),
                                    "Claims lapse; remaining assets transfer to you."),
                            () -> {
                                String err = manager().debtBuyout(player, target, "dissolve", null);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("hub", null));
                }
            }
            case "mole-end" -> {
                manager().moleRemove(player.getUniqueId());
                manager().save();
                manager().msg(player, "Mole service ended.");
                openHub(player);
            }
            case "contract" -> {
                MenuHolder h = new MenuHolder("contract");
                h.contractId = UUID.fromString(arg);
                h.parent = holder;
                open(player, h);
            }
            case "ct-accept" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    // 1.3.10 (audit S10): every contract act lands on
                    // the contract DETAIL, like ct-deliver always did.
                    result(player, manager().acceptContract(player, ct), contractDetail(ct));
                }
            }
            case "ct-accept-gift" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    // §71 (1.3.14): the gift-flag twin of ct-accept —
                    // same manager path with the flag set; irrevocable,
                    // so it confirms first like the other one-way acts.
                    confirm(player, "Accept as GIFT (§71)",
                            List.of("The " + CompanyManager.money(ct.reward()) + " payout is WAIVED",
                                    "On completion the escrow refunds to " + ct.posterName(),
                                    "Declared at acceptance - this cannot be undone"),
                            () -> {
                                String err = manager().acceptContract(player, ct, true);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, contractDetail(ct));
                }
            }
            case "ct-deliver" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    String err = manager().deliverContract(player, ct);
                    if (err != null) {
                        manager().msg(player, "&c" + err);
                    } else {
                        manager().msg(player, "Delivered. Progress: " + ct.delivered() + "/" + ct.amount() + ". " + manager().depositJurisdictionLine(ct));
                    }
                    open(player, contractDetail(ct));
                }
            }
            case "ct-done" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    result(player, manager().requestCompletion(player, ct), contractDetail(ct));
                }
            }
            case "ct-confirm" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    result(player, manager().confirmContract(player, ct), contractDetail(ct));
                }
            }
            case "ct-cancel" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    confirm(player, "Cancel this contract",
                            List.of("Escrow (" + CompanyManager.money(ct.reward()) + ") refunds to the poster."),
                            () -> {
                                String err = manager().cancelContract(player, ct);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("contracts", null));
                }
            }
            case "post-open" -> {
                wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                MenuHolder h = holder("post", null);
                h.parent = holder;
                open(player, h);
            }
            case "wz-poster" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                // 1.3.10 (audit S9): the cycle lands only on poster
                // types this player actually has — COMPANY without a
                // company and FACTION without a faction are skipped,
                // not discovered at post time.
                boolean hasFaction = manager().factions() != null
                        && manager().factions().factionOf(player.getUniqueId()) != null;
                wz.posterType = nextPosterType(wz.posterType, own(player) != null, hasFaction);
                open(player, holder("post", null));
            }
            case "wz-kind" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                wz.kind = wz.kind == Contract.Kind.DELIVERY ? Contract.Kind.SERVICE : Contract.Kind.DELIVERY;
                open(player, holder("post", null));
            }
            case "wz-open" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                wz.openToIndividuals = !wz.openToIndividuals;
                open(player, holder("post", null));
            }
            case "wz-item" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                askReturn(player, "Material to deliver (e.g. IRON_ORE):", holder("post", null), itemName ->
                        askReturn(player, "How many?", holder("post", null), amountText -> {
                            try {
                                wz.item = itemName.toUpperCase();
                                wz.amount = Integer.parseInt(amountText);
                                open(player, holder("post", null));
                            } catch (NumberFormatException e) {
                                manager().msg(player, "&cThat is not a number.");
                                open(player, holder("post", null));
                            }
                        }));
            }
            case "wz-reward" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                promptAmount(player, "Contract reward (escrowed now):", holder("post", null), amount -> {
                    wz.reward = amount;
                    open(player, holder("post", null));
                });
            }
            case "wz-desc" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                askReturn(player, "Short contract description:", holder("post", null), text -> {
                    // No local cap: the one shared limit lives in
                    // CompanyManager.postContract (ContractMath), so the
                    // GUI and text legs truncate identically.
                    wz.description = text;
                    open(player, holder("post", null));
                });
            }
            case "wz-post" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                if (wz.reward <= 0) {
                    manager().msg(player, "&cSet a reward first.");
                    open(player, holder("post", null));
                } else if (wz.kind == Contract.Kind.DELIVERY && (wz.item == null || wz.amount <= 0)) {
                    manager().msg(player, "&cSet the cargo (item and amount) first.");
                    open(player, holder("post", null));
                } else {
                    String err = manager().postContract(player, wz.posterType, wz.kind,
                            wz.item, wz.amount, wz.description.isBlank() ? "Contract" : wz.description,
                            wz.reward, wz.openToIndividuals, 0);
                    if (err != null) {
                        manager().msg(player, "&c" + err);
                        open(player, holder("post", null));
                    } else {
                        wizards.remove(player.getUniqueId());
                        manager().msg(player, "Contract posted to the board.");
                        open(player, holder("contracts", null));
                    }
                }
            }
            case "st-tenancy-grant" -> stateAction(player, holder, arg, "tenancy-grant");
            case "st-tenancy-revoke" -> stateAction(player, holder, arg, "tenancy-revoke");
            case "st-guarantee" -> stateAction(player, holder, arg, "guarantee");
            case "st-charter-grant" -> stateAction(player, holder, arg, "charter-grant");
            case "st-charter-revoke" -> stateAction(player, holder, arg, "charter-revoke");
            case "st-monopoly" -> stateAction(player, holder, arg, "monopoly");
            case "st-bless" -> stateAction(player, holder, arg, "bless");
            case "st-unholy" -> stateAction(player, holder, arg, "unholy");
            case "st-vassal" -> stateAction(player, holder, arg, "vassal");
            case "st-requisition" -> stateAction(player, holder, arg, "requisition");
            case "st-nationalize" -> stateAction(player, holder, arg, "nationalize");
            case "st-collectivize" -> stateAction(player, holder, arg, "collectivize");
            case "st-farm-grant" -> stateAction(player, holder, arg, "farm-grant");
            case "st-farm-revoke" -> stateAction(player, holder, arg, "farm-revoke");
            default -> {
                // Unknown action: ignore.
            }
        }
    }

    private void stateAction(Player player, MenuHolder holder, String companyId, String what) {
        Company target = manager().byId(UUID.fromString(companyId));
        if (target == null) {
            openHub(player);
            return;
        }
        MenuHolder backTo = holder("state-target", target);
        switch (what) {
            case "tenancy-grant" -> result(player, manager().tenancyGrant(player, target), backTo);
            case "guarantee" -> result(player, bank().setGuarantee(player, target), backTo);
            case "charter-grant" -> result(player, manager().charterGrant(player, target), backTo);
            case "monopoly" -> result(player, manager().monopolyGrant(player, target), backTo);
            case "bless" -> result(player, manager().bless(player, target), backTo);
            case "unholy" -> result(player, manager().declareUnholy(player, target), backTo);
            case "vassal" -> result(player, manager().vassalGrant(player, target), backTo);
            case "collectivize" -> result(player, manager().collectivizeCall(player, target), backTo);
            case "farm-grant" -> result(player, manager().taxFarmGrant(player, target, null), backTo);
            case "farm-revoke" -> confirm(player, "Revoke the tax farm of " + manager().displayNameOf(target),
                    List.of("Taxes collected through company paths remit in full again."),
                    () -> {
                        String err = manager().taxFarmRevoke(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "tenancy-revoke" -> confirm(player, "Revoke tenancy of " + manager().displayNameOf(target),
                    List.of("Their claims in your land enter the eviction grace period."),
                    () -> {
                        String err = manager().tenancyRevoke(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "charter-revoke" -> confirm(player, "Revoke the charter of " + manager().displayNameOf(target),
                    List.of("If their HQ sits in your land, its eviction grace starts."),
                    () -> {
                        String err = manager().charterRevoke(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "requisition" -> confirm(player, "Requisition land from " + manager().displayNameOf(target),
                    List.of("Seizes their non-HQ claims in your territory.",
                            "Compensation is paid from your faction treasury."),
                    () -> {
                        String err = manager().requisition(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "nationalize" -> confirm(player, "NATIONALIZE " + manager().displayNameOf(target),
                    List.of("Their treasury is seized by your state and",
                            "the company is dissolved. This is the extreme option."),
                    () -> {
                        String err = manager().nationalize(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            default -> openHub(player);
        }
    }
}
