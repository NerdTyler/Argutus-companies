package com.argutus.companies.command;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.Contract;
import com.argutus.companies.model.Role;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * /company command layer. The GUI (SPEC section 13A) is the primary
 * interface; these commands are the same service layer exposed for
 * console, RCON, admins and keyboard-first players. Running /company
 * with no arguments as a player opens the GUI hub.
 */
public final class CompanyCommand implements CommandExecutor, TabCompleter {

    private final ArgutusCompanies plugin;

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
        Company co = manager().byName(name);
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
                        manager().disbandCompany(co, "disbanded by its CEO", player.getName());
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
                Player target = args.length >= 2 ? online(sender, args[1]) : null;
                if (co != null && target != null) {
                    err(sender, manager().fire(player, co, target));
                }
            }
            case "board" -> {
                Company co = needOwn(player);
                if (co != null && args.length >= 3) {
                    Player target = online(sender, args[2]);
                    if (target != null) {
                        if (args[1].equalsIgnoreCase("add")) {
                            err(sender, manager().boardAdd(player, co, target));
                        } else if (args[1].equalsIgnoreCase("remove")) {
                            err(sender, manager().boardRemove(player, co, target));
                        } else {
                            tell(sender, "Usage: /company board add|remove <player>");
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
                    } else if (amt != null) {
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
                    tell(sender, "Usage: /company industry set <miner|woodcutter|digger|farmer|fisher|hunter>");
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
                if (args.length >= 3) {
                    Company target = named(sender, joinFrom(args, 2));
                    if (target != null) {
                        if (args[1].equalsIgnoreCase("grant")) {
                            err(sender, manager().charterGrant(player, target));
                        } else if (args[1].equalsIgnoreCase("revoke")) {
                            err(sender, manager().charterRevoke(player, target));
                        } else {
                            tell(sender, "Usage: /company charter grant|revoke <company>");
                        }
                    }
                } else {
                    tell(sender, "Usage: /company charter grant|revoke <company>");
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
                        Player target = online(sender, args[2]);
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
            default -> help(sender);
        }
        return true;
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
            tell(sender, "Contracts board (" + manager().contracts().size() + "):");
            for (Contract ct : manager().contracts().values()) {
                tell(sender, " - [" + ct.id().toString().substring(0, 8) + "] " + ct.state() + " · "
                        + ct.kind() + " · " + CompanyManager.money(ct.reward()) + " · " + ct.description()
                        + " · by " + ct.posterName());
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
                    err(sender, manager().acceptContract(player, ct));
                }
            }
            case "deliver" -> {
                Contract ct = shortContract(sender, args);
                if (ct != null) {
                    String e = manager().deliverContract(player, ct);
                    if (e != null) {
                        err(sender, e);
                    } else {
                        tell(sender, "Delivered. Progress: " + ct.delivered() + "/" + ct.amount());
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
                    manager().disbandCompany(co, "disbanded by an admin", sender.getName());
                    tell(sender, "Disbanded " + co.name() + ".");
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
        tell(sender, "create <name> · info [company] · list · invite <player> · accept · leave · fire <player> · board add|remove <player>");
        tell(sender, "deposit|withdraw <amount> · balance · wage set <amount>");
        tell(sender, "claim · unclaim · sethq · sethome · home · industry set <job> · storage · sell");
        tell(sender, "tenancy|charter grant|revoke <company> (faction leadership)");
        tell(sender, "monopoly grant · bless · unholy · vassal · requisition · nationalize · collectivize call|vote (state actions)");
        tell(sender, "pushout call <boardMember>|vote · strike call|settle|fire");
        tell(sender, "debt pay <amount> · debt buyout <company> seize <appointee>|dissolve");
        tell(sender, "contract list|post|accept|deliver|done|confirm|cancel");
        tell(sender, "spy intel|siphon <company> · spy mole <company>|end");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("help", "gui", "create", "disband", "info", "list", "invite", "accept", "leave",
                    "fire", "board", "deposit", "withdraw", "balance", "wage", "claim", "unclaim", "sethq", "sethome",
                    "home", "industry", "storage", "sell", "tenancy", "charter", "monopoly", "bless", "unholy",
                    "vassal", "requisition", "nationalize", "collectivize", "pushout", "strike", "debt", "contract",
                    "spy", "admin")) {
                if (s.startsWith(args[0].toLowerCase())) {
                    out.add(s);
                }
            }
        } else if (args.length == 2) {
            switch (args[0].toLowerCase()) {
                case "info", "bless", "unholy", "vassal", "requisition", "nationalize" ->
                        manager().companies().values().forEach(c -> out.add(c.name()));
                case "invite", "fire" -> Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
                case "board" -> out.addAll(List.of("add", "remove"));
                case "tenancy", "charter", "collectivize" -> out.addAll(List.of("grant", "revoke", "call"));
                case "industry" -> out.add("set");
                case "pushout" -> out.addAll(List.of("call", "vote"));
                case "strike" -> out.addAll(List.of("call", "settle", "fire"));
                case "debt" -> out.addAll(List.of("pay", "buyout"));
                case "contract" -> out.addAll(List.of("list", "post", "accept", "deliver", "done", "confirm", "cancel"));
                case "spy" -> out.addAll(List.of("intel", "siphon", "mole"));
                default -> {
                }
            }
        }
        return out;
    }
}
