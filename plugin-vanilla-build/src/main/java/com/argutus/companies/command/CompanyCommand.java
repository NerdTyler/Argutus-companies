package com.argutus.companies.command;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.BankManager;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.MarketManager;
import com.argutus.companies.gui.Menus;
import com.argutus.companies.logic.BankMath;
import com.argutus.companies.logic.DonationMath;
import com.argutus.companies.logic.Industries;
import com.argutus.companies.logic.MarketMath;
import com.argutus.companies.logic.MemberRecords;
import com.argutus.companies.logic.RepeatConfirm;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import com.argutus.companies.model.CreditEntry;
import com.argutus.companies.model.DepositAccount;
import com.argutus.companies.model.Loan;
import com.argutus.companies.model.LoanApplication;
import com.argutus.companies.model.MarketListing;
import com.argutus.companies.model.Role;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * /company command layer. The GUI (SPEC section 13A) is the primary
 * interface; these commands are the same service layer exposed for
 * console, RCON, admins and keyboard-first players. Running /company
 * with no arguments as a player opens the GUI hub.
 */
public final class CompanyCommand implements CommandExecutor, TabCompleter {

    private final ArgutusCompanies plugin;

    /** Quoted text market trades awaiting their confirm run (SPEC 19.12/F1 parity). */
    private final Map<UUID, String> pendingTrades = new HashMap<>();

    /**
     * Armed repeat-to-confirm state for the text bank forgive leg
     * (audit-fix SMALL-1): one armed confirm per player, keyed by
     * the loan's full id, expiring after RepeatConfirm's window.
     */
    private final Map<UUID, RepeatConfirm.Armed> pendingForgives = new HashMap<>();

    /**
     * Armed repeat-to-confirm state for the sovereign charter leg
     * (SPEC 28): one armed quote per CEO, keyed by the exact
     * town/government/flags, expiring after RepeatConfirm's window.
     * Arming one charter never confirms a different one.
     */
    private final Map<UUID, RepeatConfirm.Armed> pendingCharters = new HashMap<>();

    public CompanyCommand(ArgutusCompanies plugin) {
        this.plugin = plugin;
    }

    private CompanyManager manager() {
        return plugin.manager();
    }

    private void tell(CommandSender sender, String text) {
        sender.sendMessage(CompanyManager.color("&6[C] &f" + text));
    }

    private void err(CommandSender sender, String error) {
        if (error != null) {
            tell(sender, "&c" + error);
        }
    }

    private Company own(Player player) {
        return manager().companyOf(player.getUniqueId());
    }

    private Company needOwn(Player player) {
        Company co = own(player);
        if (co == null) {
            tell(player, "&cYou do not belong to a company.");
        }
        return co;
    }

    /** Company names may contain spaces: join the tail of the args. */
    private static String joinFrom(String[] args, int from) {
        return String.join(" ", Arrays.copyOfRange(args, from, args.length));
    }

    private static String joinRange(String[] args, int from, int toExclusive) {
        return String.join(" ", Arrays.copyOfRange(args, from, toExclusive));
    }

    private Company named(CommandSender sender, String name) {
        // Section 20.8 (J4): an ambiguous bare name refuses and lists
        // both companies with their founding tags + short UUIDs.
        java.util.List<Company> matches = manager().nameMatches(name);
        if (matches.size() > 1) {
            tell(sender, "&c\"" + name + "\" is ambiguous - it matches more than one company:");
            for (Company co : matches) {
                tell(sender, "&c  " + manager().displayNameOf(co) + " (" + co.id().toString().substring(0, 8) + ")");
            }
            tell(sender, "&cUse the [Hybrid]/[Vanilla] tag or the short UUID to pick one.");
            return null;
        }
        Company co = matches.isEmpty() ? null : matches.get(0);
        if (co == null) {
            tell(sender, "&cNo company named " + name + ".");
        }
        return co;
    }

    private Player online(CommandSender sender, String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            tell(sender, "&cPlayer " + name + " is not online.");
        }
        return p;
    }

    /** A company's member records as UUID -> display name, built from the records themselves. */
    private Map<UUID, String> recordNames(Company co, boolean boardOnly) {
        Map<UUID, String> names = new HashMap<>();
        for (UUID id : boardOnly ? co.board() : co.allMembers()) {
            names.put(id, manager().playerName(id));
        }
        return names;
    }

    /**
     * Resolve a typed name against a company's member RECORDS
     * (1.3.12, shipped-code audit NEW-1): fire / board / pushout
     * act on the record through CompanyManager's UUID overloads —
     * the same reach the GUI member screen has — so an offline
     * member is as manageable by text as by menu. The manager's
     * own role and scope gates judge the resolved record, exactly
     * as they judge the GUI's clicks. Null (with the refusal
     * spoken) when no record carries the name, or when two do.
     */
    private UUID memberRecord(CommandSender sender, Company co, String name) {
        MemberRecords.Resolution r = MemberRecords.resolve(recordNames(co, false), name);
        switch (r.kind()) {
            case FOUND -> {
                return r.id();
            }
            case AMBIGUOUS -> {
                tell(sender, "&cMore than one member record is named " + name
                        + " - manage that member from the GUI, which addresses records directly.");
                return null;
            }
            default -> {
                tell(sender, "&c" + name + " is not in your company.");
                return null;
            }
        }
    }

    /** Tab-completion offers for a record act: the company's own record names (offline included). */
    private List<String> memberCompletion(CommandSender sender, boolean boardOnly) {
        if (!(sender instanceof Player p)) {
            return List.of();
        }
        Company co = manager().companyOf(p.getUniqueId());
        if (co == null) {
            return List.of();
        }
        return MemberRecords.completionNames(recordNames(co, boardOnly));
    }

    private Double amount(CommandSender sender, String text) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            tell(sender, "&cThat is not a number.");
            return null;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (sender instanceof Player player) {
                plugin.menus().openHub(player);
            } else {
                help(sender);
            }
            return true;
        }
        String sub = args[0].toLowerCase();
        if (sub.equals("admin")) {
            return admin(sender, Arrays.copyOfRange(args, 1, args.length));
        }
        if (!(sender instanceof Player player)) {
            // Console/RCON gets the read-only views plus admin (above).
            if (sub.equals("list")) {
                tell(sender, "Companies (" + manager().companies().size() + "):");
                for (Company co : manager().companies().values()) {
                    tell(sender, " - " + co.name() + " · CEO " + manager().playerName(co.ceo())
                            + " · " + co.claims().size() + " claims · treasury " + CompanyManager.money(co.treasury()));
                }
            } else if (sub.equals("bank") && args.length >= 2 && args[1].equalsIgnoreCase("admin")) {
                bankAdmin(sender, Arrays.copyOfRange(args, 2, args.length));
            } else if (sub.equals("market") && args.length >= 2 && args[1].equalsIgnoreCase("admin")) {
                marketAdmin(sender, Arrays.copyOfRange(args, 2, args.length));
            } else if (sub.equals("market")) {
                tell(sender, "Stock market views need a player. Console: /company market admin close|npctrader|ceiling|audit");
            } else if (sub.equals("bank")) {
                tell(sender, "Banking views need a player. Console: /company bank admin audit|freeze|thaw|courtorder|forcestate ...");
            } else if (sub.equals("info") && args.length >= 2) {
                Company co = named(sender, joinFrom(args, 1));
                if (co != null) {
                    info(sender, co);
                }
            } else {
                tell(sender, "That command needs a player. Console: /company info|list|admin ...");
            }
            return true;
        }
        switch (sub) {
            case "help" -> help(sender);
            case "gui" -> plugin.menus().openHub(player);
            case "create" -> {
                if (args.length < 2) {
                    tell(sender, "Usage: /company create <name>");
                } else {
                    String name = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
                    err(sender, manager().createCompany(player, name));
                }
            }
            case "disband" -> {
                Company co = needOwn(player);
                if (co != null) {
                    if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                        tell(sender, "&cOnly the CEO can disband the company.");
                    } else if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
                        tell(sender, "&cThis dissolves " + co.name() + " permanently. Run /company disband confirm to proceed.");
                    } else {
                        err(sender, manager().disbandByCeo(player, co));
                    }
                }
            }
            case "info" -> {
                Company co = args.length >= 2 ? named(sender, joinFrom(args, 1)) : needOwn(player);
                if (co != null) {
                    info(sender, co);
                }
            }
            case "list" -> {
                tell(sender, "Companies (" + manager().companies().size() + "):");
                for (Company co : manager().companies().values()) {
                    tell(sender, " - " + co.name() + " · CEO " + manager().playerName(co.ceo())
                            + " · " + co.claims().size() + " claims · treasury " + CompanyManager.money(co.treasury()));
                }
            }
            case "members" -> {
                Company co = needOwn(player);
                if (co != null) {
                    roster(sender, co);
                }
            }
            case "claims" -> {
                Company co = needOwn(player);
                if (co != null) {
                    claimsList(sender, co);
                }
            }
            case "invite" -> {
                Company co = needOwn(player);
                Player target = args.length >= 2 ? online(sender, args[1]) : null;
                if (co != null && target != null) {
                    err(sender, manager().invite(player, co, target));
                }
            }
            case "accept" -> err(sender, manager().acceptInvite(player));
            case "leave" -> err(sender, manager().leave(player));
            case "fire" -> {
                Company co = needOwn(player);
                if (co != null) {
                    if (args.length < 2) {
                        tell(sender, "Usage: /company fire <player>");
                    } else {
                        UUID target = memberRecord(sender, co, args[1]);
                        if (target != null) {
                            err(sender, manager().fire(player, co, target));
                        }
                    }
                }
            }
            case "board" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 3
                        && (args[1].equalsIgnoreCase("add") || args[1].equalsIgnoreCase("remove"))) {
                    UUID target = memberRecord(sender, co, args[2]);
                    if (target != null) {
                        if (args[1].equalsIgnoreCase("add")) {
                            err(sender, manager().boardAdd(player, co, target));
                        } else {
                            err(sender, manager().boardRemove(player, co, target));
                        }
                    }
                } else {
                    tell(sender, "Usage: /company board add|remove <player>");
                }
            }
            case "deposit" -> {
                Company co = needOwn(player);
                Double amt = args.length >= 2 ? amount(sender, args[1]) : null;
                if (co != null && amt != null) {
                    err(sender, manager().depositToTreasury(player, co, amt));
                }
            }
            case "withdraw" -> {
                Company co = needOwn(player);
                Double amt = args.length >= 2 ? amount(sender, args[1]) : null;
                if (co != null && amt != null) {
                    err(sender, manager().withdrawFromTreasury(player, co, amt));
                }
            }
            case "balance" -> {
                Company co = needOwn(player);
                if (co != null) {
                    tell(sender, co.name() + " treasury: " + CompanyManager.money(co.treasury())
                            + (co.inDebt() ? " · &cDebt: " + CompanyManager.money(co.debt()) : ""));
                }
            }
            case "wage" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 3 && args[1].equalsIgnoreCase("set")) {
                    Role role = co.roleOf(player.getUniqueId());
                    Double amt = amount(sender, args[2]);
                    if (role == null || !role.atLeast(Role.BOARD)) {
                        tell(sender, "&cOnly the CEO and board set wages.");
                    } else if (manager().sharedRefusalOrNull() != null) {
                        // The wage lives on the shared record: refused degraded (20.10).
                        err(sender, manager().sharedRefusalOrNull());
                    } else if (amt != null) {
                        manager().refreshCompany(co);
                        co.setWage(amt);
                        manager().save();
                        tell(sender, "Payday wage set to " + CompanyManager.money(amt) + " per member.");
                    }
                } else {
                    tell(sender, "Usage: /company wage set <amount>");
                }
            }
            case "claim" -> {
                Company co = needOwn(player);
                if (co != null) {
                    err(sender, manager().claim(player, co));
                }
            }
            case "unclaim" -> {
                Company co = needOwn(player);
                if (co != null) {
                    err(sender, manager().unclaim(player, co));
                }
            }
            case "sethq" -> {
                Company co = needOwn(player);
                if (co != null) {
                    err(sender, manager().setHq(player, co));
                }
            }
            case "sethome" -> {
                Company co = needOwn(player);
                if (co != null) {
                    err(sender, manager().setHome(player, co));
                }
            }
            case "home" -> {
                Company co = needOwn(player);
                if (co != null) {
                    err(sender, manager().homeTeleport(player, co));
                }
            }
            case "industry" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 3 && args[1].equalsIgnoreCase("set")) {
                    err(sender, manager().setIndustry(player, co, args[2]));
                } else {
                    tell(sender, "Usage: /company industry set <miner|woodcutter|digger|farmer|fisher|hunter|banking|builder>");
                }
            }
            case "storage" -> {
                Company co = needOwn(player);
                if (co != null) {
                    manager().openStorage(player, co);
                }
            }
            case "sell" -> {
                Company co = needOwn(player);
                if (co != null) {
                    tell(sender, manager().sellIndustryGoods(player, co));
                }
            }
            case "tenancy" -> {
                if (args.length >= 3) {
                    Company target = named(sender, joinFrom(args, 2));
                    if (target != null) {
                        if (args[1].equalsIgnoreCase("grant")) {
                            err(sender, manager().tenancyGrant(player, target));
                        } else if (args[1].equalsIgnoreCase("revoke")) {
                            err(sender, manager().tenancyRevoke(player, target));
                        } else {
                            tell(sender, "Usage: /company tenancy grant|revoke <company>");
                        }
                    }
                } else {
                    tell(sender, "Usage: /company tenancy grant|revoke <company>");
                }
            }
            case "charter" -> {
                // Two charters share the verb (SPEC 28): the state
                // action grant|revoke <company> (faction leadership,
                // pre-existing) and the CEO's sovereign charter
                // <town> <government> [secede] [dissolve]. grant/revoke
                // as the second token is always the state action, so
                // a town literally named "grant ..." charters through
                // the GUI tile instead (named limit, SPEC 28).
                if (args.length >= 2 && (args[1].equalsIgnoreCase("grant")
                        || args[1].equalsIgnoreCase("revoke"))) {
                    if (args.length >= 3) {
                        Company target = named(sender, joinFrom(args, 2));
                        if (target != null) {
                            if (args[1].equalsIgnoreCase("grant")) {
                                err(sender, manager().charterGrant(player, target));
                            } else {
                                err(sender, manager().charterRevoke(player, target));
                            }
                        }
                    } else {
                        tell(sender, "Usage: /company charter grant|revoke <company>");
                    }
                } else if (args.length >= 2 && (args[1].equalsIgnoreCase("terms")
                        || args[1].equalsIgnoreCase("rent")
                        || args[1].equalsIgnoreCase("renew")
                        || args[1].equalsIgnoreCase("farm"))) {
                    // SPEC 30 charter history shares the verb; these
                    // reserved words route here (a town so named
                    // charters through the GUI, as with grant/revoke).
                    charterHistory(sender, player, args);
                } else {
                    charterFaction(sender, player, args);
                }
            }
            case "monopoly" -> {
                if (args.length >= 3 && args[1].equalsIgnoreCase("grant")) {
                    Company target = named(sender, joinFrom(args, 2));
                    if (target != null) {
                        err(sender, manager().monopolyGrant(player, target));
                    }
                } else {
                    tell(sender, "Usage: /company monopoly grant <company>");
                }
            }
            case "bless" -> {
                Company target = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (target != null) {
                    err(sender, manager().bless(player, target));
                }
            }
            case "unholy" -> {
                Company target = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (target != null) {
                    err(sender, manager().declareUnholy(player, target));
                }
            }
            case "vassal" -> {
                Company target = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (target != null) {
                    err(sender, manager().vassalGrant(player, target));
                }
            }
            case "requisition" -> {
                Company target = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (target != null) {
                    err(sender, manager().requisition(player, target));
                }
            }
            case "nationalize" -> {
                Company target = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (target != null) {
                    err(sender, manager().nationalize(player, target));
                }
            }
            case "collectivize" -> {
                if (args.length >= 2 && args[1].equalsIgnoreCase("vote")) {
                    Company co = needOwn(player);
                    if (co != null) {
                        err(sender, manager().collectivizeVote(player, co));
                    }
                } else if (args.length >= 3 && args[1].equalsIgnoreCase("call")) {
                    Company target = named(sender, joinFrom(args, 2));
                    if (target != null) {
                        err(sender, manager().collectivizeCall(player, target));
                    }
                } else {
                    tell(sender, "Usage: /company collectivize call <company> | vote");
                }
            }
            case "pushout" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 2) {
                    if (args[1].equalsIgnoreCase("vote")) {
                        err(sender, manager().pushoutVote(player, co));
                    } else if (args[1].equalsIgnoreCase("call") && args.length >= 3) {
                        UUID target = memberRecord(sender, co, args[2]);
                        if (target != null) {
                            err(sender, manager().pushoutCall(player, co, target));
                        }
                    } else {
                        tell(sender, "Usage: /company pushout call <boardMember> | vote");
                    }
                }
            }
            case "strike" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 2) {
                    switch (args[1].toLowerCase()) {
                        case "call" -> err(sender, manager().strikeCall(player, co));
                        case "settle" -> err(sender, manager().strikeSettle(player, co));
                        case "fire" -> err(sender, manager().strikeFire(player, co));
                        default -> tell(sender, "Usage: /company strike call|settle|fire");
                    }
                }
            }
            case "debt" -> debt(sender, player, args);
            case "contract" -> contract(sender, player, args);
            case "spy" -> spy(sender, player, args);
            case "bank" -> bank(sender, player, args);
            case "market" -> market(sender, player, args);
            case "town" -> town(sender, player, args);
            default -> help(sender);
        }
        return true;
    }

    /**
     * SPEC 27: /company town <args...> forwards to NPCs'
     * companyTownCommand(playerId, args) — the subcommands (found,
     * list, info, policy, treasury, rename, transfer, dissolve)
     * live NPCs-side, where the town record does. Companies only
     * gates the toggle and prints the lines NPCs returns; absent
     * NPCs is a clean refusal, never a stack trace.
     */
    private void town(CommandSender sender, Player player, String[] args) {
        if (!manager().companyTownsEnabled()) {
            tell(sender, "&c" + com.argutus.companies.logic.CompanyTownMath.DISABLED_REFUSAL);
            return;
        }
        String[] tail = Arrays.copyOfRange(args, 1, args.length);
        List<String> lines = manager().npcsHook() == null ? null
                : manager().npcsHook().companyTownCommand(player.getUniqueId(), tail);
        if (lines == null) {
            tell(sender, "&c" + com.argutus.companies.logic.CompanyTownMath.ABSENT_REFUSAL);
            return;
        }
        if (lines.isEmpty()) {
            tell(sender, com.argutus.companies.logic.CompanyTownMath.usage());
            return;
        }
        for (String line : lines) {
            tell(sender, line);
        }
    }

    /**
     * SPEC 28: /company charter <town> <government> [secede]
     * [dissolve] — the CEO charters a company town into a sovereign
     * faction of a company-friendly government. Two-step: the first
     * run prints the quote (25,000 endowment, secession note,
     * state-linked vs dissolve) and arms it; repeating the exact
     * command (or appending confirm) inside the window executes
     * through CompanyManager.charterFaction, which re-judges the
     * CEO gate and the government list at the act.
     */
    private void charterFaction(CommandSender sender, Player player, String[] args) {
        if (!manager().companyCharterEnabled()) {
            tell(sender, "&c" + com.argutus.companies.logic.CompanyCharterMath.DISABLED_REFUSAL);
            return;
        }
        Company co = needOwn(player);
        if (co == null) {
            return;
        }
        manager().refreshCompany(co);
        if (co.roleOf(player.getUniqueId()) != Role.CEO) {
            tell(sender, "&cOnly the CEO can charter a sovereign faction for the company.");
            return;
        }
        var parse = com.argutus.companies.logic.CompanyCharterMath.parse(
                Arrays.copyOfRange(args, 1, args.length));
        if (parse == null) {
            tell(sender, com.argutus.companies.logic.CompanyCharterMath.usage());
            return;
        }
        List<String> governments = manager().charterGovernments();
        if (!governments.contains(parse.government())) {
            tell(sender, "&c" + parse.government() + " is not a company-friendly government."
                    + " A company may charter only: "
                    + (governments.isEmpty() ? "(none - the local list and ArgutusNPCs disagree)"
                            : String.join(", ", governments)) + ".");
            return;
        }
        if (manager().npcsHook() == null || !manager().npcsHook().companyChartersAvailable()) {
            tell(sender, "&c" + com.argutus.companies.logic.CompanyCharterMath.ABSENT_REFUSAL);
            return;
        }
        long now = System.currentTimeMillis();
        if (RepeatConfirm.matches(pendingCharters.get(player.getUniqueId()), parse.key(), now)) {
            pendingCharters.remove(player.getUniqueId());
            for (String line : manager().charterFaction(player, co, parse)) {
                tell(sender, line);
            }
            return;
        }
        if (parse.confirm()) {
            tell(sender, "&cNo matching charter quote - run it without 'confirm' first to see the quote.");
            return;
        }
        for (String line : com.argutus.companies.logic.CompanyCharterMath
                .confirmLines(co.name(), parse, co.treasury())) {
            tell(sender, line);
        }
        pendingCharters.put(player.getUniqueId(), RepeatConfirm.arm(parse.key(), now));
        tell(sender, "&eRun " + parse.command() + " again within "
                + (RepeatConfirm.WINDOW_MILLIS / 1000) + " seconds to confirm.");
    }


    /**
     * SPEC 30: /company charter terms [company] | rent [token] |
     * renew accept|counter|relocate | farm grant <company> [share%] |
     * farm revoke <company> | farm info. Rent/renew are CEO acts on
     * the caller's own company; farm grant/revoke are faction
     * leadership acts on the target (the farming CEO may surrender).
     */
    private void charterHistory(CommandSender sender, Player player, String[] args) {
        switch (args[1].toLowerCase()) {
            case "terms" -> {
                Company co = args.length >= 3 ? named(sender, joinFrom(args, 2)) : needOwn(player);
                if (co != null) {
                    manager().charterTermsLines(co).forEach(line -> tell(sender, line));
                }
            }
            case "rent" -> {
                Company co = needOwn(player);
                if (co == null) {
                    return;
                }
                if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                    tell(sender, "&cOnly the CEO pays charter rent.");
                    return;
                }
                boolean token = args.length >= 3 && args[2].equalsIgnoreCase("token");
                tell(sender, manager().payCharterRentFor(player, co, null, token));
            }
            case "renew" -> {
                Company co = needOwn(player);
                if (co == null) {
                    return;
                }
                if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                    tell(sender, "&cOnly the CEO negotiates the charter renewal.");
                    return;
                }
                if (args.length < 3) {
                    tell(sender, "Usage: /company charter renew accept|counter|relocate");
                    return;
                }
                tell(sender, manager().renewCharterFor(co, null, args[2]));
            }
            case "farm" -> {
                if (args.length >= 3 && args[2].equalsIgnoreCase("info")) {
                    Company co = needOwn(player);
                    if (co != null) {
                        manager().charterTermsLines(co).forEach(line -> tell(sender, line));
                    }
                } else if (args.length >= 4 && args[2].equalsIgnoreCase("grant")) {
                    // farm grant <company...> [share%] - a trailing
                    // number is the share, the rest is the name.
                    Double share = null;
                    int nameEnd = args.length;
                    try {
                        share = Double.parseDouble(args[args.length - 1].replace("%", ""));
                        nameEnd = args.length - 1;
                    } catch (NumberFormatException ignored) {
                    }
                    Company target = named(sender, joinRange(args, 3, nameEnd));
                    if (target != null) {
                        err(sender, manager().taxFarmGrant(player, target, share));
                    }
                } else if (args.length >= 4 && args[2].equalsIgnoreCase("revoke")) {
                    Company target = named(sender, joinFrom(args, 3));
                    if (target != null) {
                        err(sender, manager().taxFarmRevoke(player, target));
                    }
                } else {
                    tell(sender, "Usage: /company charter farm grant <company> [share%] | "
                            + "farm revoke <company> | farm info");
                }
            }
            default -> tell(sender, "Usage: /company charter terms|rent [token]|"
                    + "renew accept|counter|relocate|farm grant|revoke|info");
        }
    }

    private void debt(CommandSender sender, Player player, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("pay")) {
            Company co = needOwn(player);
            Double amt = args.length >= 3 ? amount(sender, args[2]) : null;
            if (co != null && amt != null) {
                err(sender, manager().debtPay(player, co, amt));
            }
            return;
        }
        if (args.length >= 4 && args[1].equalsIgnoreCase("buyout")) {
            // buyout <company name...> seize <appointee> | buyout <company name...> dissolve
            String last = args[args.length - 1].toLowerCase();
            String secondLast = args[args.length - 2].toLowerCase();
            String mode;
            String name;
            Player appointee = null;
            if (last.equals("dissolve")) {
                mode = "dissolve";
                name = joinRange(args, 2, args.length - 1);
            } else if (secondLast.equals("seize")) {
                mode = "seize";
                name = joinRange(args, 2, args.length - 2);
                appointee = online(sender, args[args.length - 1]);
                if (appointee == null) {
                    return;
                }
            } else {
                tell(sender, "Usage: /company debt buyout <company> seize <appointee> | dissolve");
                return;
            }
            Company target = named(sender, name);
            if (target == null) {
                return;
            }
            err(sender, manager().debtBuyout(player, target, mode, appointee));
            return;
        }
        tell(sender, "Usage: /company debt pay <amount> | buyout <company> seize <appointee> | buyout <company> dissolve");
    }

    private void contract(CommandSender sender, Player player, String[] args) {
        if (args.length < 2 || args[1].equalsIgnoreCase("list")) {
            manager().refreshContracts(); // the board prints the shared book, not the cache (22.2)
            tell(sender, "Contracts board (" + manager().contracts().size() + "):");
            for (Contract ct : manager().contracts().values()) {
                String line = " - [" + ct.id().toString().substring(0, 8) + "] " + ct.state() + " · "
                        + ct.kind() + " · " + CompanyManager.money(ct.reward()) + " · " + ct.description()
                        + " · by " + ct.posterName();
                // Section 22 (1.3.19): the origin-server tag - one
                // board across both servers, delivery physical on
                // the origin server.
                if (ct.originServer() != null) {
                    line += " · posted on " + ct.originServer();
                }
                // Audit-fix SMALL-2: the §71 gift flag prints on the
                // text board too, matching the GUI lore's wording
                // (SPEC §71.6 note item 2 claims both legs).
                if (ct.giftDeclared()) {
                    line += " · " + DonationMath.GIFT_DECLARED_MARKER;
                }
                // Full-audit V-04: expiry rides the board line — the
                // GUI lore prints "Expires in Nh" (contractLore) and
                // the text leg had it nowhere.
                line += " · expires in "
                        + Math.max(0, (ct.expiresAt() - System.currentTimeMillis()) / 3_600_000) + "h";
                if (ct.originTown() != null) {
                    line += " · from " + ct.originLine();
                }
                if (ct.deliveryLine() != null) {
                    line += " · deliver to " + ct.deliveryLine();
                }
                tell(sender, line);
            }
            return;
        }
        switch (args[1].toLowerCase()) {
            case "post" -> {
                // post <player|company|faction> <delivery|service> <reward> [item] [amount] [open|closed] <description...>
                if (args.length < 5) {
                    tell(sender, "Usage: /company contract post <player|company|faction> <delivery|service> <reward> [item amount] [open|closed] <description...>");
                    return;
                }
                Contract.PosterType type;
                try {
                    type = Contract.PosterType.valueOf(args[2].toUpperCase());
                } catch (IllegalArgumentException e) {
                    tell(sender, "&cPoster must be player, company or faction.");
                    return;
                }
                Contract.Kind kind;
                try {
                    kind = Contract.Kind.valueOf(args[3].toUpperCase());
                } catch (IllegalArgumentException e) {
                    tell(sender, "&cKind must be delivery or service.");
                    return;
                }
                Double reward = amount(sender, args[4]);
                if (reward == null) {
                    return;
                }
                int idx = 5;
                String item = null;
                int qty = 0;
                if (kind == Contract.Kind.DELIVERY) {
                    if (args.length < idx + 2) {
                        tell(sender, "&cDelivery contracts need an item and an amount.");
                        return;
                    }
                    item = args[idx++].toUpperCase();
                    try {
                        qty = Integer.parseInt(args[idx++]);
                    } catch (NumberFormatException e) {
                        tell(sender, "&cThat amount is not a number.");
                        return;
                    }
                }
                boolean open = false;
                if (idx < args.length && (args[idx].equalsIgnoreCase("open") || args[idx].equalsIgnoreCase("closed"))) {
                    open = args[idx].equalsIgnoreCase("open");
                    idx++;
                }
                String description = idx < args.length
                        ? String.join(" ", Arrays.copyOfRange(args, idx, args.length)) : "Contract";
                err(sender, manager().postContract(player, type, kind, item, qty, description, reward, open, 0));
            }
            case "accept" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    // §71 (1.3.14): a trailing "gift" declares the
                    // contract a gift at acceptance (CEO-only,
                    // faction-posted only, irrevocable) — the text
                    // twin of the GUI's Accept-as-GIFT toggle.
                    boolean gift = args.length >= 4 && args[args.length - 1].equalsIgnoreCase("gift");
                    err(sender, manager().acceptContract(player, ct, gift));
                }
            }
            case "deliver" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    String e = manager().deliverContract(player, ct);
                    if (e != null) {
                        err(sender, e);
                    } else {
                        tell(sender, "Delivered. Progress: " + ct.delivered() + "/" + ct.amount() + ". " + manager().depositJurisdictionLine(ct));
                    }
                }
            }
            case "done" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    err(sender, manager().requestCompletion(player, ct));
                }
            }
            case "confirm" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    err(sender, manager().confirmContract(player, ct));
                }
            }
            case "cancel" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    err(sender, manager().cancelContract(player, ct));
                }
            }
            default -> tell(sender, "Usage: /company contract list|post|accept|deliver|done|confirm|cancel ...");
        }
    }

    private Contract shortContract(CommandSender sender, String[] args) {
        if (args.length < 3) {
            tell(sender, "&cGive the contract's short id (see /company contract list).");
            return null;
        }
        Contract ct = manager().contractByShortId(args[2]);
        if (ct == null) {
            tell(sender, "&cNo open contract with that id.");
        }
        return ct;
    }

    private void spy(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            tell(sender, "Usage: /company spy intel|siphon <company> | mole <company> | mole end");
            return;
        }
        switch (args[1].toLowerCase()) {
            case "intel" -> {
                Company mine = needOwn(player);
                Company target = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (mine != null && target != null) {
                    tell(sender, manager().spyIntel(player, mine, target));
                }
            }
            case "siphon" -> {
                Company mine = needOwn(player);
                Company target = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (mine != null && target != null) {
                    tell(sender, manager().spySiphon(player, mine, target));
                }
            }
            case "mole" -> {
                if (args.length >= 3 && args[2].equalsIgnoreCase("end")) {
                    manager().moleRemove(player.getUniqueId());
                    manager().save();
                    tell(sender, "Mole service ended.");
                } else if (args.length >= 3) {
                    Company home = named(sender, joinFrom(args, 2));
                    if (home != null) {
                        err(sender, manager().moleRegister(player, home));
                        if (manager().isMole(player.getUniqueId())) {
                            tell(sender, "You are now a mole. Say nothing.");
                        }
                    }
                } else {
                    tell(sender, "Usage: /company spy mole <companyYouServe> | mole end");
                }
            }
            default -> tell(sender, "Usage: /company spy intel|siphon <company> | mole <company> | mole end");
        }
    }

    // ---------- stock market (SPEC section 19.12: full text parity with the Market GUI) ----------

    private MarketManager market() {
        return plugin.market();
    }

    private void market(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            tell(sender, "Usage: /company market list|info|earnings|portfolio|buy|sell|short|cover|margin|bond|index|option|future|proxy|bank|listcompany|delist|dividend|control|boardclaim|admin");
            return;
        }
        switch (args[1].toLowerCase()) {
            case "list" -> {
                List<Company> listed = market().listedCompanies();
                if (listed.isEmpty()) {
                    tell(sender, "No companies are listed on the stock market yet.");
                }
                for (Company co : listed) {
                    MarketListing l = market().listing(co);
                    double chg = l.prevPrice() > 0 ? (l.lastPrice() - l.prevPrice()) / l.prevPrice() * 100.0 : 0;
                    tell(sender, " - " + co.name() + " · " + CompanyManager.money(l.lastPrice()) + "/share ("
                            + String.format("%+.1f", chg) + "% at the close) · " + l.outstanding()
                            + " shares out · treasury " + CompanyManager.money(co.treasury()));
                }
                tell(sender, market().marketWaveBLine());
                tell(sender, market().indexLine());
                tell(sender, market().futuresLine());
            }
            case "info" -> {
                Company co = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (co != null) {
                    marketInfo(sender, co);
                }
            }
            case "earnings" -> {
                Company co = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (co != null) {
                    // SPEC 31: earnings report + maker readout, same
                    // lines the close publishes and the GUI tile shows.
                    tell(sender, market().earningsReportLine(co.id()));
                    tell(sender, market().marketMakerLine(co.id()));
                }
            }
            case "portfolio" -> {
                String mode = args.length >= 3 ? args[2] : "self";
                MarketMath.Holder h = market().resolveHolder(player, mode);
                if (h == null) {
                    tell(sender, "&cYou have no " + mode + " to hold shares for.");
                    return;
                }
                tell(sender, "Portfolio of " + market().holderName(h) + ":");
                boolean any = false;
                for (Company co : market().listedCompanies()) {
                    MarketListing l = market().listing(co);
                    int shares = l.sharesOf(h.key());
                    if (shares > 0) {
                        any = true;
                        tell(sender, " - " + co.name() + ": " + shares + " shares · worth "
                                + CompanyManager.money(shares * l.lastPrice()) + " at the close price");
                    }
                }
                if (!any) {
                    tell(sender, " (no holdings)");
                }
                for (Company co : market().listedCompanies()) {
                    MarketListing l = market().listing(co);
                    if (l.shorts().containsKey(h.key())) {
                        tell(sender, " - " + market().marginLine(h, co));
                    }
                }
                tell(sender, " - Bonds held: " + CompanyManager.money(market().bondValueOf(h)) + " market value");
                tell(sender, " - " + market().indexPositionLine(h));
                tell(sender, " - Options held: " + CompanyManager.money(market().optionValueOf(h, null))
                        + " mark-to-market");
                tell(sender, " - " + market().futurePositionLine(h));
            }
            case "buy", "sell" -> marketTrade(sender, player, args, args[1].equalsIgnoreCase("buy"));
            case "short", "cover" -> marketShortCover(sender, player, args, args[1].equalsIgnoreCase("short"));
            case "margin" -> marketMargin(sender, player, args);
            case "bond" -> marketBond(sender, player, args);
            case "index" -> marketIndex(sender, player, args);
            case "option" -> marketOption(sender, player, args);
            case "future", "futures" -> marketFuture(sender, player, args);
            case "proxy" -> marketProxy(sender, player, args);
            case "bank" -> marketBank(sender, player, args);
            case "listcompany" -> {
                Company co = manager().companyOf(player.getUniqueId());
                if (co == null) {
                    tell(sender, "&cYou have no company to list.");
                } else {
                    err(sender, market().listCompany(player, co));
                    if (market().listing(co) != null && market().listing(co).listed()) {
                        tell(sender, co.name() + " is listed. The market page is in the /company hub.");
                    }
                }
            }
            case "delist" -> {
                Company co = manager().companyOf(player.getUniqueId());
                if (co == null) {
                    tell(sender, "&cYou have no company to delist.");
                    return;
                }
                // Squeeze-out parity (19.12/F1): the text surface shows the
                // SAME quote the GUI confirm screen shows, and a money-moving
                // delist needs the explicit confirm step on both surfaces.
                boolean confirm = args.length >= 3 && args[2].equalsIgnoreCase("confirm");
                MarketMath.SqueezeQuote q = market().squeezeQuote(co);
                if (!confirm && q != null && q.minorityShares() > 0) {
                    tell(sender, "Delisting " + co.name() + " is a SQUEEZE-OUT (SPEC 19.3):");
                    tell(sender, " - Force-buy " + q.minorityShares() + " minority shares from "
                            + q.holderCount() + " holder(s) at the close price "
                            + CompanyManager.money(q.price()) + "/share");
                    tell(sender, " - You pay " + CompanyManager.money(q.totalCost())
                            + " from YOUR OWN balance (no spread - forced sellers get the full price)");
                    tell(sender, " - Escrowed pledge shares are NOT bought out and survive delisting.");
                    tell(sender, "Run /company market delist confirm to execute.");
                } else {
                    err(sender, market().delistCompany(player, co));
                }
            }
            case "dividend" -> {
                Company co = manager().companyOf(player.getUniqueId());
                if (co == null || args.length < 3) {
                    tell(sender, "Usage: /company market dividend <ratio 0..1> (your company, CEO only)");
                    return;
                }
                if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                    tell(sender, "&cOnly the CEO sets the dividend policy.");
                    return;
                }
                MarketListing l = market().listing(co);
                if (l == null || !l.listed()) {
                    tell(sender, "&c" + co.name() + " is not listed.");
                    return;
                }
                try {
                    double ratio = Double.parseDouble(args[2]);
                    l.setPayoutRatio(ratio);
                    market().save();
                    tell(sender, co.name() + " dividend payout ratio set to " + l.payoutRatio()
                            + " of measured average daily profit.");
                } catch (NumberFormatException e) {
                    tell(sender, "&cRatio must be a number between 0 and 1.");
                }
            }
            case "control", "boardclaim" -> marketControl(sender, player, args, args[1].equalsIgnoreCase("control"));
            case "admin" -> marketAdmin(sender, Arrays.copyOfRange(args, 2, args.length));
            default -> tell(sender, "Usage: /company market list|info|earnings|portfolio|buy|sell|short|cover|margin|bond|index|option|future|proxy|bank|listcompany|delist|dividend|control|boardclaim|admin");
        }
    }

    private void marketInfo(CommandSender sender, Company co) {
        MarketListing l = market().listing(co);
        if (l == null || !l.listed()) {
            tell(sender, co.name() + " is not listed on the stock market.");
            return;
        }
        double avgE = MarketMath.average(l.earningsRing());
        double avgT = l.treasuryCloses().isEmpty() ? co.treasury() : MarketMath.average(l.treasuryCloses());
        tell(sender, "=== " + co.name() + " (listed) ===");
        tell(sender, "Price " + CompanyManager.money(l.lastPrice()) + "/share · outstanding " + l.outstanding()
                + " of " + l.authorized() + " authorized · escrowed (pledges) " + l.escrowedShares());
        tell(sender, "Treasury " + CompanyManager.money(co.treasury()) + " · window-avg treasury "
                + CompanyManager.money(avgT) + " · avg daily earnings " + CompanyManager.money(avgE)
                + " over " + l.earningsRing().size() + " close(s)");
        tell(sender, "Outstanding debt " + CompanyManager.money(market().debtOf(co))
                + " · dividend payout ratio " + l.payoutRatio() + " · controller: "
                + market().holderName(MarketMath.Holder.parse(market().controllerKey(co))));
        String majority = MarketMath.majorityHolder(l.holdings());
        if (majority != null) {
            MarketMath.Holder h = MarketMath.Holder.parse(majority);
            tell(sender, "Majority holder: " + (h == null ? majority : market().holderName(h))
                    + " (" + l.sharesOf(majority) + " shares)");
        }
        String citizens = market().citizenStakeLine(l);
        if (citizens != null) {
            tell(sender, citizens + " (via ArgutusNPCs)");
        }
        // SPEC 31 readouts: NPC company holders, sentiment/headline,
        // maker quotes - the same facts as the GUI market page.
        String companies = market().companyHoldersLine(l);
        if (companies != null) {
            tell(sender, companies);
        }
        tell(sender, market().earningsReportLine(co.id()));
        tell(sender, market().marketMakerLine(co.id()));
        tell(sender, market().shortInterestLine(co));
        String bond = market().bondLine(co.id());
        tell(sender, bond.equals("none") ? "Bonds: none live." : bond);
        tell(sender, market().proxyLine(co.id()));
        tell(sender, market().bankRunLine(co.id()));
    }

    /** Parsed text market-trade grammar: market buy|sell <company...> <shares> [mode] [confirm]. */
    record TradeParse(boolean confirm, String mode, String sharesToken, String companyName) {
    }

    static TradeParse parseTradeArgs(String[] args) {
        int end = args.length;
        boolean confirm = false;
        if (end > 2 && args[end - 1].equalsIgnoreCase("confirm")) {
            confirm = true;
            end--;
        }
        String mode = "self";
        if (end > 2) {
            String last = args[end - 1].toLowerCase();
            if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                mode = last;
                end--;
            }
        }
        if (end < 4) {
            return null;
        }
        return new TradeParse(confirm, mode, args[end - 1], joinRange(args, 2, end - 1));
    }

    /**
     * Re-audit N-1: the fixed tokens bank admin's completer offers
     * for setnpc / forcestate at a given full-command argument
     * count, or null when that position takes a data-driven value
     * (company names, loan ids) instead. setnpc's company name is
     * the remainder up to the LAST token, which the parser reads
     * as the on|off flag — so companies complete only while the
     * name's first word is typed (args.length == 4, null here) and
     * the flag completes beyond it, the same length discrimination
     * market admin's npctrader case already made. forcestate reads
     * Loan.State.valueOf on the token after the loan id, so the
     * state names complete at args.length == 5. Pure, so
     * BankAdminCompletionTest can pin both positions.
     */
    static List<String> bankAdminFixedTokens(String sub, int argCount) {
        switch (sub.toLowerCase()) {
            case "setnpc":
                return argCount >= 5 ? List.of("on", "off") : null;
            case "forcestate":
                if (argCount != 5) {
                    return null;
                }
                List<String> states = new ArrayList<>();
                for (Loan.State s : Loan.State.values()) {
                    states.add(s.name());
                }
                return states;
            default:
                return null;
        }
    }

    /**
     * buy/sell, quote-and-confirm on BOTH surfaces (SPEC 19.12/F1 parity,
     * the same rule the text delist already follows): the first run
     * prints the exact quote the GUI confirm screen shows and stores the
     * trade; repeating it with a trailing "confirm" executes it. The
     * GUI never executed a market trade on one click, so the text leg
     * no longer executes on one command either.
     */
    private void marketTrade(CommandSender sender, Player player, String[] args, boolean buy) {
        String verb = buy ? "buy" : "sell";
        TradeParse parsed = parseTradeArgs(args);
        if (parsed == null) {
            tell(sender, "Usage: /company market " + verb + " <company> <shares> [self|company|faction] [confirm]");
            return;
        }
        int shares;
        try {
            shares = Integer.parseInt(parsed.sharesToken());
        } catch (NumberFormatException e) {
            tell(sender, "&cShare count must be a whole number: /company market " + verb + " <company> <shares> [mode]");
            return;
        }
        Company co = named(sender, parsed.companyName());
        if (co == null) {
            return;
        }
        MarketMath.Holder h = market().resolveHolder(player, parsed.mode());
        if (h == null) {
            tell(sender, "&cYou have no " + parsed.mode() + " to trade for.");
            return;
        }
        String key = verb + "|" + co.id() + "|" + shares + "|" + parsed.mode();
        if (!parsed.confirm()) {
            MarketListing l = market().listing(co);
            if (l == null || !l.listed()) {
                tell(sender, "&c" + co.name() + " is not listed on the stock market.");
                return;
            }
            double price = l.lastPrice();
            pendingTrades.put(player.getUniqueId(), key);
            tell(sender, (buy ? "Buy " : "Sell ") + shares + " shares of " + co.name());
            tell(sender, "At the close price " + CompanyManager.money(price) + "/share");
            if (buy) {
                var quote = MarketMath.buyQuote(price, shares, market().cfg());
                tell(sender, "You pay " + CompanyManager.money(quote.totalCost()));
                tell(sender, CompanyManager.money(quote.spread()) + " spread goes to the HQ faction treasury (or the company endowment fund)");
            } else {
                var quote = MarketMath.sellQuote(price, shares, market().cfg());
                tell(sender, "You receive " + CompanyManager.money(quote.sellerReceives()));
                tell(sender, CompanyManager.money(quote.spread()) + " spread goes to the HQ faction treasury (or the company endowment fund)");
                tell(sender, "Partial fills happen if the treasury cannot redeem in full.");
            }
            tell(sender, "Acting as: " + market().holderName(h));
            tell(sender, "Run /company market " + verb + " " + co.name() + " " + shares
                    + (parsed.mode().equals("self") ? "" : " " + parsed.mode()) + " confirm to execute.");
            return;
        }
        if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
            tell(sender, "&cNo matching quote for that trade - run it without 'confirm' first to see the quote.");
            return;
        }
        MarketManager.TradeResult r = buy ? market().buy(player, h, co, shares) : market().sell(player, h, co, shares);
        if (r.error() != null) {
            tell(sender, "&c" + r.error());
            return;
        }
        if (buy) {
            tell(sender, "Bought " + r.filled() + " shares of " + co.name() + " for "
                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spread())
                    + " spread to " + r.spreadRecipient() + ") as " + market().holderName(h) + ".");
        } else {
            tell(sender, "Sold " + r.filled() + " shares of " + co.name() + " for "
                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spread())
                    + " spread to " + r.spreadRecipient() + ") as " + market().holderName(h) + "."
                    + (r.filled() < shares ? " Partial fill: the treasury could not redeem the rest." : ""));
        }
    }

    /** control/boardclaim grammar: market control|boardclaim <company...> <player> [mode] - parsed from the end. */
    private void marketControl(CommandSender sender, Player player, String[] args, boolean control) {
        String verb = control ? "control" : "boardclaim";
        if (args.length < 4) {
            tell(sender, "Usage: /company market " + verb + " <company> <player> [self|company|faction]");
            return;
        }
        int end = args.length;
        String mode = "self";
        String last = args[end - 1].toLowerCase();
        if (last.equals("self") || last.equals("company") || last.equals("faction")) {
            mode = last;
            end--;
        }
        Player nominee = online(sender, args[end - 1]);
        Company co = named(sender, joinRange(args, 2, end - 1));
        if (co == null || nominee == null) {
            return;
        }
        MarketMath.Holder h = market().resolveHolder(player, mode);
        if (h == null) {
            tell(sender, "&cYou have no " + mode + " to act for.");
            return;
        }
        err(sender, control ? market().exerciseControl(player, h, co, nominee)
                : market().claimBoardSeat(player, h, co, nominee));
    }

    // ---------- SPEC 32 wave B text parity: short|cover|margin|bond|index ----------

    /** Resolve a bond issuer name: a company first, then a faction. Null (with a message) when neither. */
    private java.util.UUID issuerNamed(CommandSender sender, String name) {
        java.util.List<Company> matches = manager().nameMatches(name);
        if (matches.size() == 1) {
            return matches.get(0).id();
        }
        if (matches.size() > 1) {
            named(sender, name); // prints the ambiguity refusal
            return null;
        }
        if (manager().factions() != null) {
            var f = manager().factions().byName(name, null);
            if (f != null) {
                return f.id();
            }
        }
        tell(sender, "&cNo company or faction named " + name + ".");
        return null;
    }

    private MarketMath.Holder waveBHolder(CommandSender sender, Player player, String mode) {
        MarketMath.Holder h = market().resolveHolder(player, mode);
        if (h == null) {
            tell(sender, "&cYou have no " + mode + " to act for.");
            return null;
        }
        String auth = market().authorizeHolder(player, h);
        if (auth != null) {
            tell(sender, "&c" + auth);
            return null;
        }
        return h;
    }

    /** market short|cover <company...> <shares> [mode] [confirm] - quote first, like buy/sell. */
    private void marketShortCover(CommandSender sender, Player player, String[] args, boolean shorting) {
        String verb = shorting ? "short" : "cover";
        TradeParse parsed = parseTradeArgs(args);
        if (parsed == null) {
            tell(sender, "Usage: /company market " + verb + " <company> <shares> [self|company|faction] [confirm]");
            return;
        }
        int shares;
        try {
            shares = Integer.parseInt(parsed.sharesToken());
        } catch (NumberFormatException e) {
            tell(sender, "&cShare count must be a whole number.");
            return;
        }
        Company co = named(sender, parsed.companyName());
        if (co == null) {
            return;
        }
        MarketMath.Holder h = waveBHolder(sender, player, parsed.mode());
        if (h == null) {
            return;
        }
        String key = verb + "|" + co.id() + "|" + shares + "|" + parsed.mode();
        if (!parsed.confirm()) {
            MarketListing l = market().listing(co);
            if (l == null || !l.listed()) {
                tell(sender, "&c" + co.name() + " is not listed on the stock market.");
                return;
            }
            pendingTrades.put(player.getUniqueId(), key);
            tell(sender, (shorting ? "Short " : "Cover ") + shares + " shares of " + co.name()
                    + " at the close price " + CompanyManager.money(l.lastPrice()) + "/share");
            tell(sender, shorting
                    ? "Borrowed shares sell into the treasury redemption; proceeds + initial margin sit in escrow, borrow fees accrue daily, equity below maintenance at a close is liquidated."
                    : market().marginLine(h, co));
            tell(sender, "Acting as: " + market().holderName(h));
            tell(sender, "Run /company market " + verb + " " + co.name() + " " + shares
                    + (parsed.mode().equals("self") ? "" : " " + parsed.mode()) + " confirm to execute.");
            return;
        }
        if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
            tell(sender, "&cNo matching quote - run it without 'confirm' first to see the quote.");
            return;
        }
        String error = shorting ? market().openShort(h, co, shares)
                : market().coverShort(h, co, shares, false);
        err(sender, error);
        if (error == null) {
            tell(sender, market().marginLine(h, co));
        }
    }

    /** market margin <company...> [mode] | margin add|withdraw <company...> <amount> [mode]. */
    private void marketMargin(CommandSender sender, Player player, String[] args) {
        if (args.length >= 3 && (args[2].equalsIgnoreCase("add") || args[2].equalsIgnoreCase("withdraw"))) {
            boolean withdraw = args[2].equalsIgnoreCase("withdraw");
            // Reuse the trade grammar on a shifted view: amount is the shares token.
            String[] shifted = new String[args.length - 1];
            shifted[0] = args[0];
            shifted[1] = args[1];
            System.arraycopy(args, 3, shifted, 2, args.length - 3);
            TradeParse parsed = parseTradeArgs(shifted);
            if (parsed == null) {
                tell(sender, "Usage: /company market margin " + (withdraw ? "withdraw" : "add")
                        + " <company> <amount> [self|company|faction]");
                return;
            }
            double amount;
            try {
                amount = Double.parseDouble(parsed.sharesToken());
            } catch (NumberFormatException e) {
                tell(sender, "&cAmount must be a number.");
                return;
            }
            Company co = named(sender, parsed.companyName());
            if (co == null) {
                return;
            }
            MarketMath.Holder h = waveBHolder(sender, player, parsed.mode());
            if (h == null) {
                return;
            }
            err(sender, market().adjustMargin(h, co, amount, withdraw));
            tell(sender, market().marginLine(h, co));
            return;
        }
        // Readout: margin <company...> [mode]
        int end = args.length;
        String mode = "self";
        if (end > 3) {
            String last = args[end - 1].toLowerCase();
            if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                mode = last;
                end--;
            }
        }
        if (end < 3) {
            tell(sender, "Usage: /company market margin <company> [mode] | margin add|withdraw <company> <amount> [mode]");
            return;
        }
        Company co = named(sender, joinRange(args, 2, end));
        if (co == null) {
            return;
        }
        MarketMath.Holder h = market().resolveHolder(player, mode);
        if (h == null) {
            tell(sender, "&cYou have no " + mode + " to act for.");
            return;
        }
        tell(sender, market().marginLine(h, co));
        tell(sender, market().shortInterestLine(co));
    }

    /** market bond info|buy|issue|offer|accept|cancel|offers ... (SPEC 32). */
    private void marketBond(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            tell(sender, "Usage: /company market bond info|buy|issue|offer|accept|cancel|offers ...");
            return;
        }
        switch (args[2].toLowerCase()) {
            case "info" -> {
                if (args.length < 4) {
                    tell(sender, "Usage: /company market bond info <company|faction>");
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, joinFrom(args, 3));
                if (issuer != null) {
                    String line = market().bondLine(issuer);
                    tell(sender, line.equals("none")
                            ? "No live bonds from that issuer - buying auto-issues at the credit-priced coupon if net worth allows."
                            : line);
                    tell(sender, market().bondOffersLine(issuer));
                }
            }
            case "offers" -> {
                if (args.length < 4) {
                    tell(sender, "Usage: /company market bond offers <company|faction>");
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, joinFrom(args, 3));
                if (issuer != null) {
                    tell(sender, market().bondOffersLine(issuer));
                }
            }
            case "buy" -> {
                // bond buy <issuer...> <amount> [mode] [confirm]
                String[] shifted = new String[args.length - 1];
                shifted[0] = args[0];
                shifted[1] = args[1];
                System.arraycopy(args, 3, shifted, 2, args.length - 3);
                TradeParse parsed = parseTradeArgs(shifted);
                if (parsed == null) {
                    tell(sender, "Usage: /company market bond buy <company|faction> <amount> [self|company|faction] [confirm]");
                    return;
                }
                double amount;
                try {
                    amount = Double.parseDouble(parsed.sharesToken());
                } catch (NumberFormatException e) {
                    tell(sender, "&cAmount must be a number.");
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, parsed.companyName());
                if (issuer == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, parsed.mode());
                if (h == null) {
                    return;
                }
                String key = "bondbuy|" + issuer + "|" + amount + "|" + parsed.mode();
                if (!parsed.confirm()) {
                    pendingTrades.put(player.getUniqueId(), key);
                    String line = market().bondLine(issuer);
                    tell(sender, line.equals("none")
                            ? "No live issue - this buy auto-issues at the credit-priced coupon."
                            : line);
                    tell(sender, "Buy up to " + CompanyManager.money(amount) + " of bonds as "
                            + market().holderName(h) + "; proceeds go to the issuer treasury.");
                    tell(sender, "Run the same command with 'confirm' appended to execute.");
                    return;
                }
                if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
                    tell(sender, "&cNo matching quote - run it without 'confirm' first.");
                    return;
                }
                err(sender, market().buyBond(h, issuer, amount));
            }
            case "issue" -> {
                // bond issue <face> <couponPercent> <termDays> [company|faction]
                if (args.length < 6) {
                    tell(sender, "Usage: /company market bond issue <face> <coupon%> <termDays> [company|faction]");
                    return;
                }
                double face;
                double coupon;
                int term;
                try {
                    face = Double.parseDouble(args[3]);
                    coupon = Double.parseDouble(args[4]);
                    term = Integer.parseInt(args[5]);
                } catch (NumberFormatException e) {
                    tell(sender, "&cFace, coupon and term must be numbers.");
                    return;
                }
                String mode = args.length >= 7 ? args[6].toLowerCase() : "company";
                java.util.UUID issuer;
                if (mode.equals("faction")) {
                    var f = manager().factions() == null ? null
                            : manager().factions().factionOf(player.getUniqueId());
                    if (f == null || f.rankLevelOfCaller() < 2) {
                        tell(sender, "&cOnly faction leadership (Officer+) issue faction bonds.");
                        return;
                    }
                    issuer = f.id();
                } else {
                    Company co = manager().companyOf(player.getUniqueId());
                    if (co == null || co.roleOf(player.getUniqueId()) != Role.CEO) {
                        tell(sender, "&cOnly the CEO issues company bonds.");
                        return;
                    }
                    issuer = co.id();
                }
                err(sender, market().issueBondCore(issuer, face, coupon, term));
            }
            case "offer" -> {
                // bond offer <issuer...> <face> <pricePerFace> [mode]
                int end = args.length;
                String mode = "self";
                if (end > 5) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 6) {
                    tell(sender, "Usage: /company market bond offer <company|faction> <face> <pricePerFace> [mode]");
                    return;
                }
                double face;
                double price;
                try {
                    face = Double.parseDouble(args[end - 2]);
                    price = Double.parseDouble(args[end - 1]);
                } catch (NumberFormatException e) {
                    tell(sender, "&cFace and price must be numbers.");
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, joinRange(args, 3, end - 2));
                if (issuer == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                err(sender, market().offerBond(h, issuer, face, price));
            }
            case "accept" -> {
                // bond accept <issuer...> <sellerPlayer> [mode]
                int end = args.length;
                String mode = "self";
                if (end > 5) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 5) {
                    tell(sender, "Usage: /company market bond accept <company|faction> <sellerPlayer> [mode]");
                    return;
                }
                Player seller = online(sender, args[end - 1]);
                if (seller == null) {
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, joinRange(args, 3, end - 1));
                if (issuer == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                String sellerKey = new MarketMath.Holder(MarketMath.HolderType.PLAYER,
                        seller.getUniqueId()).key();
                err(sender, market().acceptBondOffer(h, issuer, sellerKey));
            }
            case "cancel" -> {
                int end = args.length;
                String mode = "self";
                if (end > 4) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 4) {
                    tell(sender, "Usage: /company market bond cancel <company|faction> [mode]");
                    return;
                }
                java.util.UUID issuer = issuerNamed(sender, joinRange(args, 3, end));
                if (issuer == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                err(sender, market().cancelBondOffers(h, issuer));
            }
            default -> tell(sender, "Usage: /company market bond info|buy|issue|offer|accept|cancel|offers ...");
        }
    }

    /** market index [mode] | index buy|sell <amount> [mode] [confirm] (SPEC 32). */
    private void marketIndex(CommandSender sender, Player player, String[] args) {
        if (args.length >= 3 && (args[2].equalsIgnoreCase("buy") || args[2].equalsIgnoreCase("sell"))) {
            boolean buy = args[2].equalsIgnoreCase("buy");
            if (args.length < 4) {
                tell(sender, "Usage: /company market index " + (buy ? "buy" : "sell")
                        + " <amount> [self|company|faction] [confirm]");
                return;
            }
            double amount;
            try {
                amount = Double.parseDouble(args[3]);
            } catch (NumberFormatException e) {
                tell(sender, "&cAmount must be a number.");
                return;
            }
            String mode = "self";
            boolean confirm = false;
            for (int i = 4; i < args.length; i++) {
                String a = args[i].toLowerCase();
                if (a.equals("confirm")) {
                    confirm = true;
                } else if (a.equals("self") || a.equals("company") || a.equals("faction")) {
                    mode = a;
                }
            }
            MarketMath.Holder h = waveBHolder(sender, player, mode);
            if (h == null) {
                return;
            }
            String key = "index" + (buy ? "buy" : "sell") + "|" + amount + "|" + mode;
            if (!confirm) {
                pendingTrades.put(player.getUniqueId(), key);
                tell(sender, market().indexLine());
                tell(sender, (buy ? "Buy " : "Redeem ") + CompanyManager.money(amount)
                        + " of index units as " + market().holderName(h)
                        + " (management fee applies; the fund holds actual constituent shares).");
                tell(sender, "Run the same command with 'confirm' appended to execute.");
                return;
            }
            if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
                tell(sender, "&cNo matching quote - run it without 'confirm' first.");
                return;
            }
            String error = buy ? market().buyIndex(h, amount) : market().sellIndex(h, amount);
            err(sender, error);
            if (error == null) {
                tell(sender, market().indexPositionLine(h));
            }
            return;
        }
        String mode = args.length >= 3 ? args[2] : "self";
        MarketMath.Holder h = market().resolveHolder(player, mode);
        tell(sender, market().indexLine());
        tell(sender, market().marketWaveBLine());
        if (h != null) {
            tell(sender, market().indexPositionLine(h));
        }
    }


    // ---------- SPEC 33 wave C text parity: option|future|proxy|bank ----------

    /** market option info|buy|write|cancel ... (SPEC 33). */
    private void marketOption(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            tell(sender, "Usage: /company market option info|buy|write|cancel <company> [call|put] [contracts] [self|company|faction] [confirm]");
            return;
        }
        String verb = args[2].toLowerCase();
        if (verb.equals("info") || verb.equals("cancel")) {
            int end = args.length;
            String mode = "self";
            if (end > 4) {
                String last = args[end - 1].toLowerCase();
                if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                    mode = last;
                    end--;
                }
            }
            if (end < 4) {
                tell(sender, "Usage: /company market option " + verb + " <company> [self|company|faction]");
                return;
            }
            Company co = named(sender, joinRange(args, 3, end));
            if (co == null) {
                return;
            }
            MarketMath.Holder h = waveBHolder(sender, player, mode);
            if (h == null) {
                return;
            }
            if (verb.equals("info")) {
                tell(sender, market().optionLine(h, co));
            } else {
                err(sender, market().cancelOptionOffers(h, co));
            }
            return;
        }
        if (!verb.equals("buy") && !verb.equals("write")) {
            tell(sender, "Usage: /company market option info|buy|write|cancel <company> [call|put] [contracts] [self|company|faction] [confirm]");
            return;
        }
        // option buy|write <company...> <call|put> <contracts> [mode] [confirm]
        int end = args.length;
        boolean confirm = false;
        if (end > 3 && args[end - 1].equalsIgnoreCase("confirm")) {
            confirm = true;
            end--;
        }
        String mode = "self";
        if (end > 3) {
            String last = args[end - 1].toLowerCase();
            if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                mode = last;
                end--;
            }
        }
        if (end < 6) {
            tell(sender, "Usage: /company market option " + verb
                    + " <company> <call|put> <contracts> [self|company|faction] [confirm]");
            return;
        }
        int contracts;
        try {
            contracts = Integer.parseInt(args[end - 1]);
        } catch (NumberFormatException e) {
            tell(sender, "&cContract count must be a whole number.");
            return;
        }
        String kind = args[end - 2].toLowerCase();
        if (!kind.equals("call") && !kind.equals("put")) {
            tell(sender, "&cOption kind must be call or put.");
            return;
        }
        boolean call = kind.equals("call");
        Company co = named(sender, joinRange(args, 3, end - 2));
        if (co == null) {
            return;
        }
        MarketMath.Holder h = waveBHolder(sender, player, mode);
        if (h == null) {
            return;
        }
        String key = "option" + verb + "|" + co.id() + "|" + kind + "|" + contracts + "|" + mode;
        if (!confirm) {
            pendingTrades.put(player.getUniqueId(), key);
            tell(sender, market().optionQuoteLine(co, call, contracts));
            tell(sender, verb.equals("buy")
                    ? "Buying as " + market().holderName(h)
                            + "; premium splits writer net / uniform HQ tax."
                    : "Writing as " + market().holderName(h)
                            + "; escrow is drawn now and returns if unsold at expiry.");
            tell(sender, "Run the same command with 'confirm' appended to execute.");
            return;
        }
        if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
            tell(sender, "&cNo matching quote - run it without 'confirm' first.");
            return;
        }
        String error = verb.equals("buy")
                ? market().buyOption(h, co, call, contracts)
                : market().writeOption(h, co, call, contracts);
        err(sender, error);
        if (error == null) {
            tell(sender, market().optionLine(h, co));
        }
    }

    /** market future [info] | future long|short <commodity> <contracts> [mode] [confirm] (SPEC 33). */
    private void marketFuture(CommandSender sender, Player player, String[] args) {
        if (args.length < 3 || args[2].equalsIgnoreCase("info")) {
            tell(sender, market().futuresLine());
            String mode = args.length >= 4 ? args[3] : "self";
            MarketMath.Holder h = market().resolveHolder(player, mode);
            if (h != null) {
                tell(sender, market().futurePositionLine(h));
            }
            return;
        }
        String side = args[2].toLowerCase();
        if (!side.equals("long") && !side.equals("short")) {
            tell(sender, "Usage: /company market future info [mode] | future long|short <wheat|iron|gold> <contracts> [self|company|faction] [confirm]");
            return;
        }
        if (args.length < 5) {
            tell(sender, "Usage: /company market future " + side
                    + " <wheat|iron|gold> <contracts> [self|company|faction] [confirm]");
            return;
        }
        int end = args.length;
        boolean confirm = false;
        if (args[end - 1].equalsIgnoreCase("confirm")) {
            confirm = true;
            end--;
        }
        String mode = "self";
        if (end > 5) {
            String last = args[end - 1].toLowerCase();
            if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                mode = last;
                end--;
            }
        }
        if (end != 5) {
            tell(sender, "Usage: /company market future " + side
                    + " <wheat|iron|gold> <contracts> [self|company|faction] [confirm]");
            return;
        }
        int contracts;
        try {
            contracts = Integer.parseInt(args[4]);
        } catch (NumberFormatException e) {
            tell(sender, "&cContract count must be a whole number.");
            return;
        }
        String commodity = args[3].toLowerCase();
        MarketMath.Holder h = waveBHolder(sender, player, mode);
        if (h == null) {
            return;
        }
        String key = "future|" + side + "|" + commodity + "|" + contracts + "|" + mode;
        if (!confirm) {
            pendingTrades.put(player.getUniqueId(), key);
            tell(sender, market().futuresLine());
            tell(sender, "Open " + side + " " + contracts + " " + commodity
                    + " contract(s) as " + market().holderName(h)
                    + "; margin is escrowed and expiry cash-settles zero-sum from the pool.");
            tell(sender, "Run the same command with 'confirm' appended to execute.");
            return;
        }
        if (!key.equals(pendingTrades.remove(player.getUniqueId()))) {
            tell(sender, "&cNo matching quote - run it without 'confirm' first.");
            return;
        }
        String error = market().openFuture(h, commodity, side.equals("long"), contracts);
        err(sender, error);
        if (error == null) {
            tell(sender, market().futurePositionLine(h));
        }
    }

    /** market proxy info|start|vote|defend|knight ... (SPEC 33). */
    private void marketProxy(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            tell(sender, "Usage: /company market proxy info|start|vote|defend|knight <company> ...");
            return;
        }
        String verb = args[2].toLowerCase();
        switch (verb) {
            case "info" -> {
                if (args.length < 4) {
                    tell(sender, "Usage: /company market proxy info <company>");
                    return;
                }
                Company co = named(sender, joinFrom(args, 3));
                if (co != null) {
                    tell(sender, market().proxyLine(co.id()));
                }
            }
            case "start" -> {
                // proxy start <company...> <appointeePlayer|-> [mode]
                int end = args.length;
                String mode = "self";
                if (end > 4) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 5) {
                    tell(sender, "Usage: /company market proxy start <company> <appointeePlayer|-> [self|company|faction]");
                    return;
                }
                Company co = named(sender, joinRange(args, 3, end - 1));
                if (co == null) {
                    return;
                }
                UUID appointee = null;
                if (!args[end - 1].equals("-")) {
                    Player namedPlayer = online(sender, args[end - 1]);
                    if (namedPlayer == null) {
                        return;
                    }
                    appointee = namedPlayer.getUniqueId();
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                err(sender, market().startProxyFight(h, co, appointee));
            }
            case "vote" -> {
                // proxy vote <company...> <support|oppose> [mode]
                int end = args.length;
                String mode = "self";
                if (end > 4) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 5) {
                    tell(sender, "Usage: /company market proxy vote <company> <support|oppose> [self|company|faction]");
                    return;
                }
                String side = args[end - 1].toLowerCase();
                if (!side.equals("support") && !side.equals("oppose")) {
                    tell(sender, "&cVote must be support or oppose.");
                    return;
                }
                Company co = named(sender, joinRange(args, 3, end - 1));
                if (co == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                err(sender, market().proxyVote(h, co, side.equals("support")));
            }
            case "defend" -> {
                // proxy defend buyback <company...> <shares> | defend pill <company...>
                if (args.length < 5) {
                    tell(sender, "Usage: /company market proxy defend buyback <company> <shares> | defend pill <company>");
                    return;
                }
                String defense = args[3].toLowerCase();
                if (defense.equals("buyback")) {
                    if (args.length < 6) {
                        tell(sender, "Usage: /company market proxy defend buyback <company> <shares>");
                        return;
                    }
                    int shares;
                    try {
                        shares = Integer.parseInt(args[args.length - 1]);
                    } catch (NumberFormatException e) {
                        tell(sender, "&cShare count must be a whole number.");
                        return;
                    }
                    Company co = named(sender, joinRange(args, 4, args.length - 1));
                    if (co == null) {
                        return;
                    }
                    if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                        tell(sender, "&cOnly the incumbent CEO orders a proxy-defense buyback.");
                        return;
                    }
                    err(sender, market().proxyDefenseBuyback(co, shares));
                } else if (defense.equals("pill")) {
                    Company co = named(sender, joinFrom(args, 4));
                    if (co == null) {
                        return;
                    }
                    if (co.roleOf(player.getUniqueId()) != Role.CEO) {
                        tell(sender, "&cOnly the incumbent CEO fires the poison pill.");
                        return;
                    }
                    err(sender, market().proxyDefensePill(co));
                } else {
                    tell(sender, "Usage: /company market proxy defend buyback <company> <shares> | defend pill <company>");
                }
            }
            case "knight" -> {
                // proxy knight <company...> [mode]
                int end = args.length;
                String mode = "self";
                if (end > 4) {
                    String last = args[end - 1].toLowerCase();
                    if (last.equals("self") || last.equals("company") || last.equals("faction")) {
                        mode = last;
                        end--;
                    }
                }
                if (end < 4) {
                    tell(sender, "Usage: /company market proxy knight <company> [self|company|faction]");
                    return;
                }
                Company co = named(sender, joinRange(args, 3, end));
                if (co == null) {
                    return;
                }
                MarketMath.Holder h = waveBHolder(sender, player, mode);
                if (h == null) {
                    return;
                }
                err(sender, market().proxyWhiteKnight(h, co));
            }
            default -> tell(sender,
                    "Usage: /company market proxy info|start|vote|defend|knight <company> ...");
        }
    }

    /** market bank info|panic|bailout ... (SPEC 33). */
    private void marketBank(CommandSender sender, Player player, String[] args) {
        if (args.length < 3) {
            tell(sender, "Usage: /company market bank info <company> | bank panic | bank bailout <company>");
            return;
        }
        switch (args[2].toLowerCase()) {
            case "info" -> {
                if (args.length < 4) {
                    tell(sender, "Usage: /company market bank info <company>");
                    return;
                }
                Company co = named(sender, joinFrom(args, 3));
                if (co != null) {
                    tell(sender, market().bankRunLine(co.id()));
                }
            }
            case "panic" -> {
                String error = market().panicWithdraw(Loan.PartyType.PLAYER, player.getUniqueId());
                err(sender, error);
                if (error == null) {
                    tell(sender, "Panic withdrawal processed: paid where liquid, queued where frozen.");
                }
            }
            case "bailout" -> {
                if (args.length < 4) {
                    tell(sender, "Usage: /company market bank bailout <company> (faction leadership; your faction pays)");
                    return;
                }
                Company co = named(sender, joinFrom(args, 3));
                if (co == null) {
                    return;
                }
                var faction = manager().factions() == null ? null
                        : manager().factions().factionOf(player.getUniqueId());
                if (faction == null || faction.rankLevelOfCaller() < 2) {
                    tell(sender, "&cOnly faction leadership (Officer+) order a bailout from the faction treasury.");
                    return;
                }
                tell(sender, market().bankRunLine(co.id()));
                err(sender, market().bailoutBank(faction.id(), co));
            }
            default -> tell(sender,
                    "Usage: /company market bank info <company> | bank panic | bank bailout <company>");
        }
    }


    private void marketAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("argutuscompanies.admin")) {
            tell(sender, "&cAdmin permission required.");
            return;
        }
        if (args.length == 0) {
            tell(sender, "Usage: /company market admin close | npctrader <company> on|off | ceiling <faction> <maxPosition> | audit");
            return;
        }
        switch (args[0].toLowerCase()) {
            case "close" -> {
                market().runClose();
                market().save();
                tell(sender, "Market close run: closes sampled, dividends paid, prices recomputed, machine step done.");
            }
            case "npctrader" -> {
                Company co = args.length >= 3 ? named(sender, joinRange(args, 1, args.length - 1)) : null;
                if (co != null) {
                    boolean on = args[args.length - 1].equalsIgnoreCase("on");
                    market().setNpcTrader(co, on);
                    tell(sender, co.name() + " NPC market trader = " + on);
                } else {
                    tell(sender, "Usage: /company market admin npctrader <company> on|off");
                }
            }
            case "ceiling" -> {
                var f = (args.length >= 3 && manager().factions() != null)
                        ? manager().factions().byName(args[1], null) : null;
                if (f != null) {
                    try {
                        double cap = Double.parseDouble(args[2]);
                        market().store().directorCeilings().put(f.id(), cap);
                        market().save();
                        tell(sender, "Director market ceiling for " + f.name() + " = "
                                + CompanyManager.money(cap) + " total position (0 = Director does not trade).");
                    } catch (NumberFormatException e) {
                        tell(sender, "&cCeiling must be a number.");
                    }
                } else {
                    tell(sender, "Usage: /company market admin ceiling <faction> <maxPosition>");
                }
            }
            case "audit" -> {
                tell(sender, "Stock market audit: " + market().listedCompanies().size() + " listed compan(ies).");
                for (Company co : market().listedCompanies()) {
                    MarketListing l = market().listing(co);
                    tell(sender, " - " + co.name() + " · price " + CompanyManager.money(l.lastPrice())
                            + " · outstanding " + l.outstanding() + " · escrowed " + l.escrowedShares()
                            + " · avg daily earnings " + CompanyManager.money(MarketMath.average(l.earningsRing()))
                            + " · closes recorded " + l.treasuryCloses().size());
                }
            }
            default -> tell(sender, "Usage: /company market admin close | npctrader <company> on|off | ceiling <faction> <maxPosition> | audit");
        }
    }

    // ---------- banking (SPEC section 18.12: full text parity with the Bank GUI) ----------

    private BankManager bank() {
        return plugin.bank();
    }

    private void bank(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            tell(sender, "Usage: /company bank open|vault|book|applications|pending|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|forgive|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans");
            return;
        }
        switch (args[1].toLowerCase()) {
            case "open" -> plugin.menus().openBank(player);
            case "vault" -> {
                Company co = needOwn(player);
                if (co != null) {
                    bankVault(sender, co);
                }
            }
            case "book" -> {
                Company co = needOwn(player);
                if (co != null) {
                    for (Loan l : bank().loans().values()) {
                        if (l.creditorType() == Loan.PartyType.COMPANY && co.id().equals(l.creditorId())) {
                            tell(sender, loanLine(l));
                        }
                    }
                }
            }
            case "applications" -> {
                Company co = needOwn(player);
                if (co != null) {
                    for (LoanApplication a : bank().applications().values()) {
                        if (co.id().equals(a.bankCompanyId())) {
                            tell(sender, appLine(a));
                        }
                    }
                }
            }
            case "pending" -> {
                // Full-audit V-06: the borrower-side pending set —
                // the GUI borrower screen's confirmation row as a
                // text list. The signer set is the GUI's own
                // (Menus.borrowerAppVisible: the player, their
                // company, their faction) and the states are the
                // row's (AWAITING_CONFIRM, COUNTERED); bank
                // applications above is the BANK-side queue, a
                // different set. Confirm with bank confirmapp <id>;
                // a capital-pledging faction application also needs
                // bank waivecapital <id> first (Menus.capitalWaiverOffered,
                // the GUI's waiver button beside the confirm).
                Company co = manager().companyOf(player.getUniqueId());
                var myFaction = manager().factions() == null ? null
                        : manager().factions().factionOf(player.getUniqueId());
                boolean any = false;
                for (LoanApplication a : bank().applications().values()) {
                    boolean visible = Menus.borrowerAppVisible(a.borrowerType(), a.borrowerId(),
                            player.getUniqueId(), co == null ? null : co.id(),
                            myFaction == null ? null : myFaction.id());
                    if (!visible || (a.state() != LoanApplication.State.AWAITING_CONFIRM
                            && a.state() != LoanApplication.State.COUNTERED)) {
                        continue;
                    }
                    any = true;
                    String line = appLine(a) + " · awaiting YOUR confirmation";
                    if (Menus.capitalWaiverOffered(a)) {
                        line += " · &epledges the capital claim — bank waivecapital " + a.shortId() + " first";
                    }
                    tell(sender, line);
                }
                if (!any) {
                    tell(sender, "No applications are awaiting your confirmation. (bank applications lists your bank's incoming queue.)");
                }
            }
            case "apply" -> bankApply(sender, player, args);
            case "approve" -> {
                LoanApplication a = args.length >= 3 ? bank().appByShortId(args[2]) : null;
                if (a == null) {
                    tell(sender, "&cNo open application with that id.");
                } else {
                    err(sender, bank().approve(player, a));
                }
            }
            case "counter" -> {
                LoanApplication a = args.length >= 5 ? bank().appByShortId(args[2]) : null;
                Double rate = args.length >= 5 ? amount(sender, args[3]) : null;
                Integer term = null;
                try {
                    term = args.length >= 5 ? Integer.parseInt(args[4]) : null;
                } catch (NumberFormatException e) {
                    tell(sender, "&cTerm must be a whole number of days.");
                }
                if (a != null && rate != null && term != null) {
                    err(sender, bank().counter(player, a, rate, term));
                } else if (a == null) {
                    tell(sender, "Usage: /company bank counter <appId> <ratePerDay> <termDays>");
                }
            }
            case "decline" -> {
                LoanApplication a = args.length >= 3 ? bank().appByShortId(args[2]) : null;
                if (a == null) {
                    tell(sender, "&cNo open application with that id.");
                } else {
                    err(sender, bank().decline(player, a));
                }
            }
            case "confirmapp" -> {
                LoanApplication a = args.length >= 3 ? bank().appByShortId(args[2]) : null;
                if (a == null) {
                    tell(sender, "&cNo open application with that id.");
                } else {
                    tell(sender, "&ePriced terms: principal " + CompanyManager.money(a.amount()) + ", total owed "
                            + CompanyManager.money(BankMath.totalOwed(a.amount(), a.ratePerDay(), a.termDays()))
                            + " over " + a.termDays() + "d at " + a.ratePerDay() + "/day, origination fee "
                            + CompanyManager.money(BankMath.originationFee(a.amount(), bank().cfg())) + " (to the bank).");
                    err(sender, bank().confirmApplication(player, a));
                }
            }
            case "loans" -> {
                for (Loan l : bank().loans().values()) {
                    if (involves(l, player)) {
                        tell(sender, loanLine(l));
                    }
                }
            }
            case "loan" -> {
                Loan l = args.length >= 3 ? bank().loanByShortId(args[2]) : null;
                if (l == null) {
                    tell(sender, "&cNo loan with that id.");
                } else {
                    tell(sender, loanLine(l));
                    tell(sender, "Principal " + CompanyManager.money(l.principal()) + " · total owed "
                            + CompanyManager.money(l.totalOwedLocked()) + " · paid " + CompanyManager.money(l.paidTotal())
                            + " · missed " + CompanyManager.money(l.missedAmount()) + " · penalty "
                            + CompanyManager.money(l.penaltyAccrued()) + " · collateral " + l.collateralType()
                            + (l.courtOrder() ? " · COURT ORDER" : "") + (l.justiceFiled() ? " · Justice case open" : ""));
                }
            }
            case "prepay" -> {
                Loan l = args.length >= 4 ? bank().loanByShortId(args[2]) : null;
                Double amt = args.length >= 4 ? amount(sender, args[3]) : null;
                if (l != null && amt != null) {
                    err(sender, bank().prepay(player, l, amt));
                } else {
                    tell(sender, "Usage: /company bank prepay <loanId> <amount>");
                }
            }
            case "cure" -> {
                Loan l = args.length >= 3 ? bank().loanByShortId(args[2]) : null;
                if (l == null) {
                    tell(sender, "&cNo loan with that id.");
                } else {
                    err(sender, bank().cure(player, l));
                }
            }
            case "forgive" -> {
                // §71 (1.3.14): the text twin of the loan panel's
                // Forgive action — one BankManager act (creditor CEO,
                // FACTION borrower only; the gift books fail-soft).
                // Audit-fix SMALL-1: the GUI leg confirms first,
                // quoting the exact write-off value and borrower; the
                // text leg now does the same via repeat-to-confirm —
                // the first run arms (keyed by this loan's full id,
                // short expiry) and quotes, only a repeat of the same
                // command inside the window executes.
                Loan l = args.length >= 3 ? bank().loanByShortId(args[2]) : null;
                if (l == null) {
                    tell(sender, "&cNo loan with that id. Usage: /company bank forgive <loanId>");
                } else if (RepeatConfirm.matches(pendingForgives.get(player.getUniqueId()),
                        l.id().toString(), System.currentTimeMillis())) {
                    pendingForgives.remove(player.getUniqueId());
                    err(sender, bank().forgiveLoan(player, l));
                } else {
                    pendingForgives.put(player.getUniqueId(),
                            RepeatConfirm.arm(l.id().toString(), System.currentTimeMillis()));
                    tell(sender, "&eForgive loan [" + l.shortId() + "] (§71 gift): this writes off "
                            + CompanyManager.money(DonationMath.writeOffValue(
                                    l.totalOwedLocked(), l.paidTotal()))
                            + " owed by " + l.borrowerName()
                            + " - the debt dies, the gift books. This cannot be undone.");
                    tell(sender, "&eRepeat /company bank forgive " + args[2] + " within "
                            + (RepeatConfirm.WINDOW_MILLIS / 1000) + " seconds to execute.");
                }
            }
            case "deposit" -> {
                // bank deposit <bank...> <amount>
                Double amt = args.length >= 4 ? amount(sender, args[args.length - 1]) : null;
                Company bankCo = args.length >= 4 ? named(sender, joinRange(args, 2, args.length - 1)) : null;
                if (bankCo != null && amt != null) {
                    tell(sender, "&eDeposits are LIABILITIES of the bank, not escrow. No deposit insurance exists unless the chartering faction guarantees it (R8).");
                    err(sender, bank().depositTo(player, bankCo, amt));
                } else {
                    tell(sender, "Usage: /company bank deposit <bank> <amount>");
                }
            }
            case "withdraw" -> {
                Double amt = args.length >= 4 ? amount(sender, args[args.length - 1]) : null;
                Company bankCo = args.length >= 4 ? named(sender, joinRange(args, 2, args.length - 1)) : null;
                if (bankCo != null && amt != null) {
                    err(sender, bank().withdrawFrom(player, bankCo, amt));
                } else {
                    tell(sender, "Usage: /company bank withdraw <bank> <amount>");
                }
            }
            case "sellloan" -> {
                // sellloan <loanId> <buyerBank...> <price>
                Loan l = args.length >= 5 ? bank().loanByShortId(args[2]) : null;
                Double price = args.length >= 5 ? amount(sender, args[args.length - 1]) : null;
                Company buyer = args.length >= 5 ? named(sender, joinRange(args, 3, args.length - 1)) : null;
                if (l != null && price != null && buyer != null) {
                    err(sender, bank().sellLoan(player, l, buyer, price));
                } else {
                    tell(sender, "Usage: /company bank sellloan <loanId> <buyerBank> <price>");
                }
            }
            case "credit" -> bankCredit(sender, args);
            case "execute" -> {
                Loan l = args.length >= 4 ? bank().loanByShortId(args[2]) : null;
                Player target = args.length >= 4 ? online(sender, args[3]) : null;
                if (l != null && target != null) {
                    err(sender, bank().executeEquityPushout(player, l, target));
                } else {
                    tell(sender, "Usage: /company bank execute <loanId> <newCeo> (requires a Justice court order, R11)");
                }
            }
            case "waivecapital" -> {
                LoanApplication a = args.length >= 3 ? bank().appByShortId(args[2]) : null;
                if (a == null) {
                    tell(sender, "&cNo open application with that id.");
                } else {
                    err(sender, bank().recordCapitalWaiver(player, a));
                }
            }
            case "setrate" -> {
                Company co = needOwn(player);
                Double rate = args.length >= 3 ? amount(sender, args[2]) : null;
                if (co != null && rate != null) {
                    err(sender, bank().setDepositRate(player, co, rate));
                } else {
                    tell(sender, "Usage: /company bank setrate <depositRatePerDay>");
                }
            }
            case "guarantee" -> {
                Company target = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (target != null) {
                    err(sender, bank().setGuarantee(player, target));
                }
            }
            case "microloans" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 3) {
                    boolean on = args[2].equalsIgnoreCase("on");
                    co.setMicroloansEnabled(on);
                    manager().save();
                    tell(sender, "Citizen microloans " + (on ? "ON" : "OFF") + " at " + co.name() + ".");
                } else {
                    tell(sender, "Usage: /company bank microloans on|off");
                }
            }
            default -> tell(sender, "Usage: /company bank open|vault|book|applications|pending|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|forgive|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans");
        }
    }

    private boolean involves(Loan l, Player player) {
        if (l.borrowerType() == Loan.PartyType.PLAYER && l.borrowerId().equals(player.getUniqueId())) {
            return true;
        }
        Company co = manager().companyOf(player.getUniqueId());
        if (co == null) {
            return false;
        }
        return (l.borrowerType() == Loan.PartyType.COMPANY && co.id().equals(l.borrowerId()))
                || (l.creditorType() == Loan.PartyType.COMPANY && co.id().equals(l.creditorId()));
    }

    private String loanLine(Loan l) {
        return " - [" + l.shortId() + "] " + l.state() + " · " + l.borrowerName() + " owes " + l.creditorName()
                + " · remaining " + CompanyManager.money(l.remaining()) + " · " + l.ratePerDay() + "/day · purpose: " + l.purpose();
    }

    private String appLine(LoanApplication a) {
        return " - [" + a.shortId() + "] " + a.state() + " · " + a.borrowerName() + " wants "
                + CompanyManager.money(a.amount()) + " over " + a.termDays() + "d at " + a.ratePerDay()
                + "/day · total " + CompanyManager.money(BankMath.totalOwed(a.amount(), a.ratePerDay(), a.termDays()))
                + " · collateral " + a.collateralType();
    }

    private void bankVault(CommandSender sender, Company co) {
        if (!bank().isBank(co)) {
            tell(sender, co.name() + " is not a banking company. Borrower view: /company bank loans");
            return;
        }
        tell(sender, "=== " + co.name() + " bank vault ===");
        tell(sender, "Treasury " + CompanyManager.money(co.treasury()) + " · Deposits "
                + CompanyManager.money(bank().totalDeposits(co.id())) + " · Equity " + CompanyManager.money(bank().equity(co)));
        tell(sender, "Reserve required " + CompanyManager.money(BankMath.requiredReserve(bank().totalDeposits(co.id()), bank().cfg()))
                + " · Reserve OK: " + bank().reserveOk(co) + " · Lendable " + CompanyManager.money(bank().lendable(co)));
        tell(sender, "Charter: " + bank().hasBankingCharter(co) + " · Frozen: " + co.bankFrozen()
                + " · Deposit rate " + co.bankDepositRate() + "/day · Rate cap here " + bank().effectiveCap(co) + "/day");
        tell(sender, "Deposit guarantee: " + (co.depositGuaranteeFaction() == null ? "none (R8: no server guarantee)"
                : "chartering faction guarantee on file"));
        for (DepositAccount d : bank().accountsOf(co.id())) {
            tell(sender, " - deposit: " + d.ownerName() + " " + CompanyManager.money(d.balance()));
        }
    }

    private void bankApply(CommandSender sender, Player player, String[] args) {
        // apply <bank...> <amount> <days> <rate> [collateralType] [collateralRef] [purpose...]
        if (args.length < 6) {
            tell(sender, "Usage: /company bank apply <bank> <amount> <days> <ratePerDay> [none|claim|item|equity|revenue] [ref] [purpose...] [--company|--faction|--citizen]");
            return;
        }
        // Bank names may contain spaces: the bank name is everything before the first numeric token.
        int amtIdx = -1;
        for (int i = 2; i < args.length; i++) {
            try {
                Double.parseDouble(args[i]);
                amtIdx = i;
                break;
            } catch (NumberFormatException ignored) {
            }
        }
        if (amtIdx < 3 || args.length < amtIdx + 3) {
            tell(sender, "Usage: /company bank apply <bank> <amount> <days> <ratePerDay> [collateral...] [--company|--faction|--citizen]");
            return;
        }
        Company bankCo = named(sender, joinRange(args, 2, amtIdx));
        if (bankCo == null) {
            return;
        }
        Double amountVal = amount(sender, args[amtIdx]);
        int days;
        double rate;
        try {
            days = Integer.parseInt(args[amtIdx + 1]);
            rate = Double.parseDouble(args[amtIdx + 2]);
        } catch (NumberFormatException e) {
            tell(sender, "&cDays and rate must be numbers.");
            return;
        }
        Loan.CollateralType collateral = Loan.CollateralType.NONE;
        String ref = null;
        double equityPct = 0;
        int tail = amtIdx + 3;
        String purpose = "";
        if (tail < args.length) {
            try {
                collateral = Loan.CollateralType.valueOf(args[tail].toUpperCase());
                tail++;
            } catch (IllegalArgumentException ignored) {
                // not a collateral token: treat the rest as purpose
            }
            if (collateral == Loan.CollateralType.EQUITY && tail < args.length) {
                try {
                    equityPct = Double.parseDouble(args[tail]);
                    tail++;
                } catch (NumberFormatException ignored) {
                }
            } else if (collateral != Loan.CollateralType.NONE && tail < args.length) {
                ref = args[tail];
                tail++;
            }
        }
        if (tail < args.length) {
            purpose = joinFrom(args, tail);
        }
        // Borrower = the player's own company when they hold one and the bank is not it; else personal.
        Company own = manager().companyOf(player.getUniqueId());
        Loan.PartyType bType;
        UUID bId;
        if (own != null && !own.id().equals(bankCo.id()) && args.length > 0 && hasFlag(args, "--company")) {
            bType = Loan.PartyType.COMPANY;
            bId = own.id();
        } else if (hasFlag(args, "--faction")) {
            var f = manager().factions() == null ? null : manager().factions().factionOf(player.getUniqueId());
            if (f == null) {
                tell(sender, "&cYou are not in a faction.");
                return;
            }
            bType = Loan.PartyType.FACTION;
            bId = f.id();
            String derr = bank().directorOverspendError(bId, amountVal, days, purpose, false, false);
            if (derr != null) {
                tell(sender, "&c" + derr);
                return;
            }
        } else if (hasFlag(args, "--citizen")) {
            bType = Loan.PartyType.CITIZEN;
            bId = player.getUniqueId();
        } else {
            bType = Loan.PartyType.PLAYER;
            bId = player.getUniqueId();
        }
        if (amountVal != null) {
            err(sender, bank().apply(player, bankCo, bType, bId, amountVal, rate, days, collateral, ref, equityPct, purpose));
        }
    }

    private boolean hasFlag(String[] args, String flag) {
        for (String a : args) {
            if (a.equalsIgnoreCase(flag)) {
                return true;
            }
        }
        return false;
    }

    private void bankCredit(CommandSender sender, String[] args) {
        if (args.length < 3) {
            tell(sender, "Usage: /company bank credit <player|company|faction>");
            return;
        }
        String name = joinFrom(args, 2);
        Loan.PartyType type = null;
        UUID id = null;
        Player p = Bukkit.getPlayerExact(name);
        // Pin 18 (S5): the company leg resolves through nameMatches,
        // as everywhere else on the unified surface - an ambiguous
        // bare name refuses and lists both instead of silently
        // first-matching; zero matches still falls to the faction leg.
        Company co = null;
        if (p == null) {
            java.util.List<Company> matches = manager().nameMatches(name);
            if (matches.size() > 1) {
                tell(sender, "&c\"" + name + "\" is ambiguous - it matches more than one company:");
                for (Company m : matches) {
                    tell(sender, "&c  " + manager().displayNameOf(m) + " (" + m.id().toString().substring(0, 8) + ")");
                }
                tell(sender, "&cUse the [Hybrid]/[Vanilla] tag or the short UUID to pick one.");
                return;
            }
            co = matches.isEmpty() ? null : matches.get(0);
        }
        if (p != null) {
            type = Loan.PartyType.PLAYER;
            id = p.getUniqueId();
        } else if (co != null) {
            type = Loan.PartyType.COMPANY;
            id = co.id();
        } else if (manager().factions() != null && manager().factions().byName(name, null) != null) {
            var f = manager().factions().byName(name, null);
            type = Loan.PartyType.FACTION;
            id = f.id();
        }
        if (type == null) {
            tell(sender, "&cNo player, company or faction named " + name + ".");
            return;
        }
        List<CreditEntry> entries = bank().creditOf(type, id);
        tell(sender, "Credit record for " + name + " (" + entries.size() + " entries, permanent):");
        tell(sender, "Lockout: " + bank().lockedOut(type, id) + " · Outstanding debt (18.14): "
                + CompanyManager.money(bank().outstandingDebtOf(type, id, type == Loan.PartyType.COMPANY && co != null ? co.debt() : 0)));
        for (CreditEntry e : entries) {
            tell(sender, " - " + e.kind() + " · " + e.detail()
                    + (e.outstandingDefault() > 0 ? " · outstanding " + CompanyManager.money(e.outstandingDefault()) : ""));
        }
    }

    /** Console/RCON + admin banking controls (SPEC 18.12 admin line, section 16). */
    private void bankAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("argutuscompanies.admin")) {
            tell(sender, "&cAdmin permission required.");
            return;
        }
        if (args.length == 0) {
            tell(sender, "Usage: /company bank admin audit | freeze <bank> | thaw <bank> | courtorder <loanId> | execute <loanId> <player> | foundingloan <company> <faction> | setnpc <company> on|off | ceiling <faction> <maxPrincipal> <maxServiceShare> | forcestate <loanId> <state> | service");
            return;
        }
        switch (args[0].toLowerCase()) {
            case "audit" -> {
                tell(sender, "Banking audit: " + bank().loans().size() + " loans, " + bank().applications().size()
                        + " open applications, " + bank().credit().size() + " credit entries.");
                for (Company co : manager().companies().values()) {
                    if (bank().isBank(co)) {
                        tell(sender, " - " + co.name() + " · equity " + CompanyManager.money(bank().equity(co))
                                + " · deposits " + CompanyManager.money(bank().totalDeposits(co.id()))
                                + " · reserveOK " + bank().reserveOk(co) + " · frozen " + co.bankFrozen());
                    }
                }
            }
            case "freeze", "thaw" -> {
                Company co = args.length >= 2 ? named(sender, joinFrom(args, 1)) : null;
                if (co != null) {
                    co.setBankFrozen(args[0].equalsIgnoreCase("freeze"));
                    manager().save();
                    tell(sender, co.name() + " freeze=" + co.bankFrozen());
                }
            }
            case "courtorder" -> {
                Loan l = args.length >= 2 ? bank().loanByShortId(args[1]) : null;
                if (l == null) {
                    tell(sender, "&cNo loan with that id.");
                } else {
                    err(sender, bank().recordCourtOrder(l, true));
                    tell(sender, "Court order recorded on loan " + l.shortId() + " (garnishment share " + l.garnishmentShare() + ").");
                }
            }
            case "execute" -> {
                Loan l = args.length >= 3 ? bank().loanByShortId(args[1]) : null;
                Player target = args.length >= 3 ? online(sender, args[2]) : null;
                if (l != null && target != null && sender instanceof Player actor) {
                    err(sender, bank().executeEquityPushout(actor, l, target));
                } else {
                    tell(sender, "Usage (in-game admin): /company bank admin execute <loanId> <newCeo>");
                }
            }
            case "foundingloan" -> {
                Company co = args.length >= 3 ? named(sender, joinRange(args, 1, args.length - 1)) : null;
                var f = (args.length >= 3 && manager().factions() != null)
                        ? manager().factions().byName(args[args.length - 1], null) : null;
                if (co != null && f != null) {
                    err(sender, bank().createFoundingLoan(co, f.id()));
                    tell(sender, "Founding loan created for " + co.name() + " (R13 token rate).");
                } else {
                    tell(sender, "Usage: /company bank admin foundingloan <company> <faction>");
                }
            }
            case "setnpc" -> {
                Company co = args.length >= 3 ? named(sender, joinRange(args, 1, args.length - 1)) : null;
                if (co != null) {
                    co.setNpcBank(args[args.length - 1].equalsIgnoreCase("on"));
                    manager().save();
                    tell(sender, co.name() + " npcBank=" + co.npcBank());
                }
            }
            case "ceiling" -> {
                var f = args.length >= 4 && manager().factions() != null ? manager().factions().byName(args[1], null) : null;
                Double maxP = args.length >= 4 ? amount(sender, args[2]) : null;
                Double maxS = args.length >= 4 ? amount(sender, args[3]) : null;
                if (f != null && maxP != null && maxS != null) {
                    bank().store().debtCeilings().put(f.id(), new double[]{maxP, maxS});
                    bank().save();
                    tell(sender, "Debt ceiling set for " + f.name() + ": max outstanding " + maxP + ", max daily service share " + maxS + ".");
                } else {
                    tell(sender, "Usage: /company bank admin ceiling <faction> <maxPrincipal> <maxServiceShare>");
                }
            }
            case "forcestate" -> {
                Loan l = args.length >= 3 ? bank().loanByShortId(args[1]) : null;
                if (l == null) {
                    tell(sender, "&cNo loan with that id.");
                } else {
                    try {
                        l.setState(Loan.State.valueOf(args[2].toUpperCase()));
                        bank().save();
                        tell(sender, "Loan " + l.shortId() + " forced to " + l.state() + ".");
                    } catch (IllegalArgumentException e) {
                        tell(sender, "&cStates: ACTIVE GRACE PENALTY DEFAULTED CLOSED COLLATERAL_EXECUTED");
                    }
                }
            }
            case "service" -> {
                bank().runDailyService();
                bank().save();
                manager().save();
                tell(sender, "Banking daily service run (servicing, deposit interest, freeze queues, NPC LEND).");
            }
            default -> tell(sender, "Usage: /company bank admin audit|freeze|thaw|courtorder|execute|foundingloan|setnpc|ceiling|forcestate|service");
        }
    }

    /** Text leg of the Members screen (SPEC 13A parity): same roster, same order (role, then name). */
    private void roster(CommandSender sender, Company co) {
        tell(sender, "Members of " + co.name() + " (" + co.memberCount() + "):");
        List<UUID> members = new ArrayList<>(co.allMembers());
        members.sort((a, b) -> {
            Role ra = co.roleOf(a);
            Role rb = co.roleOf(b);
            int byRole = Integer.compare(rb == null ? 0 : rb.level(), ra == null ? 0 : ra.level());
            return byRole != 0 ? byRole : manager().playerName(a).compareToIgnoreCase(manager().playerName(b));
        });
        for (UUID member : members) {
            Role r = co.roleOf(member);
            tell(sender, " - " + manager().playerName(member) + " · " + (r == null ? "?" : r.display()));
        }
    }

    /** Text leg of the Claims screen (SPEC 13A parity): same keys, HQ mark, landlord, eviction deadlines. */
    private void claimsList(CommandSender sender, Company co) {
        tell(sender, "Claims of " + co.name() + " (" + co.claims().size() + "/" + manager().claimCap(co) + "):");
        List<String> claims = new ArrayList<>(co.claims());
        claims.sort(String::compareTo);
        long now = System.currentTimeMillis();
        for (String key : claims) {
            String[] parts = key.split(":");
            String line = " - " + key + " · Chunk " + parts[1] + ", " + parts[2] + " in " + parts[0];
            if (key.equals(co.hqKey())) {
                line += " · ★ HQ";
            }
            UUID landlordId = co.claimLandlords().get(key);
            if (landlordId != null && manager().factions() != null) {
                var landlord = manager().factions().byId(landlordId, null);
                line += " · Landlord: " + (landlord == null ? "a dissolved faction"
                        : landlord.name() + " (" + landlord.governmentId() + ")");
            } else {
                line += " · Wilderness claim";
            }
            Long deadline = co.evictionDeadlines().get(key);
            if (deadline != null) {
                line += " · &cEVICTION in " + Math.max(0, (deadline - now) / 86_400_000) + " day(s)";
            }
            tell(sender, line);
        }
    }

    private void info(CommandSender sender, Company co) {
        tell(sender, "=== " + co.name() + " ===");
        tell(sender, "CEO: " + manager().playerName(co.ceo()) + " · Members: " + co.memberCount()
                + " (board " + co.board().size() + ", employees " + co.employees().size() + ")");
        tell(sender, "Industry: " + (co.industry() == null ? "none" : co.industry())
                + " · Tier " + manager().tierOf(co));
        tell(sender, "Treasury: " + CompanyManager.money(co.treasury())
                + " · Wage: " + CompanyManager.money(co.wage())
                + (co.inDebt() ? " · &cDebt: " + CompanyManager.money(co.debt()) : ""));
        tell(sender, "Claims: " + co.claims().size() + "/" + manager().claimCap(co)
                + " · HQ government: " + (manager().hqGovernment(co) == null ? "wilderness" : manager().hqGovernment(co)));
        // The info screen's conditional field set (SPEC 13A parity): the
        // text printer reports the same seven state lines for the same
        // Company object, under the same conditions.
        if (co.monopolyFaction() != null && co.monopolyExpiresAt() > System.currentTimeMillis()) {
            tell(sender, "Monopoly: " + co.monopolyIndustry() + " (expires in "
                    + (co.monopolyExpiresAt() - System.currentTimeMillis()) / 86_400_000 + "d)");
        }
        if (co.blessedBy() != null) {
            tell(sender, "Blessed by a Theocracy (faith premium)");
        }
        if (co.vassalOf() != null) {
            tell(sender, "Vassal company (Feudal land grants)");
        }
        if (co.certified(System.currentTimeMillis())) {
            tell(sender, "Technocracy CERTIFIED (efficiency boosts)");
        }
        if (co.expansionFrozen()) {
            tell(sender, "&cExpansion frozen (failed audit)");
        }
        if (co.tradeSuspended()) {
            tell(sender, "&cTrade suspended (declared unholy)");
        }
        if (co.parentCompany() != null) {
            Company parent = manager().byId(co.parentCompany());
            tell(sender, "Subsidiary of " + (parent == null ? "another company" : parent.name()));
        }
        if (co.striking()) {
            tell(sender, "&cON STRIKE - demand " + CompanyManager.money(manager().strikeDemand(co)));
        }
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("argutuscompanies.admin")) {
            tell(sender, "&cAdmin permission required.");
            return true;
        }
        if (args.length == 0) {
            tell(sender, "Usage: /company admin reload | found <player> <name...> | disband <company> | setceo <company> <player>");
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "reload" -> {
                plugin.reloadConfig();
                manager().load();
                tell(sender, "ArgutusCompanies reloaded (" + manager().companies().size() + " companies).");
            }
            case "found" -> {
                if (args.length < 3) {
                    tell(sender, "Usage: /company admin found <player> <name...>");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                UUID founder = target != null ? target.getUniqueId() : null;
                if (founder == null) {
                    try {
                        founder = UUID.fromString(args[1]);
                    } catch (IllegalArgumentException e) {
                        tell(sender, "&cPlayer " + args[1] + " is not online (or give a UUID).");
                        return true;
                    }
                }
                String name = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                String error = manager().createCompanyOffline(founder, name);
                if (error != null) {
                    err(sender, error);
                } else {
                    tell(sender, "Founded " + name + " for " + args[1] + ".");
                }
            }
            case "disband" -> {
                if (args.length < 2) {
                    tell(sender, "Usage: /company admin disband <company>");
                    return true;
                }
                Company co = named(sender, joinFrom(args, 1));
                if (co != null) {
                    // Admin dissolution is structural (20.4, L5): it
                    // routes through the gate like every dissolution -
                    // on the peer's company it files for the owner.
                    Player actorPlayer = sender instanceof Player p ? p : null;
                    String error = manager().disbandByAdmin(actorPlayer, co, sender.getName());
                    if (error != null) {
                        err(sender, error);
                    } else {
                        tell(sender, "Disbanded " + co.name() + ".");
                    }
                }
            }
            case "structural" -> {
                // Section 20.10: the structural-intent queue is visible.
                var pending = manager().pendingStructuralIntents();
                if (pending.isEmpty()) {
                    tell(sender, "No structural intents are pending.");
                } else {
                    tell(sender, pending.size() + " structural intent(s) pending:");
                    for (var intent : pending) {
                        long ageH = intent.getOrDefault("filed-at", "0").isEmpty() ? 0
                                : (System.currentTimeMillis() - Long.parseLong(intent.get("filed-at"))) / 3_600_000L;
                        tell(sender, "  " + intent.get("act") + " on company " + intent.get("company")
                                + " filed by " + intent.get("actor-name") + " (" + intent.get("filed-by")
                                + "), executes on " + intent.get("owner-server") + ", age " + ageH + "h");
                    }
                }
            }
            case "setceo" -> {
                if (args.length < 3) {
                    tell(sender, "Usage: /company admin setceo <company> <player>");
                    return true;
                }
                Company co = named(sender, joinRange(args, 1, args.length - 1));
                Player target = online(sender, args[args.length - 1]);
                if (co != null && target != null) {
                    Company other = manager().companyOf(target.getUniqueId());
                    if (other != null && other != co) {
                        tell(sender, "&cThat player belongs to another company.");
                        return true;
                    }
                    UUID old = co.ceo();
                    co.employees().remove(target.getUniqueId());
                    co.board().remove(target.getUniqueId());
                    co.setCeo(target.getUniqueId());
                    co.employees().put(old, System.currentTimeMillis());
                    manager().save();
                    tell(sender, target.getName() + " is now CEO of " + co.name() + ".");
                }
            }
            default -> tell(sender, "Usage: /company admin reload | found | disband | setceo");
        }
        return true;
    }

    private void help(CommandSender sender) {
        tell(sender, "=== ArgutusCompanies ===");
        tell(sender, "&e/company&f opens the GUI hub - every flow below is in the menus.");
        tell(sender, "create <name> · disband confirm · info [company] · list · members · claims · invite <player> · accept · leave · fire <player> · board add|remove <player>");
        tell(sender, "deposit|withdraw <amount> · balance · wage set <amount>");
        tell(sender, "claim · unclaim · sethq · sethome · home · industry set <job> · storage · sell");
        tell(sender, "tenancy|charter grant|revoke <company> (faction leadership; charter grant charges the first rent period to the company)");
        tell(sender, "charter terms [company] · charter rent [token] · charter renew accept|counter|relocate · charter farm grant <company> [share%]|revoke <company>|info (SPEC 30 rent/renewal/tax farm - CEO pays rent and negotiates; token rent only when enabled)");
        tell(sender, "monopoly grant · bless · unholy · vassal · requisition · nationalize · collectivize call|vote (state actions)");
        tell(sender, "pushout call <boardMember>|vote · strike call|settle|fire");
        tell(sender, "debt pay <amount> · debt buyout <company> seize <appointee>|dissolve");
        tell(sender, "contract list|post|accept|deliver|done|confirm|cancel");
        tell(sender, "spy intel|siphon <company> · spy mole <company>|end");
        tell(sender, "bank open|vault|book|applications|pending|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|forgive|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans (SPEC 18)");
        tell(sender, "bank pending lists applications awaiting YOUR confirmation (yours, your company's, your faction's); bank apply borrows as you — add --company, --faction or --citizen to borrow as them instead");
        tell(sender, "market list|info|portfolio|buy|sell|short|cover|margin|bond|index|listcompany|delist|dividend|control|boardclaim [self|company|faction] (SPEC 19/31/32 - valuation-priced shares, market maker, shorts/margin, bonds, index fund; trades print the quote first - append confirm to execute)");
        tell(sender, "town found <name>|list|info|policy|treasury|rename|transfer|dissolve (SPEC 27 company towns - CEO administers, host faction law applies; needs ArgutusNPCs)");
        tell(sender, "charter <town> <oligarchy|technocracy|republic|junta> [secede] [dissolve] (SPEC 28 sovereign faction from a company town - CEO only, 25,000 endowment; run once for the quote, again to confirm; charter grant|revoke stays the state action)");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("help", "gui", "create", "disband", "info", "list", "members", "claims", "invite", "accept", "leave",
                    "fire", "board", "deposit", "withdraw", "balance", "wage", "claim", "unclaim", "sethq", "sethome",
                    "home", "industry", "storage", "sell", "tenancy", "charter", "monopoly", "bless", "unholy",
                    "vassal", "requisition", "nationalize", "collectivize", "pushout", "strike", "debt", "contract",
                    "spy", "bank", "market", "town"));
            // Completion offers only what the handler would accept from
            // this sender (pre-deploy NEW-4): the admin family refuses
            // non-admins, so it is offered to admins only.
            if (sender.hasPermission("argutuscompanies.admin")) {
                subs.add("admin");
            }
            for (String s : subs) {
                if (s.startsWith(args[0].toLowerCase())) {
                    out.add(s);
                }
            }
        } else if (args.length == 2) {
            switch (args[0].toLowerCase()) {
                case "info", "bless", "unholy", "vassal", "requisition", "nationalize" ->
                        manager().companies().values().forEach(c -> out.add(c.name()));
                case "invite" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                // 1.3.12 (audit NEW-1): fire resolves member RECORDS,
                // so completion offers the company's own record names
                // — offline members included — not the online list.
                // Invite stays online-only: an invite needs its target
                // present, on both legs.
                case "fire" -> out.addAll(memberCompletion(sender, false));
                case "board" -> out.addAll(List.of("add", "remove"));
                case "tenancy" -> out.addAll(List.of("grant", "revoke"));
                case "charter" -> out.addAll(List.of("grant", "revoke", "terms", "rent", "renew", "farm"));
                // Full-audit V-03: monopoly's grant completes like its
                // tenancy/charter siblings (it was typed blind).
                case "monopoly" -> out.add("grant");
                // Full-audit V-10: the company admin family's verbs
                // complete for permission holders, as its parser
                // accepts them.
                case "admin" -> {
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        out.addAll(List.of("reload", "found", "disband", "setceo"));
                    }
                }
                case "collectivize" -> out.addAll(List.of("call", "vote"));
                case "industry" -> out.add("set");
                case "wage" -> out.add("set");
                case "disband" -> out.add("confirm");
                case "pushout" -> out.addAll(List.of("call", "vote"));
                case "strike" -> out.addAll(List.of("call", "settle", "fire"));
                case "debt" -> out.addAll(List.of("pay", "buyout"));
                case "contract" -> out.addAll(List.of("list", "post", "accept", "deliver", "done", "confirm", "cancel"));
                case "spy" -> out.addAll(List.of("intel", "siphon", "mole"));
                case "town" -> out.addAll(com.argutus.companies.logic.CompanyTownMath.SUBCOMMANDS);
                case "bank" -> {
                    out.addAll(List.of("open", "vault", "book", "applications", "pending", "apply", "approve", "counter",
                            "decline", "confirmapp", "loans", "loan", "prepay", "cure", "forgive", "deposit", "withdraw", "sellloan",
                            "credit", "execute", "waivecapital", "setrate", "guarantee", "microloans"));
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        out.add("admin");
                    }
                }
                case "market" -> {
                    out.addAll(List.of("list", "info", "portfolio", "buy", "sell", "short", "cover",
                            "margin", "bond", "index", "option", "future", "proxy", "bank", "listcompany",
                            "delist", "dividend", "control", "boardclaim"));
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        out.add("admin");
                    }
                }
                default -> {
                }
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("market")) {
            switch (args[1].toLowerCase()) {
                case "info", "buy", "sell", "short", "cover", "margin", "control", "boardclaim" ->
                        market().listedCompanies().forEach(c -> out.add(c.name()));
                case "bond" -> out.addAll(List.of("info", "buy", "issue", "offer", "accept", "cancel", "offers"));
                case "index" -> out.addAll(List.of("buy", "sell", "self", "company", "faction"));
                case "option" -> out.addAll(List.of("info", "buy", "write", "cancel"));
                case "future", "futures" -> out.addAll(List.of("info", "long", "short"));
                case "proxy" -> out.addAll(List.of("info", "start", "vote", "defend", "knight"));
                case "bank" -> out.addAll(List.of("info", "panic", "bailout"));
                case "delist" -> out.add("confirm");
                case "portfolio" -> out.addAll(List.of("self", "company", "faction"));
                case "admin" -> {
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        out.addAll(List.of("close", "npctrader", "ceiling", "audit"));
                    }
                }
                default -> {
                }
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("bank")) {
            switch (args[1].toLowerCase()) {
                case "approve", "decline", "counter" ->
                        bank().applications().values().forEach(a -> out.add(a.shortId()));
                case "confirmapp", "waivecapital" -> {
                    // Full-audit V-06: the borrower acts complete the
                    // signer's OWN pending set — the GUI borrower
                    // screen's signer filter (Menus.borrowerAppVisible)
                    // over the confirmable states — not every
                    // application's short id server-wide. Console
                    // senders keep the full set (no signer identity).
                    if (sender instanceof Player p) {
                        Company ownCo = manager().companyOf(p.getUniqueId());
                        var f = manager().factions() == null ? null
                                : manager().factions().factionOf(p.getUniqueId());
                        for (LoanApplication a : bank().applications().values()) {
                            boolean visible = Menus.borrowerAppVisible(a.borrowerType(), a.borrowerId(),
                                    p.getUniqueId(), ownCo == null ? null : ownCo.id(),
                                    f == null ? null : f.id());
                            if (visible && (a.state() == LoanApplication.State.AWAITING_CONFIRM
                                    || a.state() == LoanApplication.State.COUNTERED)) {
                                out.add(a.shortId());
                            }
                        }
                    } else {
                        bank().applications().values().forEach(a -> out.add(a.shortId()));
                    }
                }
                case "loan", "prepay", "cure", "forgive", "sellloan", "execute" ->
                        bank().loans().values().forEach(l -> out.add(l.shortId()));
                case "apply", "deposit", "withdraw", "guarantee" ->
                        manager().companies().values().forEach(c -> out.add(c.name()));
                case "credit" -> {
                    // bankCredit resolves an online player, a company, or
                    // a faction by name (pre-deploy NEW-4) — offer all
                    // three target kinds the parser accepts.
                    Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                    manager().companies().values().forEach(c -> out.add(c.name()));
                    if (manager().factions() != null) {
                        out.addAll(manager().factions().factionNames());
                    }
                }
                case "admin" -> {
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        out.addAll(List.of("audit", "freeze", "thaw", "courtorder", "execute",
                                "foundingloan", "setnpc", "ceiling", "forcestate", "service"));
                    }
                }
                case "microloans" -> out.addAll(List.of("on", "off"));
                default -> {
                }
            }
        } else if (args.length == 3) {
            switch (args[0].toLowerCase()) {
                // 1.3.12 (audit NEW-1): board add/remove resolve member
                // RECORDS — completion offers the company's record
                // names, as fire's does, not the online list.
                case "board" -> out.addAll(memberCompletion(sender, false));
                case "contract" -> {
                    if (args[1].equalsIgnoreCase("post")) {
                        out.addAll(List.of("player", "company", "faction"));
                    } else if (List.of("accept", "deliver", "done", "confirm", "cancel").contains(args[1].toLowerCase())) {
                        manager().contracts().values().forEach(ct -> out.add(ct.id().toString().substring(0, 8)));
                    }
                }
                case "tenancy" ->
                        manager().companies().values().forEach(c -> out.add(c.name()));
                case "charter" -> {
                    switch (args[1].toLowerCase()) {
                        case "grant", "revoke", "terms" ->
                                manager().companies().values().forEach(c -> out.add(c.name()));
                        case "rent" -> out.add("token");
                        case "renew" -> out.addAll(List.of("accept", "counter", "relocate"));
                        case "farm" -> out.addAll(List.of("grant", "revoke", "info"));
                        default -> {
                        }
                    }
                }
                case "monopoly" -> {
                    // Full-audit V-03: grant's company-name position.
                    if (args[1].equalsIgnoreCase("grant")) {
                        manager().companies().values().forEach(c -> out.add(c.name()));
                    }
                }
                case "admin" -> {
                    // Full-audit V-10: found takes a player; disband
                    // and setceo take a company (setceo's player is
                    // the depth-4 position, completed below).
                    if (sender.hasPermission("argutuscompanies.admin")) {
                        if (args[1].equalsIgnoreCase("found")) {
                            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                        } else if (args[1].equalsIgnoreCase("disband") || args[1].equalsIgnoreCase("setceo")) {
                            manager().companies().values().forEach(c -> out.add(c.name()));
                        }
                    }
                }
                case "spy" -> {
                    // spy mole accepts a company name OR the end token
                    // (pre-deploy NEW-4); intel/siphon take names only.
                    if (args[1].equalsIgnoreCase("mole")) {
                        out.add("end");
                    }
                    manager().companies().values().forEach(c -> out.add(c.name()));
                }
                case "collectivize" -> {
                    if (args[1].equalsIgnoreCase("call")) {
                        manager().companies().values().forEach(c -> out.add(c.name()));
                    }
                }
                case "industry" -> {
                    if (args[1].equalsIgnoreCase("set")) {
                        Industries.ALL.forEach(i -> out.add(i.jobId()));
                    }
                }
                case "pushout" -> {
                    if (args[1].equalsIgnoreCase("call")) {
                        // 1.3.12 (audit NEW-1): the pushout candidate
                        // set is the board — completion offers the
                        // board's record names, offline included,
                        // mirroring the GUI candidates screen.
                        out.addAll(memberCompletion(sender, true));
                    }
                }
                case "debt" -> {
                    if (args[1].equalsIgnoreCase("buyout")) {
                        manager().companies().values().forEach(c -> out.add(c.name()));
                    }
                }
                default -> {
                }
            }
        } else if (args.length >= 4) {
            if (args[0].equalsIgnoreCase("charter") && args[1].equalsIgnoreCase("farm")
                    && (args[2].equalsIgnoreCase("grant") || args[2].equalsIgnoreCase("revoke"))) {
                // SPEC 30: farm grant/revoke take a company name here.
                manager().companies().values().forEach(c -> out.add(c.name()));
            } else if (args[0].equalsIgnoreCase("market")) {
                switch (args[1].toLowerCase()) {
                    case "buy", "sell" -> out.addAll(List.of("self", "company", "faction", "confirm"));
                    case "control", "boardclaim" -> {
                        out.addAll(List.of("self", "company", "faction"));
                        Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                    }
                    case "admin" -> {
                        // Full-audit V-10: market admin's targets —
                        // npctrader's company (then its on|off), and
                        // ceiling's faction.
                        if (sender.hasPermission("argutuscompanies.admin")) {
                            if (args[2].equalsIgnoreCase("npctrader")) {
                                if (args.length == 4) {
                                    manager().companies().values().forEach(c -> out.add(c.name()));
                                } else {
                                    out.addAll(List.of("on", "off"));
                                }
                            } else if (args[2].equalsIgnoreCase("ceiling") && args.length == 4
                                    && manager().factions() != null) {
                                out.addAll(manager().factions().factionNames());
                            }
                        }
                    }
                    default -> {
                    }
                }
            } else if (args[0].equalsIgnoreCase("bank") && args[1].equalsIgnoreCase("admin")) {
                // Full-audit V-10: bank admin's targets, at the
                // positions bankAdmin reads them (its arguments start
                // at args[2]): freeze/thaw take a company name (the
                // remainder), setnpc a company name then its trailing
                // on|off, courtorder a loan id, forcestate a loan id
                // then a Loan.State name (the two fixed-token
                // positions resolve via bankAdminFixedTokens —
                // re-audit N-1), execute a loan id then the new CEO,
                // foundingloan a company then its faction, ceiling a
                // faction.
                if (sender.hasPermission("argutuscompanies.admin")) {
                    switch (args[2].toLowerCase()) {
                        case "freeze", "thaw" ->
                                manager().companies().values().forEach(c -> out.add(c.name()));
                        case "setnpc" -> {
                            List<String> fixed = bankAdminFixedTokens("setnpc", args.length);
                            if (fixed != null) {
                                out.addAll(fixed);
                            } else {
                                manager().companies().values().forEach(c -> out.add(c.name()));
                            }
                        }
                        case "courtorder" -> {
                            if (args.length == 4) {
                                bank().loans().values().forEach(l -> out.add(l.shortId()));
                            }
                        }
                        case "forcestate" -> {
                            List<String> fixed = bankAdminFixedTokens("forcestate", args.length);
                            if (fixed != null) {
                                out.addAll(fixed);
                            } else if (args.length == 4) {
                                bank().loans().values().forEach(l -> out.add(l.shortId()));
                            }
                        }
                        case "execute" -> {
                            if (args.length == 4) {
                                bank().loans().values().forEach(l -> out.add(l.shortId()));
                            } else if (args.length == 5) {
                                Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                            }
                        }
                        case "foundingloan" -> {
                            if (args.length == 4) {
                                manager().companies().values().forEach(c -> out.add(c.name()));
                            } else if (args.length == 5 && manager().factions() != null) {
                                out.addAll(manager().factions().factionNames());
                            }
                        }
                        case "ceiling" -> {
                            if (args.length == 4 && manager().factions() != null) {
                                out.addAll(manager().factions().factionNames());
                            }
                        }
                        default -> {
                        }
                    }
                }
            } else if (args[0].equalsIgnoreCase("bank")) {
                switch (args[1].toLowerCase()) {
                    // Full-audit V-11: sellloan's buyer-bank position
                    // (the name is the remainder before the price —
                    // offered at every depth, as debt buyout offers
                    // its appointee) and execute's new-CEO position.
                    case "sellloan" -> manager().companies().values().forEach(c -> out.add(c.name()));
                    case "execute" -> {
                        if (args.length == 4) {
                            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                        }
                    }
                    // Full-audit V-07: the borrower-type flags are
                    // scanned from anywhere in the argument list, so
                    // they complete at every apply depth.
                    case "apply" -> out.addAll(List.of("--company", "--faction", "--citizen"));
                    default -> {
                    }
                }
            } else if (args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("setceo")) {
                // Full-audit V-10: setceo's new-CEO player position
                // (the company name is the remainder before it).
                if (sender.hasPermission("argutuscompanies.admin")) {
                    Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                }
            } else if (args[0].equalsIgnoreCase("debt") && args[1].equalsIgnoreCase("buyout")) {
                if (args.length == 4) {
                    out.addAll(List.of("seize", "dissolve"));
                } else {
                    Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                }
            } else if (args[0].equalsIgnoreCase("contract") && args[1].equalsIgnoreCase("accept")) {
                // §71 (1.3.14): the gift flag is the token after the
                // contract id — the exact position the parser reads it.
                if (args.length == 4) {
                    out.add("gift");
                }
            } else if (args[0].equalsIgnoreCase("contract") && args[1].equalsIgnoreCase("post")) {
                // The post grammar's remaining fixed tokens, at exactly
                // the positions the parser reads them (pre-deploy NEW-4):
                // kind after the poster type; open|closed after the
                // reward (service) or after item + amount (delivery).
                // The reward, item and amount are free values — nothing
                // to offer at those positions.
                if (args.length == 4) {
                    out.addAll(List.of("delivery", "service"));
                } else if (args.length == 6 && args[3].equalsIgnoreCase("service")) {
                    out.addAll(List.of("open", "closed"));
                } else if (args.length == 8 && args[3].equalsIgnoreCase("delivery")) {
                    out.addAll(List.of("open", "closed"));
                }
            }
        }
        return out;
    }
}
