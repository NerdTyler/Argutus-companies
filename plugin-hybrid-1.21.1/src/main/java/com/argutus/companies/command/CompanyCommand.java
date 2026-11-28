package com.argutus.companies.command;

import com.argutus.companies.ArgutusCompanies;
import com.argutus.companies.BankManager;
import com.argutus.companies.CompanyManager;
import com.argutus.companies.MarketManager;
import com.argutus.companies.logic.BankMath;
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
            case "bank" -> bank(sender, player, args);
            case "market" -> market(sender, player, args);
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

    // ---------- stock market (SPEC section 19.12: full text parity with the Market GUI) ----------

    private MarketManager market() {
        return plugin.market();
    }

    private void market(CommandSender sender, Player player, String[] args) {
        if (args.length < 2) {
            tell(sender, "Usage: /company market list|info|portfolio|buy|sell|listcompany|delist|dividend|control|boardclaim|admin");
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
            }
            case "info" -> {
                Company co = args.length >= 3 ? named(sender, joinFrom(args, 2)) : null;
                if (co != null) {
                    marketInfo(sender, co);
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
            }
            case "buy", "sell" -> marketTrade(sender, player, args, args[1].equalsIgnoreCase("buy"));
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
            default -> tell(sender, "Usage: /company market list|info|portfolio|buy|sell|listcompany|delist|dividend|control|boardclaim|admin");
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
    }

    /** buy/sell grammar: market buy|sell <company...> <shares> [self|company|faction] - parsed from the end. */
    private void marketTrade(CommandSender sender, Player player, String[] args, boolean buy) {
        String verb = buy ? "buy" : "sell";
        if (args.length < 4) {
            tell(sender, "Usage: /company market " + verb + " <company> <shares> [self|company|faction]");
            return;
        }
        int end = args.length;
        String mode = "self";
        String last = args[end - 1].toLowerCase();
        if (last.equals("self") || last.equals("company") || last.equals("faction")) {
            mode = last;
            end--;
        }
        int shares;
        try {
            shares = Integer.parseInt(args[end - 1]);
        } catch (NumberFormatException e) {
            tell(sender, "&cShare count must be a whole number: /company market " + verb + " <company> <shares> [mode]");
            return;
        }
        Company co = named(sender, joinRange(args, 2, end - 1));
        if (co == null) {
            return;
        }
        MarketMath.Holder h = market().resolveHolder(player, mode);
        if (h == null) {
            tell(sender, "&cYou have no " + mode + " to trade for.");
            return;
        }
        MarketManager.TradeResult r = buy ? market().buy(player, h, co, shares) : market().sell(player, h, co, shares);
        if (r.error() != null) {
            tell(sender, "&c" + r.error());
            return;
        }
        if (buy) {
            tell(sender, "Bought " + r.filled() + " shares of " + co.name() + " for "
                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spreadBurned())
                    + " spread burned) as " + market().holderName(h) + ".");
        } else {
            tell(sender, "Sold " + r.filled() + " shares of " + co.name() + " for "
                    + CompanyManager.money(r.moved()) + " (" + CompanyManager.money(r.spreadBurned())
                    + " spread burned) as " + market().holderName(h) + "."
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
            tell(sender, "Usage: /company bank open|vault|book|applications|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans");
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
                            + CompanyManager.money(BankMath.originationFee(a.amount(), bank().cfg())) + " (burned).");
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
            default -> tell(sender, "Usage: /company bank open|vault|book|applications|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans");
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
            tell(sender, "Usage: /company bank apply <bank> <amount> <days> <ratePerDay> [none|claim|item|equity|revenue] [ref] [purpose...]");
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
            tell(sender, "Usage: /company bank apply <bank> <amount> <days> <ratePerDay> [collateral...]");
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
        Company co = manager().byName(name);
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
        tell(sender, "bank open|vault|book|applications|apply|approve|counter|decline|confirmapp|loans|loan|prepay|cure|deposit|withdraw|sellloan|credit|execute|waivecapital|setrate|guarantee|microloans (SPEC 18)");
        tell(sender, "market list|info|portfolio|buy|sell|listcompany|delist|dividend|control|boardclaim [self|company|faction] (SPEC 19 - valuation-priced shares, spread burned)");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("help", "gui", "create", "disband", "info", "list", "invite", "accept", "leave",
                    "fire", "board", "deposit", "withdraw", "balance", "wage", "claim", "unclaim", "sethq", "sethome",
                    "home", "industry", "storage", "sell", "tenancy", "charter", "monopoly", "bless", "unholy",
                    "vassal", "requisition", "nationalize", "collectivize", "pushout", "strike", "debt", "contract",
                    "spy", "bank", "market", "admin")) {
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
                case "bank" -> out.addAll(List.of("open", "vault", "book", "applications", "apply", "approve", "counter",
                        "decline", "confirmapp", "loans", "loan", "prepay", "cure", "deposit", "withdraw", "sellloan",
                        "credit", "execute", "waivecapital", "setrate", "guarantee", "microloans", "admin"));
                case "market" -> out.addAll(List.of("list", "info", "portfolio", "buy", "sell", "listcompany",
                        "delist", "dividend", "control", "boardclaim", "admin"));
                default -> {
                }
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("market")) {
            switch (args[1].toLowerCase()) {
                case "info", "buy", "sell", "control", "boardclaim" ->
                        market().listedCompanies().forEach(c -> out.add(c.name()));
                case "delist" -> out.add("confirm");
                case "portfolio" -> out.addAll(List.of("self", "company", "faction"));
                case "admin" -> out.addAll(List.of("close", "npctrader", "ceiling", "audit"));
                default -> {
                }
            }
        } else if (args.length == 3 && args[0].equalsIgnoreCase("bank")) {
            switch (args[1].toLowerCase()) {
                case "approve", "decline", "confirmapp", "waivecapital" ->
                        bank().applications().values().forEach(a -> out.add(a.shortId()));
                case "loan", "prepay", "cure", "sellloan", "execute" ->
                        bank().loans().values().forEach(l -> out.add(l.shortId()));
                case "apply", "deposit", "withdraw", "guarantee", "credit" ->
                        manager().companies().values().forEach(c -> out.add(c.name()));
                case "admin" -> out.addAll(List.of("audit", "freeze", "thaw", "courtorder", "execute",
                        "foundingloan", "setnpc", "ceiling", "forcestate", "service"));
                case "microloans" -> out.addAll(List.of("on", "off"));
                default -> {
                }
            }
        }
        return out;
    }
}
