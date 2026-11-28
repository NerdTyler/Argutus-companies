package com.argutus.companies.gui;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.BankManager;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.MarketManager;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.logic.BankMath;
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
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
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

    private Inventory build(Player player, Holder holder, String title, int size) {
        Inventory inv = Bukkit.createInventory(holder, size, CompanyManager.color(title));
        holder.setInventory(inv);
        return inv;
    }

    private void footer(Holder holder, Inventory inv, String backAction) {
        int size = inv.getSize();
        if (holder.page > 0) {
            inv.setItem(size - 9, item(Material.ARROW, "&e← Previous page", null, "page:prev"));
        }
        inv.setItem(size - 5, item(Material.BARRIER, "&cBack", null, backAction));
        inv.setItem(size - 1, item(Material.ARROW, "&eNext page →", null, "page:next"));
    }

    private void backBar(Inventory inv, String backAction) {
        inv.setItem(inv.getSize() - 1, item(Material.BARRIER, "&cBack", null, backAction));
    }

    private <T> List<T> pageSlice(List<T> all, Holder holder) {
        int from = Math.min(holder.page * PAGE_SIZE, all.size());
        int to = Math.min(from + PAGE_SIZE, all.size());
        return all.subList(from, to);
    }

    private void result(Player player, String error, Holder backTo) {
        if (error != null) {
            manager().msg(player, "&c" + error);
        }
        open(player, backTo);
    }

    /** Open (or re-open) the screen described by the holder. */
    public void open(Player player, Holder holder) {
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
            default -> screenHub(player, holder);
        }
    }

    public void openHub(Player player) {
        open(player, new Holder("hub"));
    }

    private Holder holder(String screen, Company co) {
        Holder h = new Holder(screen);
        if (co != null) {
            h.companyId = co.id();
        }
        return h;
    }

    private Company own(Player player) {
        return manager().companyOf(player.getUniqueId());
    }

    private Company subject(Holder holder, Player player) {
        if (holder.companyId != null) {
            Company co = manager().byId(holder.companyId);
            if (co != null) {
                return co;
            }
        }
        return own(player);
    }

    // ---------- stock market screens (SPEC 19.12) ----------

    private void screenMarket(Player player, Holder holder) {
        Inventory inv = build(player, holder, "&e📈 Stock market", 54);
        List<Company> listed = market().listedCompanies();
        int slot = 0;
        for (Company co : pageSlice(listed, holder)) {
            MarketListing l = market().listing(co);
            double chg = l.prevPrice() > 0 ? (l.lastPrice() - l.prevPrice()) / l.prevPrice() * 100.0 : 0;
            int mine = l.sharesOf(new MarketMath.Holder(MarketMath.HolderType.PLAYER, player.getUniqueId()).key());
            inv.setItem(slot++, item(Material.SUNFLOWER, "&f" + co.name(),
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
            inv.setItem(48, item(Material.NAME_TAG, "&eMy company: " + ownCo.name(),
                    List.of("Open its market page (listing desk for the CEO)"), "mk-open:" + ownCo.id()));
        }
        inv.setItem(50, item(Material.CHEST, "&eMy portfolio", List.of("Holdings for the selected actor"), "open:market-portfolio"));
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenMarketPortfolio(Player player, Holder holder) {
        Inventory inv = build(player, holder, "&e📈 Portfolio", 54);
        MarketMath.Holder mh = marketHolder(player, holder);
        String mode = holder.purpose == null ? "self" : holder.purpose;
        inv.setItem(4, item(Material.PAPER, "&fActing as: " + market().holderName(mh),
                List.of("Mode: " + mode + " - the button below cycles self / company / faction"), null));
        int slot = 9;
        boolean any = false;
        double total = 0;
        for (Company co : market().listedCompanies()) {
            MarketListing l = market().listing(co);
            int shares = l.sharesOf(mh.key());
            if (shares <= 0) {
                continue;
            }
            any = true;
            double value = shares * l.lastPrice();
            total += value;
            String controlNote = MarketMath.isControl(shares, l.outstanding(), market().cfg()) ? " · &cCONTROL stake"
                    : MarketMath.isBoardSeat(shares, l.outstanding(), market().cfg()) ? " · board-seat stake" : "";
            if (slot < 45) {
                inv.setItem(slot++, item(Material.SUNFLOWER, "&f" + co.name(),
                        List.of(shares + " shares · worth " + CompanyManager.money(value) + controlNote,
                                "Click to open the trading page"), "mk-open:" + co.id()));
            }
        }
        if (!any) {
            inv.setItem(22, item(Material.PAPER, "&fNo holdings", List.of("Buy shares from the listings page."), null));
        } else {
            inv.setItem(5, item(Material.GOLD_INGOT, "&eTotal value " + CompanyManager.money(total), null, null));
        }
        inv.setItem(48, item(Material.COMPASS, "&eActor: " + mode, List.of("Cycle self / company / faction"), "mk-mode"));
        footer(holder, inv, "open:market");
        player.openInventory(inv);
    }

    private void screenMarketCompany(Player player, Holder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&e📈 " + (co == null ? "Company" : co.name()), 54);
        if (co == null) {
            footer(holder, inv, "open:market");
            player.openInventory(inv);
            return;
        }
        MarketListing l = market().listing(co);
        MarketMath.Holder mh = marketHolder(player, holder);
        String mode = holder.purpose == null ? "self" : holder.purpose;
        boolean listed = l != null && l.listed();
        List<String> head = new ArrayList<>();
        if (listed) {
            double chg = l.prevPrice() > 0 ? (l.lastPrice() - l.prevPrice()) / l.prevPrice() * 100.0 : 0;
            double avgE = MarketMath.average(l.earningsRing());
            head.add("Price " + CompanyManager.money(l.lastPrice()) + "/share (" + String.format("%+.1f", chg) + "% at the close)");
            head.add("Outstanding " + l.outstanding() + " of " + l.authorized() + " · escrowed (pledges) " + l.escrowedShares());
            head.add("Treasury " + CompanyManager.money(co.treasury()) + " · avg daily earnings " + CompanyManager.money(avgE));
            head.add("Debt " + CompanyManager.money(market().debtOf(co)) + " · dividend payout ratio " + l.payoutRatio());
            head.add("Controller: " + market().holderName(MarketMath.Holder.parse(market().controllerKey(co))));
            String citizens = market().citizenStakeLine(l);
            if (citizens != null) {
                head.add(citizens + " (via ArgutusNPCs)");
            }
            int mine = l.sharesOf(mh.key());
            head.add("As " + market().holderName(mh) + " you hold " + mine + " shares"
                    + (MarketMath.isControl(mine, l.outstanding(), market().cfg()) ? " (CONTROL)" : ""));
        } else {
            head.add("Not listed on the stock market.");
            head.add("Treasury " + CompanyManager.money(co.treasury()));
        }
        inv.setItem(4, item(Material.PAPER, "&f" + co.name(), head, null));
        if (listed) {
            inv.setItem(20, item(Material.EMERALD, "&aBuy shares",
                    List.of("New shares issue into the treasury at the close price + spread"), "mk-buy"));
            inv.setItem(22, item(Material.REDSTONE, "&cSell shares",
                    List.of("The treasury redeems at the close price - spread"), "mk-sell"));
            inv.setItem(24, item(Material.COMPASS, "&eActor: " + mode,
                    List.of("Trading as " + market().holderName(mh), "Click to cycle self / company / faction"), "mk-mode"));
            inv.setItem(29, item(Material.OAK_SIGN, "&eClaim a board seat",
                    List.of("Needs a " + market().cfg().boardSeatPercent() + "% stake held by the actor"), "mk-board"));
            inv.setItem(31, item(Material.NETHERITE_SWORD, "&cExercise control (takeover)",
                    List.of("Needs >50% held through a full close; installs your CEO",
                            "Runs through the board pushout machinery (SPEC 19.8)"), "mk-control"));
            inv.setItem(33, item(Material.CHEST, "&ePortfolio", null, "open:market-portfolio"));
        }
        Company ownCo = own(player);
        if (ownCo != null && ownCo.id().equals(co.id()) && co.roleOf(player.getUniqueId()) == Role.CEO) {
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

    private void confirm(Player player, String title, List<String> lines, Runnable action, Holder backTo) {
        pendingConfirms.put(player.getUniqueId(), action);
        Holder h = new Holder("confirm");
        h.companyId = backTo.companyId;
        h.purpose = title;
        player.setMetadata("argutus-confirm-lines", new org.bukkit.metadata.FixedMetadataValue(plugin, lines));
        player.setMetadata("argutus-confirm-back", new org.bukkit.metadata.FixedMetadataValue(plugin, backTo.screen));
        open(player, h);
    }

    private void screenConfirm(Player player, Holder holder) {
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
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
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
        dispatch(player, holder, action);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Holder) {
            event.setCancelled(true);
        }
    }

    private void dispatch(Player player, Holder holder, String action) {
        String[] parts = action.split(":", 2);
        String cmd = parts[0];
        String arg = parts.length > 1 ? parts[1] : "";
        switch (cmd) {
            case "open" -> {
                if (arg.startsWith("picker-")) {
                    Holder h = new Holder("picker");
                    h.purpose = arg.substring("picker-".length());
                    open(player, h);
                } else {
                    open(player, holder(arg, subject(holder, player)));
                }
            }
            case "page" -> {
                holder.page += "next".equals(arg) ? 1 : -1;
                if (holder.page < 0) {
                    holder.page = 0;
                }
                open(player, holder);
            }
            case "confirm-yes" -> {
                Runnable run = pendingConfirms.remove(player.getUniqueId());
                String back = player.hasMetadata("argutus-confirm-back")
                        ? player.getMetadata("argutus-confirm-back").get(0).asString() : "hub";
                if (run != null) {
                    run.run();
                }
                open(player, holder(back, subject(holder, player)));
            }
            case "confirm-no" -> {
                pendingConfirms.remove(player.getUniqueId());
                String back = player.hasMetadata("argutus-confirm-back")
                        ? player.getMetadata("argutus-confirm-back").get(0).asString() : "hub";
                open(player, holder(back, subject(holder, player)));
            }
            default -> dispatchAction(player, holder, cmd, arg);
        }
    }

    // ---------- hub & info ----------

    private void screenHub(Player player, Holder holder) {
        Company co = own(player);
        Inventory inv = build(player, holder, co == null ? "&6🏢 Companies" : "&6🏢 " + co.name(), 54);
        if (co == null) {
            inv.setItem(4, item(Material.PAPER, "&fYou have no company",
                    List.of("Found one to become its CEO,", "or accept an invite to join one."), null));
            inv.setItem(20, item(Material.EMERALD, "&aFound a company",
                    List.of("Costs " + CompanyManager.money(plugin.getConfig().getDouble("company.founding-cost", 250)),
                            "You become its CEO."), "create"));
            if (manager().invites().containsKey(player.getUniqueId())) {
                inv.setItem(22, item(Material.WRITABLE_BOOK, "&eAccept company invite",
                        List.of("You have a pending invite."), "accept-invite"));
            }
            inv.setItem(24, item(Material.BOOK, "&eBrowse companies", null, "open:picker-browse"));
            inv.setItem(26, item(Material.GOLD_BLOCK, "&eBanking & loans",
                    List.of("My loans, apply, deposit accounts"), "openbank"));
            inv.setItem(28, item(Material.SUNFLOWER, "&eStock market",
                    List.of("Trade shares in listed companies (SPEC 19)",
                            "You do not need to belong to a company to invest"), "openmarket"));
        } else {
            Role role = co.roleOf(player.getUniqueId());
            inv.setItem(4, item(Material.PAPER, "&f" + co.name(),
                    List.of("Your role: " + role.display(),
                            "Treasury: " + CompanyManager.money(co.treasury()),
                            "Claims: " + co.claims().size() + "/" + manager().claimCap(co)
                                    + " · Tier " + manager().tierOf(co),
                            co.inDebt() ? "&cIN DEBT: " + CompanyManager.money(co.debt()) : "In good standing",
                            co.striking() ? "&cTHE COMPANY IS ON STRIKE" : "Workforce: working"), "open:info"));
            inv.setItem(19, item(Material.PLAYER_HEAD, "&eMembers", List.of(co.memberCount() + " member(s)"), "open:members"));
            inv.setItem(20, item(Material.GOLD_INGOT, "&eTreasury & wages", null, "open:treasury"));
            inv.setItem(21, item(Material.GRASS_BLOCK, "&eLand & HQ", null, "open:land"));
            inv.setItem(22, item(Material.IRON_PICKAXE, "&eIndustry", List.of("Current: " + (co.industry() == null ? "none" : co.industry())), "open:industry"));
            inv.setItem(23, item(Material.WRITABLE_BOOK, "&eContracts board", null, "open:contracts"));
            inv.setItem(24, item(Material.GOLDEN_HELMET, "&eGovernance", List.of("Pushout, strikes, disband"), "open:governance"));
            inv.setItem(34, item(Material.GOLD_BLOCK, co.isBank() ? "&eBank" : "&eBanking & loans",
                    List.of(co.isBank() ? "Vault, loan book, applications, deposits" : "My loans, apply, deposit accounts"), "openbank"));
            inv.setItem(26, item(Material.SUNFLOWER, "&eStock market",
                    List.of("Valuation-priced shares in every listed company (SPEC 19)",
                            "Buys issue into the treasury; sells redeem from it",
                            "The spread is burned - dividends pay at the daily close"), "openmarket"));
            inv.setItem(25, item(Material.SPYGLASS, "&eEspionage", null, "open:espionage"));
            inv.setItem(28, item(Material.CHEST, "&eCompany storage", null, "storage"));
            inv.setItem(29, item(Material.EMERALD, "&eSell industry goods", List.of("The company exchange (market rate)"), "sell"));
            inv.setItem(30, item(Material.ENDER_PEARL, "&eCompany home", null, "home"));
            inv.setItem(31, item(Material.IRON_SWORD, "&eState actions", List.of("For faction leadership: act on a company"), "open:picker-state"));
            inv.setItem(32, item(Material.BOOK, "&eBrowse companies", null, "open:picker-browse"));
            if (role != Role.CEO) {
                inv.setItem(33, item(Material.OAK_DOOR, "&cLeave company", null, "leave"));
            }
        }
        player.openInventory(inv);
    }

    // ---------- banking screens (SPEC section 18.12) ----------

    private void screenBank(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null || !co.isBank()) {
            screenBorrower(player, holder);
            return;
        }
        Inventory inv = build(player, holder, "&6🏦 Bank - " + co.name(), 54);
        inv.setItem(4, item(Material.GOLD_BLOCK, "&f" + co.name() + " vault",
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
        inv.setItem(24, item(Material.EMERALD, "&eSet deposit rate", List.of("Per-day rate paid to depositors"), "bk-setrate"));
        inv.setItem(25, item(Material.REDSTONE, "&eCitizen microloans: " + (co.microloansEnabled() ? "ON" : "OFF"),
                List.of("Player banks may switch microloans off"), "bk-micro-toggle"));
        inv.setItem(31, item(Material.GOLD_INGOT, "&eBorrower page", List.of("This bank as a borrower / depositor"), "open:borrower"));
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenBankApps(Player player, Holder holder) {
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
                                "Click: approve · Shift-click: decline"), "bk-app:" + a.id()));
            }
            if (mine.isEmpty()) {
                inv.setItem(4, item(Material.PAPER, "&fNo open applications", null, null));
            }
        }
        footer(holder, inv, "open:bank");
        player.openInventory(inv);
    }

    private void screenBankBook(Player player, Holder holder) {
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

    private void screenBankLedger(Player player, Holder holder) {
        Company co = subject(holder, player);
        Inventory inv = build(player, holder, "&6🏦 Deposit ledger", 54);
        if (co != null) {
            int slot = 0;
            for (DepositAccount d : pageSlice(bank().accountsOf(co.id()), holder)) {
                inv.setItem(slot++, item(Material.CHEST, "&f" + d.ownerName(),
                        List.of("Balance: " + CompanyManager.money(d.balance())), null));
            }
        }
        footer(holder, inv, "open:bank");
        player.openInventory(inv);
    }

    private void screenBorrower(Player player, Holder holder) {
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
        int slot = 0;
        for (Loan l : pageSlice(mine, holder)) {
            inv.setItem(slot++, item(Material.BOOK, "&f[" + l.shortId() + "] " + l.creditorName(),
                    List.of(l.state() + " · remaining " + CompanyManager.money(l.remaining()) + " of "
                                    + CompanyManager.money(l.totalOwedLocked()),
                            "Next installment at the 04:00 cycle · missed " + CompanyManager.money(l.missedAmount()),
                            "Click for cure / prepay"), "bk-loan:" + l.id()));
        }
        if (mine.isEmpty()) {
            inv.setItem(4, item(Material.PAPER, "&fYou have no loans", List.of("Apply below - the full price is shown before you sign."), null));
        }
        inv.setItem(45, item(Material.WRITABLE_BOOK, "&aApply for a loan", List.of("Pick a bank, amount, term, collateral"), "open:bank-apply"));
        inv.setItem(46, item(Material.CHEST, "&eDeposit / withdraw", List.of("At a bank - deposits are liabilities, not escrow"), "bk-deposit-pick"));
        inv.setItem(47, item(Material.PAPER, "&eMy credit record", List.of("Permanent - completions, cures, defaults"), "bk-mycredit"));
        // Pending confirmations for this borrower
        int cSlot = 27;
        for (LoanApplication a : bank().applications().values()) {
            boolean mine2 = a.borrowerId().equals(player.getUniqueId()) || (co != null && co.id().equals(a.borrowerId()));
            if (mine2 && (a.state() == LoanApplication.State.AWAITING_CONFIRM || a.state() == LoanApplication.State.COUNTERED)) {
                inv.setItem(cSlot++, item(Material.EMERALD, "&aConfirm application [" + a.shortId() + "]",
                        List.of("Total owed " + CompanyManager.money(BankMath.totalOwed(a.amount(), a.ratePerDay(), a.termDays()))
                                + " - click to see & sign"), "bk-confirmapp:" + a.id()));
            }
        }
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenBankApply(Player player, Holder holder) {
        BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
        Inventory inv = build(player, holder, "&6🏦 Apply for a loan", 54);
        Company bankCo = w.bankId == null ? null : manager().byId(w.bankId);
        inv.setItem(4, item(Material.GOLD_BLOCK, "&f" + (bankCo == null ? "Pick a bank" : bankCo.name()),
                List.of("Click a bank below"), null));
        int slot = 9;
        for (Company c : manager().companies().values()) {
            if (c.isBank() && slot < 27) {
                inv.setItem(slot++, item(Material.GOLD_BLOCK, "&f" + c.name(),
                        List.of("Charter: " + bank().hasBankingCharter(c) + " · Frozen: " + c.bankFrozen(),
                                "Rate cap here: " + bank().effectiveCap(c) + "/day"), "bk-pickbank:" + c.id()));
            }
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
                            "Origination fee (burned): " + CompanyManager.money(BankMath.originationFee(w.amount, bank().cfg())),
                            "Nothing is final until the bank approves AND you confirm the priced terms."), "bk-wz-submit"));
        }
        footer(holder, inv, "open:borrower");
        player.openInventory(inv);
    }

    private void screenBankLoan(Player player, Holder holder) {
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
        }
        footer(holder, inv, "open:borrower");
        player.openInventory(inv);
    }

    private void screenBankCredit(Player player, Holder holder) {
        Inventory inv = build(player, holder, "&6🏦 Credit record", 54);
        Company co = own(player);
        List<CreditEntry> entries = new ArrayList<>(bank().creditOf(Loan.PartyType.PLAYER, player.getUniqueId()));
        if (co != null) {
            entries.addAll(bank().creditOf(Loan.PartyType.COMPANY, co.id()));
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

    private void screenInfo(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6🏢 " + co.name(), 27);
        String hqGov = manager().hqGovernment(co);
        List<String> lore = new ArrayList<>(List.of(
                "CEO: " + manager().playerName(co.ceo()),
                "Members: " + co.memberCount() + " (board " + co.board().size() + ")",
                "Industry: " + (co.industry() == null ? "none" : Industries.byId(co.industry()).display()),
                "Treasury: " + CompanyManager.money(co.treasury()),
                "Claims: " + co.claims().size() + "/" + manager().claimCap(co) + " · Tier " + manager().tierOf(co),
                "HQ government: " + (hqGov == null ? "none (wilderness)" : hqGov),
                "Wage: " + CompanyManager.money(co.wage()) + " per payday"));
        if (co.inDebt()) {
            lore.add("&cDebt: " + CompanyManager.money(co.debt()));
        }
        if (co.monopolyFaction() != null && co.monopolyExpiresAt() > System.currentTimeMillis()) {
            lore.add("Monopoly: " + co.monopolyIndustry() + " (expires in "
                    + (co.monopolyExpiresAt() - System.currentTimeMillis()) / 86_400_000 + "d)");
        }
        if (co.blessedBy() != null) {
            lore.add("Blessed by a Theocracy (faith premium)");
        }
        if (co.vassalOf() != null) {
            lore.add("Vassal company (Feudal land grants)");
        }
        if (co.certified(System.currentTimeMillis())) {
            lore.add("Technocracy CERTIFIED (efficiency boosts)");
        }
        if (co.expansionFrozen()) {
            lore.add("&cExpansion frozen (failed audit)");
        }
        if (co.tradeSuspended()) {
            lore.add("&cTrade suspended (declared unholy)");
        }
        if (co.parentCompany() != null) {
            Company parent = manager().byId(co.parentCompany());
            lore.add("Subsidiary of " + (parent == null ? "another company" : parent.name()));
        }
        inv.setItem(13, item(Material.PAPER, "&f" + co.name(), lore, null));
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- members ----------

    private void screenMembers(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Members of " + co.name(), 54);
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

    private void screenMember(Player player, Holder holder) {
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
                List.of("Role: " + (targetRole == null ? "not a member" : targetRole.display())), null));
        if (myRole == Role.CEO && targetRole == Role.EMPLOYEE) {
            inv.setItem(11, item(Material.GOLDEN_HELMET, "&eAppoint to board", null, "promote:" + target));
        }
        if (myRole == Role.CEO && targetRole == Role.BOARD) {
            inv.setItem(11, item(Material.LEATHER_HELMET, "&eRemove from board", null, "demote:" + target));
        }
        if (myRole != null && myRole.atLeast(Role.BOARD) && targetRole != null && targetRole != Role.CEO
                && !target.equals(player.getUniqueId())) {
            inv.setItem(15, item(Material.BARRIER, "&cFire", List.of("Removes them from the company"), "fire:" + target));
        }
        backBar(inv, "open:members");
        player.openInventory(inv);
    }

    private void screenPlayers(Player player, Holder holder) {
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
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- treasury ----------

    private void screenTreasury(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Treasury - " + co.name(), 27);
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
        inv.setItem(4, item(Material.GOLD_INGOT, "&f" + co.name() + " treasury", lore, null));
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

    private void screenLand(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Land - " + co.name(), 27);
        String here = CompanyManager.chunkKey(player.getLocation());
        Company ownerHere = manager().companyAt(here);
        FactionsHook.FactionInfo landlord = manager().factions() == null ? null
                : manager().factions().claimOwnerAt(player.getLocation(), player.getUniqueId());
        List<String> lore = new ArrayList<>(List.of(
                "Claims: " + co.claims().size() + "/" + manager().claimCap(co),
                "You stand in: " + (ownerHere == null ? "unclaimed land" : ownerHere.name() + "'s claim"),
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

    private void screenClaims(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Claims of " + co.name(), 54);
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

    private void screenIndustry(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Industry - " + co.name(), 27);
        Map<String, Material> icons = Map.of(
                "miner", Material.IRON_PICKAXE,
                "woodcutter", Material.IRON_AXE,
                "digger", Material.IRON_SHOVEL,
                "farmer", Material.WHEAT,
                "fisher", Material.FISHING_ROD,
                "hunter", Material.IRON_SWORD);
        int slot = 10;
        for (Industries.Industry ind : Industries.ALL) {
            boolean current = ind.jobId().equals(co.industry());
            inv.setItem(slot++, item(icons.get(ind.jobId()),
                    (current ? "&a★ " : "&f") + ind.display(),
                    List.of("Skill: " + ind.skillName(),
                            "Bonus XP for this work on company land",
                            current ? "Current industry" : "Click to set (CEO)"),
                    "industry:" + ind.jobId()));
        }
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    // ---------- governance ----------

    private void screenGovernance(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Governance - " + co.name(), 27);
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
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenCandidates(Player player, Holder holder) {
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

    private void screenEspionage(Player player, Holder holder) {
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
        lore.add("Reward: " + CompanyManager.money(ct.reward()));
        if (ct.kind() == Contract.Kind.DELIVERY) {
            lore.add("Deliver: " + ct.delivered() + "/" + ct.amount() + " × " + ct.item());
        }
        lore.add("State: " + ct.state());
        long left = ct.expiresAt() - System.currentTimeMillis();
        lore.add("Expires in " + Math.max(0, left / 3_600_000) + "h");
        lore.add("ID: " + ct.id().toString().substring(0, 8));
        return lore;
    }

    private void screenContracts(Player player, Holder holder) {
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

    private void screenContract(Player player, Holder holder) {
        Contract ct = holder.contractId == null ? null : manager().contracts().get(holder.contractId);
        if (ct == null) {
            open(player, holder("contracts", null));
            return;
        }
        Inventory inv = build(player, holder, "&6Contract", 27);
        inv.setItem(4, item(Material.PAPER, "&f" + contractTitle(ct), contractLore(ct), null));
        Company co = own(player);
        boolean mine = co != null && co.id().equals(ct.acceptorCompany());
        boolean myAccept = ct.acceptorPlayer() != null && ct.acceptorPlayer().equals(player.getUniqueId());
        if (ct.state() == Contract.State.OPEN) {
            inv.setItem(11, item(Material.GREEN_WOOL, "&aAccept contract", null, "ct-accept:" + ct.id()));
        }
        if (ct.state() == Contract.State.ACCEPTED && (mine || myAccept)) {
            if (ct.kind() == Contract.Kind.DELIVERY) {
                inv.setItem(11, item(Material.CHEST, "&aDeliver items", List.of("Delivers what you carry"), "ct-deliver:" + ct.id()));
            } else {
                inv.setItem(11, item(Material.GREEN_WOOL, "&aMark work done", List.of("The poster must confirm"), "ct-done:" + ct.id()));
            }
        }
        if (ct.state() == Contract.State.ACCEPTED && ct.completionRequested()) {
            inv.setItem(13, item(Material.EMERALD, "&aConfirm completion (poster)", null, "ct-confirm:" + ct.id()));
        }
        inv.setItem(15, item(Material.RED_WOOL, "&cCancel (poster only)", null, "ct-cancel:" + ct.id()));
        backBar(inv, "open:contracts");
        player.openInventory(inv);
    }

    private void screenPost(Player player, Holder holder) {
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
        inv.setItem(16, item(Material.EMERALD, "&aPOST CONTRACT", List.of("Escrow is charged immediately"), "wz-post"));
        backBar(inv, "open:contracts");
        player.openInventory(inv);
    }

    // ---------- generic company picker + rival + state + view ----------

    private void screenPicker(Player player, Holder holder) {
        String title = switch (holder.purpose == null ? "" : holder.purpose) {
            case "state" -> "&6State actions - pick a company";
            case "spy" -> "&6Espionage - pick a target";
            case "mole" -> "&6Serve which company?";
            default -> "&6Companies";
        };
        Inventory inv = build(player, holder, title, 54);
        Company own = own(player);
        List<Company> all = new ArrayList<>(manager().companies().values());
        if (!"mole".equals(holder.purpose)) {
            all.removeIf(c -> own != null && c.id().equals(own.id()));
        } else {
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
            inv.setItem(slot++, item(Material.BOOK, "&f" + co.name(), lore, "pick:" + co.id()));
        }
        if (all.isEmpty()) {
            inv.setItem(22, item(Material.PAPER, "&fNo companies to show", null, null));
        }
        footer(holder, inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenRival(Player player, Holder holder) {
        Company target = subject(holder, player);
        Company mine = own(player);
        if (target == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6Target: " + target.name(), 27);
        inv.setItem(4, item(Material.BOOK, "&f" + target.name(),
                List.of("CEO: " + manager().playerName(target.ceo()),
                        "Industry: " + (target.industry() == null ? "none" : target.industry()),
                        "Claims: " + target.claims().size()), null));
        if (mine != null && mine.roleOf(player.getUniqueId()) == Role.CEO) {
            inv.setItem(11, item(Material.SPYGLASS, "&eIntel mission",
                    List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.intel-cost", 100))), "intel:" + target.id()));
            inv.setItem(13, item(Material.GOLD_INGOT, "&eTreasury siphon",
                    List.of("Cost: " + CompanyManager.money(plugin.getConfig().getDouble("espionage.siphon-cost", 250)),
                            "Steals " + plugin.getConfig().getDouble("espionage.siphon-percent", 10) + "% if it lands"), "siphon:" + target.id()));
        }
        if (target.inDebt()) {
            inv.setItem(15, item(Material.EMERALD, "&aBuy the debt - SEIZE (appoint a CEO)", null, "buyout-seize:" + target.id()));
            inv.setItem(16, item(Material.TNT, "&cBuy the debt - DISSOLVE", null, "buyout-dissolve:" + target.id()));
        }
        backBar(inv, "open:espionage");
        player.openInventory(inv);
    }

    private void screenStateTarget(Player player, Holder holder) {
        Company target = subject(holder, player);
        if (target == null) {
            openHub(player);
            return;
        }
        FactionsHook.FactionInfo f = manager().factions() == null ? null : manager().factions().factionOf(player.getUniqueId());
        Inventory inv = build(player, holder, "&6State actions: " + target.name(), 54);
        if (f == null) {
            inv.setItem(22, item(Material.PAPER, "&fYou are not in a faction - state actions need one", null, null));
            backBar(inv, "open:hub");
            player.openInventory(inv);
            return;
        }
        String gov = f.governmentId();
        boolean leader = player.getUniqueId().equals(f.leader());
        List<String> header = new ArrayList<>(List.of(
                "Your faction: " + f.name() + " (" + gov + ")",
                "Your rank: " + (leader ? "Leader" : "Officer+"),
                "Tenancy granted: " + target.tenancyGrants().contains(f.id()),
                "Charter held: " + target.charters().contains(f.id()),
                "Operates in your land: " + target.claimLandlords().containsValue(f.id())));
        inv.setItem(4, item(Material.PAPER, "&f" + target.name(), header, null));
        int slot = 19;
        inv.setItem(slot++, item(Material.OAK_SIGN, "&eGrant tenancy", null, "st-tenancy-grant:" + target.id()));
        inv.setItem(slot++, item(Material.BARRIER, "&cRevoke tenancy (eviction)", null, "st-tenancy-revoke:" + target.id()));
        if ("fascist".equals(gov) || "monarchy".equals(gov)) {
            inv.setItem(slot++, item(Material.WRITABLE_BOOK, "&eGrant charter", null, "st-charter-grant:" + target.id()));
            inv.setItem(slot++, item(Material.BARRIER, "&cRevoke charter", null, "st-charter-revoke:" + target.id()));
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
        backBar(inv, "open:hub");
        player.openInventory(inv);
    }

    private void screenView(Player player, Holder holder) {
        Company co = subject(holder, player);
        if (co == null) {
            openHub(player);
            return;
        }
        Inventory inv = build(player, holder, "&6🏢 " + co.name(), 27);
        inv.setItem(13, item(Material.BOOK, "&f" + co.name(),
                List.of("CEO: " + manager().playerName(co.ceo()),
                        "Industry: " + (co.industry() == null ? "none" : Industries.byId(co.industry()).display()),
                        "Members: " + co.memberCount(),
                        "Claims: " + co.claims().size() + " · Tier " + manager().tierOf(co),
                        "HQ government: " + (manager().hqGovernment(co) == null ? "wilderness" : manager().hqGovernment(co))), null));
        backBar(inv, "open:picker-browse");
        player.openInventory(inv);
    }

    // ---------- action dispatch (all remaining button actions) ----------

    /** The holder a market screen acts for, from the holder's actor-mode word (self/company/faction). */
    private MarketMath.Holder marketHolder(Player player, Holder holder) {
        String mode = holder.purpose == null ? "self" : holder.purpose;
        MarketMath.Holder h = market().resolveHolder(player, mode);
        return h != null ? h : new MarketMath.Holder(MarketMath.HolderType.PLAYER, player.getUniqueId());
    }

    private void promptShares(Player player, String question, java.util.function.IntConsumer callback) {
        prompts.ask(player, question, text -> {
            try {
                int v = Integer.parseInt(text.trim());
                if (v <= 0) {
                    manager().msg(player, "&cShare count must be positive.");
                    return;
                }
                callback.accept(v);
            } catch (NumberFormatException e) {
                manager().msg(player, "&cThat is not a whole number.");
            }
        });
    }

    private void promptAmount(Player player, String question, java.util.function.DoubleConsumer callback) {
        prompts.ask(player, question, text -> {
            try {
                double value = Double.parseDouble(text);
                if (value <= 0) {
                    manager().msg(player, "&cAmount must be positive.");
                    return;
                }
                callback.accept(value);
            } catch (NumberFormatException e) {
                manager().msg(player, "&cThat is not a number.");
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

    private void dispatchAction(Player player, Holder holder, String cmd, String arg) {
        Company co = subject(holder, player);
        switch (cmd) {
            case "openbank" -> openBank(player);
            case "openmarket" -> {
                Holder h = new Holder("market");
                h.purpose = "self";
                open(player, h);
            }
            case "mk-open" -> {
                try {
                    Holder h = new Holder("market-company");
                    h.companyId = UUID.fromString(arg);
                    h.purpose = holder.purpose == null ? "self" : holder.purpose;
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
                promptShares(player, "How many shares of " + co.name() + " to " + (buy ? "buy" : "sell")
                        + " (as " + market().holderName(mh) + ")? Type a whole number.", shares -> {
                    MarketListing l = market().listing(co);
                    double price = l == null ? 0 : l.lastPrice();
                    List<String> lines = new ArrayList<>();
                    lines.add((buy ? "Buy " : "Sell ") + shares + " shares of " + co.name());
                    lines.add("At the close price " + CompanyManager.money(price) + "/share");
                    if (buy) {
                        var quote = MarketMath.buyQuote(price, shares, market().cfg());
                        lines.add("You pay " + CompanyManager.money(quote.totalCost()));
                        lines.add(CompanyManager.money(quote.spreadBurned()) + " spread is burned (a sink, paid to no one)");
                    } else {
                        var quote = MarketMath.sellQuote(price, shares, market().cfg());
                        lines.add("You receive " + CompanyManager.money(quote.sellerReceives()));
                        lines.add(CompanyManager.money(quote.spreadBurned()) + " spread is burned (a sink, paid to no one)");
                    }
                    lines.add("Acting as: " + market().holderName(mh));
                    if (!buy) {
                        lines.add("Partial fills happen if the treasury cannot redeem in full.");
                    }
                    Holder backTo = new Holder("market-company");
                    backTo.companyId = co.id();
                    backTo.purpose = holder.purpose;
                    confirm(player, buy ? "Confirm purchase" : "Confirm sale", lines, () -> {
                        MarketManager.TradeResult r = buy ? market().buy(player, mh, co, shares)
                                : market().sell(player, mh, co, shares);
                        if (r.error() != null) {
                            result(player, r.error(), backTo);
                        } else {
                            manager().msg(player, "&aFilled " + r.filled() + " shares for "
                                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spreadBurned())
                                    + " spread burned).");
                            open(player, backTo);
                        }
                    }, backTo);
                });
            }
            case "mk-list" -> {
                if (co != null) {
                    Holder backTo = new Holder("market-company");
                    backTo.companyId = co.id();
                    backTo.purpose = holder.purpose;
                    confirm(player, "List " + co.name() + " on the stock market?",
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
                    Holder backTo = new Holder("market-company");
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
                    confirm(player, "Delist " + co.name() + "?", lines,
                            () -> {
                                String err = market().delistCompany(player, co);
                                result(player, err, backTo);
                            }, backTo);
                }
            }
            case "mk-dividend" -> {
                if (co != null) {
                    prompts.ask(player, "Dividend payout ratio for " + co.name()
                            + " (0 to 1 - the share of measured average daily profit paid out at each close):", text -> {
                        try {
                            double ratio = Double.parseDouble(text.trim());
                            MarketListing l = market().listing(co);
                            if (l == null || !l.listed()) {
                                manager().msg(player, "&c" + co.name() + " is not listed.");
                                return;
                            }
                            l.setPayoutRatio(ratio);
                            market().save();
                            manager().msg(player, "&aPayout ratio set to " + l.payoutRatio() + ".");
                        } catch (NumberFormatException e) {
                            manager().msg(player, "&cThat is not a number.");
                        }
                        Holder back = new Holder("market-company");
                        back.companyId = co.id();
                        back.purpose = holder.purpose;
                        open(player, back);
                    });
                }
            }
            case "mk-control", "mk-board" -> {
                boolean control = cmd.equals("mk-control");
                if (co != null) {
                    MarketMath.Holder mh = marketHolder(player, holder);
                    prompts.ask(player, "Name the online player to "
                            + (control ? "install as CEO of " : "seat on the board of ") + co.name()
                            + " (your stake as " + market().holderName(mh) + " must qualify):", text -> {
                        Player nominee = Bukkit.getPlayerExact(text.trim());
                        if (nominee == null) {
                            manager().msg(player, "&cNo online player with that name.");
                            return;
                        }
                        String err = control ? market().exerciseControl(player, mh, co, nominee)
                                : market().claimBoardSeat(player, mh, co, nominee);
                        Holder backTo = new Holder("market-company");
                        backTo.companyId = co.id();
                        backTo.purpose = holder.purpose;
                        result(player, err, backTo);
                    });
                }
            }
            case "bk-app" -> {
                LoanApplication app = bank().applications().get(UUID.fromString(arg));
                if (app != null && co != null) {
                    if (player.isSneaking()) {
                        confirm(player, "Decline application " + app.shortId(),
                                List.of("Declines are recorded nowhere public."),
                                () -> {
                                    String err = bank().decline(player, app);
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    }
                                }, holder("bank-apps", co));
                    } else {
                        confirm(player, "Approve application " + app.shortId(),
                                List.of("Borrower: " + app.borrowerName(),
                                        "Total owed " + CompanyManager.money(BankMath.totalOwed(app.amount(), app.ratePerDay(), app.termDays())),
                                        "The borrower must still confirm the priced terms before anything signs."),
                                () -> {
                                    String err = bank().approve(player, app);
                                    if (err != null) {
                                        manager().msg(player, "&c" + err);
                                    }
                                }, holder("bank-apps", co));
                    }
                }
            }
            case "bk-loan" -> {
                Holder h = holder("bank-loan", co);
                h.loanId = UUID.fromString(arg);
                open(player, h);
            }
            case "bk-confirmapp" -> {
                LoanApplication app = bank().applications().get(UUID.fromString(arg));
                if (app != null) {
                    confirm(player, "Sign loan " + app.shortId(),
                            List.of("Principal " + CompanyManager.money(app.amount()),
                                    "TOTAL OWED " + CompanyManager.money(BankMath.totalOwed(app.amount(), app.ratePerDay(), app.termDays())),
                                    "Rate " + app.ratePerDay() + "/day over " + app.termDays() + " days - no compounding, no balloon",
                                    "Origination fee (burned): " + CompanyManager.money(BankMath.originationFee(app.amount(), bank().cfg())),
                                    "Collateral: " + app.collateralType()),
                            () -> {
                                String err = bank().confirmApplication(player, app);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("borrower", co));
                }
            }
            case "bk-prepay" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    promptAmount(player, "Prepay how much on loan " + l.shortId() + "?", amount ->
                            result(player, bank().prepay(player, l, amount), holder("borrower", co)));
                }
            }
            case "bk-cure" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    confirm(player, "Cure loan " + l.shortId(),
                            List.of("Cure cost: " + CompanyManager.money(BankMath.cureAmount(l.missedAmount(), l.penaltyAccrued()))),
                            () -> {
                                String err = bank().cure(player, l);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("borrower", co));
                }
            }
            case "bk-sell" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    prompts.ask(player, "Buyer bank name, then price (e.g. 'First Bank 4500'):", text -> {
                        int cut = text.lastIndexOf(' ');
                        if (cut < 1) {
                            manager().msg(player, "&cFormat: <bank name> <price>");
                            return;
                        }
                        Company buyer = manager().byName(text.substring(0, cut).trim());
                        try {
                            double price = Double.parseDouble(text.substring(cut + 1).trim());
                            if (buyer == null) {
                                manager().msg(player, "&cNo company with that name.");
                            } else {
                                String err = bank().sellLoan(player, l, buyer, price);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }
                        } catch (NumberFormatException e) {
                            manager().msg(player, "&cPrice must be a number.");
                        }
                        open(player, holder("bank-book", co));
                    });
                }
            }
            case "bk-execute" -> {
                Loan l = bank().loans().get(UUID.fromString(arg));
                if (l != null) {
                    prompts.ask(player, "Name the player to install as CEO (court order required):", name -> {
                        Player target = Bukkit.getPlayerExact(name.trim());
                        if (target == null) {
                            manager().msg(player, "&cThat player is not online.");
                        } else {
                            String err = bank().executeEquityPushout(player, l, target);
                            if (err != null) {
                                manager().msg(player, "&c" + err);
                            }
                        }
                        open(player, holder("borrower", co));
                    });
                }
            }
            case "bk-setrate" -> {
                if (co != null) {
                    promptAmount(player, "New deposit rate per day (e.g. 0.001):", amount ->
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
            case "bk-credit-ask" -> prompts.ask(player, "Credit lookup - type a player or company name:", name -> {
                Company target = manager().byName(name.trim());
                Player tp = Bukkit.getPlayerExact(name.trim());
                if (target != null) {
                    List<CreditEntry> es = bank().creditOf(Loan.PartyType.COMPANY, target.id());
                    manager().msg(player, target.name() + ": " + es.size() + " entries · lockout " + bank().lockedOut(Loan.PartyType.COMPANY, target.id()));
                    for (CreditEntry e : es) {
                        manager().msg(player, " - " + e.kind() + " · " + e.detail());
                    }
                } else if (tp != null) {
                    List<CreditEntry> es = bank().creditOf(Loan.PartyType.PLAYER, tp.getUniqueId());
                    manager().msg(player, tp.getName() + ": " + es.size() + " entries · lockout " + bank().lockedOut(Loan.PartyType.PLAYER, tp.getUniqueId()));
                    for (CreditEntry e : es) {
                        manager().msg(player, " - " + e.kind() + " · " + e.detail());
                    }
                } else {
                    manager().msg(player, "&cNo player or company with that name.");
                }
                open(player, holder("bank", co));
            });
            case "bk-mycredit" -> open(player, holder("bank-credit", co));
            case "bk-deposit-pick" -> prompts.ask(player, "Type: <bank name> deposit <amount>  OR  <bank name> withdraw <amount>:", text -> {
                String[] parts = text.trim().split("\\s+");
                if (parts.length >= 3) {
                    String verb = parts[parts.length - 2].toLowerCase();
                    try {
                        double amount = Double.parseDouble(parts[parts.length - 1]);
                        String bankName = String.join(" ", java.util.Arrays.copyOfRange(parts, 0, parts.length - 2));
                        Company bankCo = manager().byName(bankName);
                        if (bankCo == null) {
                            manager().msg(player, "&cNo company named " + bankName + ".");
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
                open(player, holder("borrower", co));
            });
            case "bk-pickbank" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                w.bankId = UUID.fromString(arg);
                open(player, holder("bank-apply", co));
            }
            case "bk-wz-amount" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Loan amount:", amount -> {
                    w.amount = amount;
                    open(player, holder("bank-apply", co));
                });
            }
            case "bk-wz-days" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Term in days (1-90):", amount -> {
                    w.days = Math.max(1, (int) amount);
                    open(player, holder("bank-apply", co));
                });
            }
            case "bk-wz-rate" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                promptAmount(player, "Requested rate per day (clamped to the usury cap):", amount -> {
                    w.rate = amount;
                    open(player, holder("bank-apply", co));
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
                    promptAmount(player, "Equity pledge percent (e.g. 30):", amount -> {
                        w.equityPct = amount;
                        open(player, holder("bank-apply", co));
                    });
                } else if (w.collateral == Loan.CollateralType.CLAIM || w.collateral == Loan.CollateralType.ITEM
                        || w.collateral == Loan.CollateralType.REVENUE) {
                    prompts.ask(player, "Collateral reference (claim key / vault item note / revenue stream; sovereign capital = 'capital:<key>'):", text -> {
                        w.collateralRef = text;
                        open(player, holder("bank-apply", co));
                    });
                } else {
                    open(player, holder("bank-apply", co));
                }
            }
            case "bk-wz-purpose" -> {
                BankWizard w = bankWizards.computeIfAbsent(player.getUniqueId(), k -> new BankWizard());
                prompts.ask(player, "Purpose tag (shown on the credit record):", text -> {
                    w.purpose = text;
                    open(player, holder("bank-apply", co));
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
                open(player, holder("bank-apply", co));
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
                        manager().msg(player, "Application sent to " + bankCo.name() + ".");
                        bankWizards.remove(player.getUniqueId());
                    }
                }
                open(player, holder("borrower", co));
            }
            case "create" -> prompts.ask(player, "Type the name of your new company in chat:", name -> {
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
            case "leave" -> confirm(player, "Leave " + (co == null ? "the company" : co.name()),
                    List.of("You give up your role and access."),
                    () -> {
                        String err = manager().leave(player);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, holder("hub", null));
            case "member" -> {
                Holder h = holder("member", co);
                h.memberId = UUID.fromString(arg);
                open(player, h);
            }
            case "promote" -> {
                Player target = online(arg);
                if (co != null && target != null) {
                    result(player, manager().boardAdd(player, co, target), holder("members", co));
                }
            }
            case "demote" -> {
                Player target = online(arg);
                if (co != null && target != null) {
                    result(player, manager().boardRemove(player, co, target), holder("members", co));
                }
            }
            case "fire" -> {
                Player target = online(arg);
                if (co != null && target != null) {
                    confirm(player, "Fire " + target.getName(),
                            List.of("Removes them from " + co.name() + ".",
                                    "Strikers fired this way cannot rejoin for a while."),
                            () -> {
                                String err = manager().fire(player, co, target);
                                if (err != null) {
                                    manager().msg(player, "&c" + err);
                                }
                            }, holder("members", co));
                }
            }
            case "invite-open" -> {
                Holder h = holder("players", co);
                h.purpose = "invite";
                open(player, h);
            }
            case "player" -> {
                Player target = online(arg);
                if (target == null) {
                    openHub(player);
                } else if ("invite".equals(holder.purpose) && co != null) {
                    result(player, manager().invite(player, co, target), holder("members", co));
                } else if ("appointee".equals(holder.purpose) && co != null) {
                    confirm(player, "Seize " + co.name() + " via debt buyout",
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
                    promptAmount(player, "How much do you deposit into " + co.name() + "?", amount ->
                            result(player, manager().depositToTreasury(player, co, amount), holder("treasury", co)));
                }
            }
            case "withdraw" -> {
                if (co != null) {
                    promptAmount(player, "How much do you withdraw from " + co.name() + "?", amount ->
                            result(player, manager().withdrawFromTreasury(player, co, amount), holder("treasury", co)));
                }
            }
            case "wage" -> {
                if (co != null) {
                    promptAmount(player, "New payday wage per member (0 disables payday):", amount -> {
                        co.setWage(amount);
                        manager().save();
                        manager().msg(player, "Payday wage set to " + CompanyManager.money(amount) + " per member.");
                        open(player, holder("treasury", co));
                    });
                }
            }
            case "debt-pay" -> {
                if (co != null) {
                    promptAmount(player, "How much debt do you pay off?", amount ->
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
                Player target = online(arg);
                if (co != null && target != null) {
                    confirm(player, "Push out the CEO of " + co.name(),
                            List.of(target.getName() + " takes the chair if a majority of the board votes yes.",
                                    "The CEO drops to employee."),
                            () -> {
                                String err = manager().pushoutCall(player, co, target);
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
                    confirm(player, "Settle the strike at " + co.name(),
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
                    confirm(player, "Fire the strikers at " + co.name(),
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
                    confirm(player, "DISBAND " + co.name(),
                            List.of("The company, its claims and its treasury are gone.",
                                    "Escrow on its open contracts is lost."),
                            () -> manager().disbandCompany(co, "disbanded by its CEO", player.getName()),
                            holder("hub", null));
                }
            }
            case "pick" -> {
                Company target = manager().byId(UUID.fromString(arg));
                if (target == null) {
                    openHub(player);
                } else if ("state".equals(holder.purpose)) {
                    open(player, holder("state-target", target));
                } else if ("spy".equals(holder.purpose)) {
                    open(player, holder("rival", target));
                } else if ("mole".equals(holder.purpose)) {
                    confirm(player, "Become a mole for " + target.name(),
                            List.of("You stay an employee of your current company,",
                                    "but secretly report its treasury to " + target.name() + "'s CEO.",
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
                    open(player, holder("view", target));
                }
            }
            case "intel" -> {
                Company mine = own(player);
                Company target = manager().byId(UUID.fromString(arg));
                if (mine != null && target != null) {
                    confirm(player, "Intel mission on " + target.name(),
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
                    confirm(player, "Siphon " + target.name(),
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
                    Holder h = holder("players", target);
                    h.purpose = "appointee";
                    open(player, h);
                }
            }
            case "buyout-dissolve" -> {
                Company target = manager().byId(UUID.fromString(arg));
                if (target != null) {
                    confirm(player, "Dissolve " + target.name() + " via debt buyout",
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
                Holder h = new Holder("contract");
                h.contractId = UUID.fromString(arg);
                open(player, h);
            }
            case "ct-accept" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    result(player, manager().acceptContract(player, ct), holder("contracts", null));
                }
            }
            case "ct-deliver" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    String err = manager().deliverContract(player, ct);
                    if (err != null) {
                        manager().msg(player, "&c" + err);
                    } else {
                        manager().msg(player, "Delivered. Progress: " + ct.delivered() + "/" + ct.amount());
                    }
                    Holder h = new Holder("contract");
                    h.contractId = ct.id();
                    open(player, h);
                }
            }
            case "ct-done" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    result(player, manager().requestCompletion(player, ct), holder("contracts", null));
                }
            }
            case "ct-confirm" -> {
                Contract ct = manager().contracts().get(UUID.fromString(arg));
                if (ct != null) {
                    result(player, manager().confirmContract(player, ct), holder("contracts", null));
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
                open(player, holder("post", null));
            }
            case "wz-poster" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                wz.posterType = switch (wz.posterType) {
                    case PLAYER -> Contract.PosterType.COMPANY;
                    case COMPANY -> Contract.PosterType.FACTION;
                    case FACTION -> Contract.PosterType.PLAYER;
                };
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
                prompts.ask(player, "Material to deliver (e.g. IRON_ORE):", itemName ->
                        prompts.ask(player, "How many?", amountText -> {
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
                promptAmount(player, "Contract reward (escrowed now):", amount -> {
                    wz.reward = amount;
                    open(player, holder("post", null));
                });
            }
            case "wz-desc" -> {
                ContractWizard wz = wizards.computeIfAbsent(player.getUniqueId(), k -> new ContractWizard());
                prompts.ask(player, "Short contract description:", text -> {
                    wz.description = text.length() > 48 ? text.substring(0, 48) : text;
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
            case "st-charter-grant" -> stateAction(player, holder, arg, "charter-grant");
            case "st-charter-revoke" -> stateAction(player, holder, arg, "charter-revoke");
            case "st-monopoly" -> stateAction(player, holder, arg, "monopoly");
            case "st-bless" -> stateAction(player, holder, arg, "bless");
            case "st-unholy" -> stateAction(player, holder, arg, "unholy");
            case "st-vassal" -> stateAction(player, holder, arg, "vassal");
            case "st-requisition" -> stateAction(player, holder, arg, "requisition");
            case "st-nationalize" -> stateAction(player, holder, arg, "nationalize");
            case "st-collectivize" -> stateAction(player, holder, arg, "collectivize");
            default -> {
                // Unknown action: ignore.
            }
        }
    }

    private void stateAction(Player player, Holder holder, String companyId, String what) {
        Company target = manager().byId(UUID.fromString(companyId));
        if (target == null) {
            openHub(player);
            return;
        }
        Holder backTo = holder("state-target", target);
        switch (what) {
            case "tenancy-grant" -> result(player, manager().tenancyGrant(player, target), backTo);
            case "charter-grant" -> result(player, manager().charterGrant(player, target), backTo);
            case "monopoly" -> result(player, manager().monopolyGrant(player, target), backTo);
            case "bless" -> result(player, manager().bless(player, target), backTo);
            case "unholy" -> result(player, manager().declareUnholy(player, target), backTo);
            case "vassal" -> result(player, manager().vassalGrant(player, target), backTo);
            case "collectivize" -> result(player, manager().collectivizeCall(player, target), backTo);
            case "tenancy-revoke" -> confirm(player, "Revoke tenancy of " + target.name(),
                    List.of("Their claims in your land enter the eviction grace period."),
                    () -> {
                        String err = manager().tenancyRevoke(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "charter-revoke" -> confirm(player, "Revoke the charter of " + target.name(),
                    List.of("If their HQ sits in your land, its eviction grace starts."),
                    () -> {
                        String err = manager().charterRevoke(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "requisition" -> confirm(player, "Requisition land from " + target.name(),
                    List.of("Seizes their non-HQ claims in your territory.",
                            "Compensation is paid from your faction treasury."),
                    () -> {
                        String err = manager().requisition(player, target);
                        if (err != null) {
                            manager().msg(player, "&c" + err);
                        }
                    }, backTo);
            case "nationalize" -> confirm(player, "NATIONALIZE " + target.name(),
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
