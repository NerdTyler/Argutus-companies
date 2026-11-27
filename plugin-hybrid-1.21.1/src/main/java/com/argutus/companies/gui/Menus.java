package com.argutus.companies.gui;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.logic.Industries;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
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
