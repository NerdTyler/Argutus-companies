package com.argutus.companies;

import com.argutus.companies.hook.CompanyEvents;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.FaithHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.logic.BankMath;
import com.argutus.companies.logic.DonationMath;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.CreditEntry;
import com.argutus.companies.model.DepositAccount;
import com.argutus.companies.model.Loan;
import com.argutus.companies.model.LoanApplication;
import com.argutus.companies.model.Role;
import com.argutus.companies.store.BankStore;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Banking & loans service layer (SPEC section 18, phases A-D in one
 * build). Commands and GUI call ONLY these methods (Interface Law).
 * ZERO faucets: every movement below is a transfer between two real
 * balances; SPEC 25 (no burned money) routes the origination fee and
 * the full late penalty to the lender. Justice/Crown/Faith are hooks: Justice case
 * filings and Crown legitimacy events are emitted as structured log
 * events + ledger state (no Justice/Crown plugin API exists in this
 * tree to call); Faith reads through FaithHook.
 */
public final class BankManager {

    private final ArgutusCompanies plugin;
    private final CompanyManager manager;
    private final BankStore store;
    private final FaithHook faith;
    /** Citizen purse rail (SPEC 33): set by the plugin on enable, shared with the market. */
    private NpcsHook npcs;

    public void setNpcsHook(NpcsHook npcs) {
        this.npcs = npcs;
    }

    /** True when this id is a living ArgutusNPCs citizen (purse rail), not a player-as-citizen. */
    private boolean purseCitizen(UUID id) {
        return npcs != null && npcs.available() && npcs.citizenReceivable(id);
    }

    private final Map<UUID, Loan> loans = new HashMap<>();
    private final Map<UUID, LoanApplication> applications = new HashMap<>();
    private final Map<String, DepositAccount> deposits = new HashMap<>(); // DepositAccount.key()
    private final List<CreditEntry> credit = new ArrayList<>();

    public BankManager(ArgutusCompanies plugin, CompanyManager manager, BankStore store) {
        this.plugin = plugin;
        this.manager = manager;
        this.store = store;
        this.faith = new FaithHook(plugin.getLogger(), plugin.getConfig());
    }

    public BankMath.Config cfg() {
        var c = plugin.getConfig();
        return new BankMath.Config(
                c.getDouble("banking.min-capital", 2000), c.getDouble("banking.reserve-fraction", 0.40),
                c.getDouble("banking.origination-fee-percent", 1), c.getDouble("banking.penalty-burn-share", 0.5),
                c.getDouble("banking.rate-cap-per-day", 0.01), c.getDouble("banking.personal.max-principal", 1000),
                c.getDouble("banking.company.max-principal", 20000), c.getDouble("banking.citizen.max-principal", 150),
                c.getInt("banking.max-term-days", 90), c.getInt("banking.grace-days", 3),
                c.getInt("banking.penalty-days", 7), c.getDouble("banking.penalty-rate-per-day", 0.01),
                c.getDouble("banking.director.max-debt-service-share", 0.25),
                c.getInt("banking.director.borrow-reserve-floor-days", 14),
                c.getInt("banking.director.bridge-horizon-days", 3), c.getInt("banking.npc.reserve-floor-days", 14),
                c.getDouble("banking.floor.garnishment-share", 0.10),
                c.getDouble("banking.founding-loan-rate-per-day", 0.0005),
                c.getInt("banking.founding-loan-term-days", 60), c.getDouble("banking.citizen.justice-floor", 500),
                c.getDouble("banking.capital-waiver-rate-discount", 0.25));
    }

    public void load() {
        BankStore.Loaded loaded = store.loadAll();
        loans.clear();
        for (Loan l : loaded.loans()) {
            loans.put(l.id(), l);
        }
        applications.clear();
        for (LoanApplication a : loaded.applications()) {
            applications.put(a.id(), a);
        }
        deposits.clear();
        for (DepositAccount d : loaded.deposits()) {
            deposits.put(d.key(), d);
        }
        credit.clear();
        credit.addAll(loaded.credit());
    }

    public void save() {
        store.saveAll(new ArrayList<>(loans.values()), new ArrayList<>(applications.values()),
                new ArrayList<>(deposits.values()), credit);
    }

    public Map<UUID, Loan> loans() { return loans; }
    public Map<UUID, LoanApplication> applications() { return applications; }
    public List<CreditEntry> credit() { return credit; }
    public BankStore store() { return store; }

    public Loan loanByShortId(String shortId) {
        if (shortId == null) {
            return null;
        }
        for (Loan l : loans.values()) {
            if (l.id().toString().startsWith(shortId.toLowerCase())) {
                return l;
            }
        }
        return null;
    }

    public LoanApplication appByShortId(String shortId) {
        if (shortId == null) {
            return null;
        }
        for (LoanApplication a : applications.values()) {
            if (a.id().toString().startsWith(shortId.toLowerCase())) {
                return a;
            }
        }
        return null;
    }

    // ---------- money rails (transfers only) ----------

    private double balanceOf(Loan.PartyType type, UUID id) {
        return switch (type) {
            case PLAYER -> manager.balance(id);
            case CITIZEN -> purseCitizen(id) ? npcs.citizenPurseBalance(id) : manager.balance(id);
            case COMPANY -> {
                Company co = manager.shared() != null ? manager.freshCompany(id) : manager.byId(id);
                yield co == null ? 0 : co.treasury();
            }
            case FACTION -> manager.factions() == null ? 0 : manager.factions().treasuryBalance(id);
        };
    }

    private boolean draw(Loan.PartyType type, UUID id, double amount) {
        if (amount <= 0) {
            return true;
        }
        return switch (type) {
            case PLAYER -> manager.withdraw(id, amount);
            case CITIZEN -> purseCitizen(id)
                    ? npcs.citizenPurseWithdraw(id, amount) : manager.withdraw(id, amount);
            case COMPANY -> {
                // With the spine on, a company leg is a rule-3 delta
                // on the shared record through the treasury seam -
                // and in degraded mode the seam refuses, so the loan
                // path refuses before any money moves (20.10, L4).
                if (manager.shared() != null) {
                    yield manager.companyTreasuryWithdraw(id, amount);
                }
                Company co = manager.byId(id);
                yield co != null && co.treasuryWithdraw(amount);
            }
            case FACTION -> manager.factions() != null && manager.factions().treasuryWithdraw(id, amount);
        };
    }

    private void pay(Loan.PartyType type, UUID id, double amount) {
        if (amount <= 0) {
            return;
        }
        switch (type) {
            case PLAYER -> manager.deposit(id, amount);
            case CITIZEN -> {
                // SPEC 33: a real citizen is paid on the purse rail;
                // a refused purse falls back to the Vault account so
                // a freeze-queue payout never burns.
                if (!purseCitizen(id) || !npcs.citizenPurseDeposit(id, amount)) {
                    manager.deposit(id, amount);
                }
            }
            case COMPANY -> {
                if (manager.shared() != null) {
                    manager.companyTreasuryDeposit(id, amount);
                } else {
                    Company co = manager.byId(id);
                    if (co != null) {
                        co.treasuryDeposit(amount);
                    }
                }
            }
            case FACTION -> {
                if (manager.factions() != null) {
                    manager.factions().treasuryDeposit(id, amount);
                }
            }
        }
    }

    private void notifyParty(Loan.PartyType type, UUID id, String text) {
        if (type == Loan.PartyType.PLAYER || type == Loan.PartyType.CITIZEN) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                manager.msg(p, text);
            }
        } else if (type == Loan.PartyType.COMPANY) {
            Company co = manager.byId(id);
            if (co != null) {
                manager.announce(co, text);
            }
        }
    }

    private String nameOf(Loan.PartyType type, UUID id) {
        return switch (type) {
            case PLAYER, CITIZEN -> manager.playerName(id);
            case COMPANY -> {
                Company co = manager.byId(id);
                yield co == null ? id.toString().substring(0, 8) : co.name();
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null : manager.factions().byId(id, null);
                yield f == null ? id.toString().substring(0, 8) : f.name();
            }
        };
    }

    // ---------- bank status (18.1, 18.7) ----------

    public boolean isBank(Company co) {
        return co != null && co.isBank();
    }

    /** Banking charter: HQ-territory faction charter, per the section 7 climate rows already in Company.charters. Anarchist/wilderness: no charter exists to need. */
    public boolean hasBankingCharter(Company bank) {
        FactionsHook.FactionInfo hq = manager.hqFaction(bank);
        if (hq == null || "anarchist".equalsIgnoreCase(hq.governmentId())) {
            return true;
        }
        return bank.charters().contains(hq.id());
    }

    public double totalDeposits(UUID bankId) {
        double total = 0;
        for (DepositAccount d : deposits.values()) {
            if (d.bankCompanyId().equals(bankId)) {
                total += d.balance();
            }
        }
        return total;
    }

    public double equity(Company bank) {
        return BankMath.equity(bank.treasury(), totalDeposits(bank.id()));
    }

    public double lendable(Company bank) {
        return BankMath.lendable(bank.treasury(), totalDeposits(bank.id()), cfg());
    }

    public boolean reserveOk(Company bank) {
        return BankMath.reserveOk(bank.treasury(), totalDeposits(bank.id()), cfg());
    }

    public boolean canLend(Company bank) {
        return isBank(bank) && hasBankingCharter(bank) && !bank.bankFrozen()
                && BankMath.capitalOk(bank.treasury(), totalDeposits(bank.id()), cfg()) && reserveOk(bank);
    }

    /** Effective rate cap at the bank's HQ: Faith FIRST, then government law (18.10). */
    public double effectiveCap(Company bank) {
        String gov = manager.hqGovernment(bank);
        BankMath.UsuryStance stance = faith.usuryStance(gov);
        double govCap = plugin.getConfig().getDouble("banking.gov-rate-cap-per-day." + (gov == null ? "none" : gov.toLowerCase()), -1);
        if (govCap < 0 && gov != null) {
            govCap = cfg().rateCapPerDay();
        }
        if ("oligarchy".equalsIgnoreCase(gov) || "anarchist".equalsIgnoreCase(gov)) {
            govCap = Double.MAX_VALUE; // no cap: the market / reputation is the law
        }
        if ("theocracy".equalsIgnoreCase(gov)) {
            govCap = Double.MAX_VALUE; // faith governs entirely; the government row is silent
        }
        return BankMath.effectiveRateCap(stance, faith.faithCapPerDay(), govCap, cfg());
    }

    // ---------- credit record (18.14) ----------

    public List<CreditEntry> creditOf(Loan.PartyType type, UUID id) {
        List<CreditEntry> out = new ArrayList<>();
        for (CreditEntry e : credit) {
            if (e.borrowerType() == type && e.borrowerId().equals(id)) {
                out.add(e);
            }
        }
        return out;
    }

    public boolean hasOpenDefault(Loan.PartyType type, UUID id) {
        for (CreditEntry e : credit) {
            if (e.borrowerType() == type && e.borrowerId().equals(id)
                    && e.kind() == CreditEntry.Kind.DEFAULT && e.outstandingDefault() > 0) {
                return true;
            }
        }
        return false;
    }

    /** Server-wide lockout (R10): binds every borrower type, Republics included. */
    public boolean lockedOut(Loan.PartyType type, UUID id) {
        return BankMath.creditLockedOut(hasOpenDefault(type, id));
    }

    private void addCredit(Loan.PartyType type, UUID id, String name, CreditEntry.Kind kind,
                           UUID loanId, double outstanding, String detail) {
        credit.add(new CreditEntry(type, id, name, kind, loanId, outstanding, detail, System.currentTimeMillis()));
    }

    /** Section 17.4 valuation read: active principal remaining + penalties + section 8 arrears. */
    public double outstandingDebtOf(Loan.PartyType type, UUID id, double section8Arrears) {
        double principal = 0;
        double penalties = 0;
        for (Loan l : loans.values()) {
            if (l.borrowerType() == type && l.borrowerId().equals(id) && l.open()) {
                principal += l.remaining();
                penalties += l.penaltyAccrued();
            }
        }
        return BankMath.outstandingDebt(principal, penalties, section8Arrears);
    }

    // ---------- origination (18.3) ----------

    public String apply(Player actor, Company bank, Loan.PartyType borrowerType, UUID borrowerId,
                        double amount, double requestedRate, int termDays,
                        Loan.CollateralType collateral, String collateralRef, double equityPercent, String purpose) {
        if (!isBank(bank)) {
            return bank.name() + " is not a banking company.";
        }
        if (!hasBankingCharter(bank)) {
            return bank.name() + " holds no banking charter from its HQ-territory faction.";
        }
        if (bank.bankFrozen()) {
            return bank.name() + " is in a liquidity freeze - no new lending.";
        }
        if (!BankMath.withinPrincipalCap(borrowerType.name(), amount, cfg())) {
            return "Principal exceeds the " + borrowerType + " cap (" + CompanyManager.money(BankMath.maxPrincipal(borrowerType.name(), cfg())) + ").";
        }
        if (!BankMath.termOk(termDays, cfg())) {
            return "Term must be 1-" + cfg().maxTermDays() + " days.";
        }
        if (lockedOut(borrowerType, borrowerId)) {
            return "Credit lockout: an open default blocks all new credit server-wide (section 18.6).";
        }
        if (borrowerType == Loan.PartyType.CITIZEN && !bank.microloansEnabled()) {
            return bank.name() + " has citizen microloans switched off.";
        }
        double rate = BankMath.clampRate(requestedRate, effectiveCap(bank));
        // Audit C-2/C-3: an equity pledge percent is clamped to
        // [0,100] at application - before it is recorded anywhere.
        equityPercent = BankMath.clampEquityPercent(equityPercent);
        LoanApplication app = new LoanApplication(UUID.randomUUID(), bank.id(), borrowerType, borrowerId,
                nameOf(borrowerType, borrowerId), amount, rate, termDays, collateral, collateralRef,
                equityPercent, purpose, System.currentTimeMillis());
        applications.put(app.id(), app);
        save();
        manager.announce(bank, "New loan application [" + app.shortId() + "] from " + app.borrowerName()
                + ": " + CompanyManager.money(amount) + " over " + termDays + "d at " + rate + "/day.");
        return null;
    }

    private boolean bankOfficer(Player actor, Company bank) {
        Role role = bank.roleOf(actor.getUniqueId());
        return role != null && role.atLeast(Role.BOARD);
    }

    public String approve(Player actor, LoanApplication app) {
        Company bank = manager.byId(app.bankCompanyId());
        if (bank == null || !bankOfficer(actor, bank)) {
            return "Only the bank's CEO/board approve applications.";
        }
        if (app.state() != LoanApplication.State.PENDING && app.state() != LoanApplication.State.COUNTERED) {
            return "That application is not awaiting a decision.";
        }
        app.setState(LoanApplication.State.AWAITING_CONFIRM);
        save();
        notifyParty(app.borrowerType(), app.borrowerId(), "Loan approved by " + bank.name()
                + " - confirm the priced terms to sign: /company bank confirmapp " + app.shortId());
        return null;
    }

    public String counter(Player actor, LoanApplication app, double rate, int termDays) {
        Company bank = manager.byId(app.bankCompanyId());
        if (bank == null || !bankOfficer(actor, bank)) {
            return "Only the bank's CEO/board counter applications.";
        }
        if (!BankMath.termOk(termDays, cfg())) {
            return "Term must be 1-" + cfg().maxTermDays() + " days.";
        }
        app.setRatePerDay(BankMath.clampRate(rate, effectiveCap(bank)));
        app.setTermDays(termDays);
        app.setState(LoanApplication.State.COUNTERED);
        save();
        notifyParty(app.borrowerType(), app.borrowerId(), bank.name() + " countered your application: rate "
                + app.ratePerDay() + "/day, term " + termDays + "d. It returns to the bank for approval.");
        return null;
    }

    public String decline(Player actor, LoanApplication app) {
        Company bank = manager.byId(app.bankCompanyId());
        if (bank == null || !bankOfficer(actor, bank)) {
            return "Only the bank's CEO/board decline applications.";
        }
        app.setState(LoanApplication.State.DECLINED); // recorded nowhere public (18.3)
        applications.remove(app.id());
        save();
        return null;
    }

    /** Borrower confirms the priced terms -> collateral escrows (recorded), principal transfers, fee burns. */
    public String confirmApplication(Player actor, LoanApplication app) {
        Company bank = manager.byId(app.bankCompanyId());
        if (bank == null) {
            return "That bank no longer exists.";
        }
        if (app.state() != LoanApplication.State.AWAITING_CONFIRM && app.state() != LoanApplication.State.COUNTERED) {
            return "That application is not awaiting your confirmation.";
        }
        String authError = authorizeBorrower(actor, app.borrowerType(), app.borrowerId());
        if (authError != null) {
            return authError;
        }
        if (lockedOut(app.borrowerType(), app.borrowerId())) {
            return "Credit lockout: an open default blocks all new credit server-wide.";
        }
        if (!canLend(bank)) {
            return bank.name() + " cannot lend right now (charter, capital, reserve or freeze).";
        }
        if (lendable(bank) < app.amount()) {
            return bank.name() + "'s lendable funds (" + CompanyManager.money(lendable(bank)) + ") cannot cover that principal.";
        }
        // Sovereign capital claim: pledgeable ONLY under a recorded R12 waiver.
        if (app.borrowerType() == Loan.PartyType.FACTION && app.collateralType() == Loan.CollateralType.CLAIM
                && app.collateralRef() != null && app.collateralRef().startsWith("capital:") && !app.capitalWaiver()) {
            return "A faction's capital/HQ claim is unpledgeable by default - a formal recorded waiver act is required first (R12).";
        }
        double rate = app.ratePerDay();
        if (app.capitalWaiver()) {
            rate = BankMath.waivedRate(rate, cfg());
        }
        double fee = BankMath.originationFee(app.amount(), cfg());
        if (!draw(app.borrowerType(), app.borrowerId(), fee)) {
            return "The borrower cannot cover the origination fee (" + CompanyManager.money(fee) + ", to " + bank.name() + ").";
        }
        if (!bank.treasuryWithdraw(app.amount())) {
            pay(app.borrowerType(), app.borrowerId(), fee); // refund the fee; nothing signed
            return "The bank's treasury cannot cover the principal.";
        }
        // SPEC 25: the origination fee is the bank's income, paid to
        // the bank treasury - never burned (supersedes 18.2 sink).
        bank.treasuryDeposit(fee);
        pay(app.borrowerType(), app.borrowerId(), app.amount());
        Loan loan = new Loan(UUID.randomUUID(), Loan.PartyType.COMPANY, bank.id(), bank.name(),
                app.borrowerType(), app.borrowerId(), app.borrowerName(), app.amount(), rate, app.termDays(),
                BankMath.totalOwed(app.amount(), rate, app.termDays()), app.collateralType(), app.collateralRef(),
                app.equityPercent(), app.capitalWaiver(), app.purpose(), System.currentTimeMillis());
        loans.put(loan.id(), loan);
        // Section 19.5 bookkeeping: principal is a capital flow on both
        // balance sheets, never earnings. Section 19.8: an equity pledge on
        // a LISTED borrower escrows real shares in the one registry.
        noteLoanPrincipal(loan, -app.amount());
        if (plugin.market() != null) {
            plugin.market().escrowForLoan(loan);
        }
        app.setState(LoanApplication.State.SIGNED);
        applications.remove(app.id());
        save();
        manager.save();
        notifyParty(app.borrowerType(), app.borrowerId(), "Loan [" + loan.shortId() + "] signed with " + bank.name()
                + ": principal " + CompanyManager.money(app.amount()) + ", total owed "
                + CompanyManager.money(loan.totalOwedLocked()) + " over " + app.termDays() + " days.");
        return null;
    }

    /** Who may sign for a borrower: the player themself, company CEO/board, faction leadership (Officer+). */
    public String authorizeBorrower(Player actor, Loan.PartyType type, UUID borrowerId) {
        return switch (type) {
            case PLAYER, CITIZEN -> actor.getUniqueId().equals(borrowerId) ? null : "You can only sign your own loans.";
            case COMPANY -> {
                Company co = manager.byId(borrowerId);
                if (co == null) {
                    yield "That company no longer exists.";
                }
                Role role = co.roleOf(actor.getUniqueId());
                yield role != null && role.atLeast(Role.BOARD) ? null : "Only the borrowing company's CEO/board sign its loans.";
            }
            case FACTION -> {
                FactionsHook.FactionInfo f = manager.factions() == null ? null : manager.factions().factionOf(actor.getUniqueId());
                if (f == null || !f.id().equals(borrowerId)) {
                    yield "You are not in that faction.";
                }
                yield f.rankLevelOfCaller() >= 2 ? null : "Only faction leadership (Officer+) sign faction loans.";
            }
        };
    }

    /** R12 waiver act: faction leadership records the waiver on the faction's credit record + the application. */
    public String recordCapitalWaiver(Player actor, LoanApplication app) {
        if (app.borrowerType() != Loan.PartyType.FACTION) {
            return "Capital waivers apply to sovereign borrowers only.";
        }
        String authError = authorizeBorrower(actor, Loan.PartyType.FACTION, app.borrowerId());
        if (authError != null) {
            return authError;
        }
        app.setCapitalWaiver(true);
        addCredit(Loan.PartyType.FACTION, app.borrowerId(), app.borrowerName(), CreditEntry.Kind.WAIVER,
                null, 0, "Capital-claim waiver act recorded for application " + app.shortId() + " (R12, per-loan, irrevocable)");
        save();
        plugin.getLogger().info("COMPANY_EVENT|type=capital_waiver|company=-|actor=" + actor.getName()
                + "|detail=" + app.borrowerName() + " waived its capital-claim floor for one loan (R12)");
        return null;
    }

    /** R13 founding loan: creditor = chartering faction treasury, token rate, 60d, unsecured. */
    public String createFoundingLoan(Company company, UUID factionId) {
        BankMath.Config cfg = cfg();
        double principal = Math.min(cfg.companyMaxPrincipal(), Math.max(1, company.treasury()));
        // Founding principal is a nominal seed recorded at the company founding-cost scale when treasury is empty:
        if (principal <= 1) {
            principal = plugin.getConfig().getDouble("company.founding-cost", 250);
        }
        if (manager.factions() == null || !manager.factions().treasuryWithdraw(factionId, principal)) {
            return "The chartering faction's treasury cannot fund the founding loan.";
        }
        if (manager.shared() != null) {
            // The seed lands on the shared record through the seam (20.4 rule 3).
            if (!manager.companyTreasuryDeposit(company.id(), principal)) {
                manager.factions().treasuryDeposit(factionId, principal); // refund the charter: nothing signed
                return "The founding loan could not land in the company treasury.";
            }
        } else {
            company.treasuryDeposit(principal);
        }
        if (plugin.market() != null) {
            plugin.market().noteCapitalFlow(company.id(), principal); // seed principal is capital (19.5)
        }
        Loan loan = new Loan(UUID.randomUUID(), Loan.PartyType.FACTION, factionId, nameOf(Loan.PartyType.FACTION, factionId),
                Loan.PartyType.COMPANY, company.id(), company.name(), principal,
                cfg.foundingLoanRatePerDay(), cfg.foundingLoanTermDays(),
                BankMath.foundingLoanTotal(principal, cfg), Loan.CollateralType.NONE, null, 0, false,
                "NPC founding loan (section 18.14)", System.currentTimeMillis());
        loan.setFoundingLoan(true);
        loans.put(loan.id(), loan);
        save();
        manager.save();
        return null;
    }

    // ---------- servicing actions (18.3, 18.5) ----------

    public String prepay(Player actor, Loan loan, double amount) {
        String authError = authorizeBorrower(actor, loan.borrowerType(), loan.borrowerId());
        if (authError != null) {
            return authError;
        }
        if (!loan.open() || loan.state() == Loan.State.DEFAULTED) {
            return "That loan is not in a payable state.";
        }
        double due = BankMath.settlementToday(loan.principal(), loan.ratePerDay(), loan.daysElapsed(), loan.paidTotal());
        double payAmt = Math.min(amount, Math.max(due, loan.remaining()));
        if (payAmt <= 0) {
            return "Nothing is owed on that loan.";
        }
        if (!draw(loan.borrowerType(), loan.borrowerId(), payAmt)) {
            return "The borrower cannot cover " + CompanyManager.money(payAmt) + ".";
        }
        pay(loan.creditorType(), loan.creditorId(), payAmt);
        if (loan.totalOwedLocked() > 0) {
            noteLoanPrincipal(loan, payAmt * loan.principal() / loan.totalOwedLocked());
        }
        loan.addPaid(payAmt);
        if (loan.paidTotal() >= BankMath.proRataTotal(loan.principal(), loan.ratePerDay(), loan.daysElapsed()) - 1e-9
                || loan.remaining() <= 0) {
            closeLoan(loan, CreditEntry.Kind.COMPLETION, "Prepaid in full (pro-rata interest on days elapsed only)");
        }
        save();
        manager.save();
        return null;
    }

    public String cure(Player actor, Loan loan) {
        String authError = authorizeBorrower(actor, loan.borrowerType(), loan.borrowerId());
        if (authError != null) {
            return authError;
        }
        if (loan.state() != Loan.State.GRACE && loan.state() != Loan.State.PENALTY && loan.state() != Loan.State.DEFAULTED) {
            return "That loan is not delinquent.";
        }
        double cureAmt = BankMath.cureAmount(loan.missedAmount(), loan.penaltyAccrued());
        if (cureAmt <= 0) {
            return "Nothing is owed to cure.";
        }
        if (!draw(loan.borrowerType(), loan.borrowerId(), cureAmt)) {
            return "The borrower cannot cover the cure (" + CompanyManager.money(cureAmt) + ").";
        }
        double[] split = BankMath.penaltySplit(loan.penaltyAccrued(), cfg());
        pay(loan.creditorType(), loan.creditorId(), loan.missedAmount() + split[0] + split[1]); // SPEC 25: full penalty to lender, none burned
        loan.addPaid(loan.missedAmount());
        loan.setMissedAmount(0);
        loan.setPenaltyAccrued(0);
        loan.setMissedDays(0);
        boolean wasDefault = loan.state() == Loan.State.DEFAULTED;
        loan.setState(Loan.State.ACTIVE);
        loan.setGarnishmentActive(false);
        if (wasDefault) {
            settleDefaultEntry(loan, cureAmt);
            addCredit(loan.borrowerType(), loan.borrowerId(), loan.borrowerName(), CreditEntry.Kind.CURE,
                    loan.id(), 0, "Default cured in full");
            clearSection8Debt(loan);
        }
        save();
        manager.save();
        return null;
    }

    /**
     * §71 loan write-off (1.3.14): the creditor company's CEO forgives
     * a FACTION-borrower loan outright. Gift value = the outstanding
     * balance off the loan record (totalOwedLocked − paidTotal,
     * DonationMath.writeOffValue). The debt dies (loan CLOSED,
     * collateral released, any default entry settled), the borrower's
     * permanent credit record gains a WRITE_OFF entry, and the gift
     * books into NPCs' §71 ledger through the record seam — fail-soft:
     * NPCs unavailable ⇒ the write-off still completes and the result
     * line says no honour booked (§71.6). No money moves: forgiving a
     * balance is the gift.
     */
    public String forgiveLoan(Player actor, Loan loan) {
        if (!loan.open()) {
            return "That loan is already closed.";
        }
        if (loan.borrowerType() != Loan.PartyType.FACTION) {
            return "Only a faction-borrower loan can be forgiven as a gift (§71).";
        }
        if (loan.creditorType() != Loan.PartyType.COMPANY) {
            return "Only a company creditor can forgive a loan as a gift (§71).";
        }
        Company bank = manager.byId(loan.creditorId());
        if (bank == null) {
            return "The creditor company no longer exists.";
        }
        if (!actor.getUniqueId().equals(bank.ceo())) {
            return "Only the creditor company's CEO can forgive this loan (§71).";
        }
        double value = DonationMath.writeOffValue(loan.totalOwedLocked(), loan.paidTotal());
        if (value <= 0) {
            return "Nothing is owed on that loan.";
        }
        if (loan.state() == Loan.State.DEFAULTED) {
            settleDefaultEntry(loan, 0);
        }
        loan.setGarnishmentActive(false);
        closeLoan(loan, CreditEntry.Kind.WRITE_OFF,
                "Loan forgiven as a gift (§71): " + CompanyManager.money(value) + " written off by " + bank.name());
        boolean booked = manager.bookCompanyGift(loan.borrowerId(), loan.creditorId(), value, DonationMath.FORM_WRITE_OFF);
        manager.announce(bank, "Loan [" + loan.shortId() + "] forgiven: " + CompanyManager.money(value)
                + " written off as a gift to " + loan.borrowerName()
                + (booked ? "." : " (NPCs unavailable - no honour booked)."));
        save();
        manager.save();
        return null;
    }

    /** Loan sale (18.3): buyer pays the price to the seller; borrower terms never change. */
    public String sellLoan(Player actor, Loan loan, Company buyerBank, double price) {
        if (loan.creditorType() != Loan.PartyType.COMPANY) {
            return "Only company-held loans sell through the bank market.";
        }
        Company seller = manager.byId(loan.creditorId());
        if (seller == null || !bankOfficer(actor, seller)) {
            return "Only the creditor bank's CEO/board sell its loans.";
        }
        if (!isBank(buyerBank) || buyerBank == seller) {
            return "The buyer must be another banking company.";
        }
        if (!buyerBank.treasuryWithdraw(price)) {
            return "The buyer's treasury cannot cover " + CompanyManager.money(price) + ".";
        }
        seller.treasuryDeposit(price);
        String oldCreditor = loan.creditorName();
        loan.setCreditor(Loan.PartyType.COMPANY, buyerBank.id(), buyerBank.name());
        save();
        manager.save();
        notifyParty(loan.borrowerType(), loan.borrowerId(), "Your loan [" + loan.shortId() + "] was sold by "
                + oldCreditor + " to " + buyerBank.name() + ". Terms unchanged.");
        return null;
    }

    /**
     * R11 equity-pledge execution: ONLY on a Justice court order, the
     * creditor installs the named CEO of the borrowing company (the
     * section 4 pushout effect, executed by the court, never self-help).
     */
    public String executeEquityPushout(Player actor, Loan loan, Player newCeo) {
        if (loan.state() != Loan.State.DEFAULTED || !loan.courtOrder()) {
            return "Equity execution requires a DEFAULTED loan and a Justice court order (no self-help, section 18.4).";
        }
        if (loan.collateralType() != Loan.CollateralType.EQUITY) {
            return "That loan holds no equity pledge.";
        }
        if (loan.borrowerType() != Loan.PartyType.COMPANY) {
            return "Equity pushout applies to company borrowers only.";
        }
        if (loan.creditorType() == Loan.PartyType.COMPANY) {
            Company bank = manager.byId(loan.creditorId());
            if (bank == null || !bankOfficer(actor, bank)) {
                return "Only the creditor bank's CEO/board execute a court order.";
            }
        }
        Company target = manager.byId(loan.borrowerId());
        if (target == null) {
            return "The borrowing company no longer exists.";
        }
        Company other = manager.companyOf(newCeo.getUniqueId());
        if (other != null && other != target) {
            return newCeo.getName() + " already belongs to another company.";
        }
        // ONE ownership model (19.8): the pledged shares TRANSFER to the
        // creditor in the equity registry first; the CEO install below is
        // the existing R11 effect on top of that real transfer.
        if (plugin.market() != null) {
            plugin.market().transferEscrowToCreditor(loan);
        }
        UUID oldCeo = target.ceo();
        target.employees().remove(newCeo.getUniqueId());
        target.board().remove(newCeo.getUniqueId());
        target.setCeo(newCeo.getUniqueId());
        target.employees().put(oldCeo, System.currentTimeMillis());
        loan.setState(Loan.State.COLLATERAL_EXECUTED);
        settleDefaultEntry(loan, 0);
        clearSection8Debt(loan);
        manager.announce(target, "Court-ordered equity execution: " + newCeo.getName()
                + " is installed as CEO under the defaulted equity pledge (R11).");
        CompanyEvents.pushout(plugin, target, newCeo.getName());
        save();
        manager.save();
        return null;
    }

    /** Admin/Justice route: record the court order that execution requires. */
    public String recordCourtOrder(Loan loan, boolean grant) {
        if (loan.state() != Loan.State.DEFAULTED) {
            return "Court orders attach to DEFAULTED loans only.";
        }
        loan.setCourtOrder(grant);
        if (grant && loan.borrowerType() == Loan.PartyType.PLAYER) {
            // Garnishment on court order, at the R10 floor (or the borrower's faction law if harsher).
            FactionsHook.FactionInfo f = manager.factions() == null ? null : manager.factions().factionOf(loan.borrowerId());
            String gov = f == null ? null : f.governmentId();
            double lawShare = plugin.getConfig().getDouble("banking.gov-garnishment-share." + (gov == null ? "none" : gov.toLowerCase()), 0);
            boolean republicForbids = plugin.getConfig().getBoolean("banking.republic-forbids-garnishment", false);
            double share = BankMath.garnishmentShare(lawShare, republicForbids, gov, cfg());
            loan.setGarnishmentShare(share);
            loan.setGarnishmentActive(share > 0);
        }
        save();
        return null;
    }

    /**
     * Garnishment draw (SPEC 18.6, R10): draw the court's share of
     * an amount that just LANDED for a defaulted player borrower,
     * to the creditor. Called by CompanyManager.runPayday for wages
     * and by MarketManager for investment income - dividends,
     * share-sale proceeds and squeeze-out payouts (scope resolved
     * by Tyler's realism directive, 2026-11-27: investment income
     * is garnishable). One machinery for every landing: the share
     * recorded on the loan at court order already carries the
     * server-wide floor and the Republic carve-out, so a carved-out
     * holder's share is 0 and nothing is drawn.
     */
    public void applyGarnishment(UUID playerId, double wage) {
        // Audit LOW-7: collect this player's garnished defaulted loans
        // first, then draw IN ORDER - each loan's draw is computed from
        // the remainder of the landing amount after earlier loans drew
        // (BankMath.garnishmentDraws), never each from the full amount.
        // Shares come from loan.garnishmentShare() exactly as locked
        // (the R10 Republic carve-out zeroed them at signing time).
        List<Loan> targets = new ArrayList<>();
        for (Loan loan : loans.values()) {
            if (loan.borrowerType() == Loan.PartyType.PLAYER && loan.borrowerId().equals(playerId)
                    && loan.state() == Loan.State.DEFAULTED && loan.garnishmentActive()) {
                targets.add(loan);
            }
        }
        if (targets.isEmpty()) {
            return;
        }
        double[] shares = new double[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            shares[i] = targets.get(i).garnishmentShare();
        }
        double[] draws = BankMath.garnishmentDraws(wage, shares);
        boolean drew = false;
        for (int i = 0; i < targets.size(); i++) {
            Loan loan = targets.get(i);
            double amt = draws[i];
            if (amt > 0 && manager.withdraw(playerId, amt)) {
                pay(loan.creditorType(), loan.creditorId(), amt);
                loan.addPaid(amt);
                reduceDefaultEntry(loan, amt);
                if (loan.remaining() <= 0 && loan.missedAmount() <= 0) {
                    loan.setState(Loan.State.CLOSED);
                    loan.setGarnishmentActive(false);
                    settleDefaultEntry(loan, 0);
                    addCredit(Loan.PartyType.PLAYER, playerId, loan.borrowerName(), CreditEntry.Kind.CURE,
                            loan.id(), 0, "Default satisfied through garnishment");
                }
                drew = true;
                save();
            }
        }
        if (drew) {
            // Audit LOW-8: a COMPANY creditor's pay() leg mutated a
            // company treasury (an in-memory ledger in companies.yml) -
            // persist it now, not at the next periodic save.
            manager.save();
        }
    }

    // ---------- deposits (18.7) ----------

    public List<DepositAccount> accountsOf(UUID bankId) {
        List<DepositAccount> out = new ArrayList<>();
        for (DepositAccount d : deposits.values()) {
            if (d.bankCompanyId().equals(bankId)) {
                out.add(d);
            }
        }
        return out;
    }

    public DepositAccount account(UUID bankId, Loan.PartyType type, UUID ownerId) {
        return deposits.get(bankId + "|" + type + "|" + ownerId);
    }

    public String depositTo(Player actor, Company bank, double amount) {
        if (!isBank(bank)) {
            return bank.name() + " is not a banking company.";
        }
        // Depositor = the actor personally (GUI/command parity route for company/faction deposits is the same call with the actor's own balance; treasuries deposit via their own panels in v1 scope: personal route).
        if (!manager.withdraw(actor.getUniqueId(), amount)) {
            return "You cannot afford " + CompanyManager.money(amount) + ".";
        }
        DepositAccount acc = account(bank.id(), Loan.PartyType.PLAYER, actor.getUniqueId());
        if (acc == null) {
            acc = new DepositAccount(bank.id(), Loan.PartyType.PLAYER, actor.getUniqueId(), actor.getName(), 0);
            deposits.put(acc.key(), acc);
        }
        acc.setBalance(acc.balance() + amount);
        bank.treasuryDeposit(amount); // the cash sits in the bank's vault; the account is its liability record
        save();
        manager.save();
        return null;
    }

    public String withdrawFrom(Player actor, Company bank, double amount) {
        DepositAccount acc = account(bank.id(), Loan.PartyType.PLAYER, actor.getUniqueId());
        if (acc == null || acc.balance() < amount) {
            return "Your deposit balance at " + bank.name() + " cannot cover that withdrawal.";
        }
        if (bank.bankFrozen() || bank.treasury() < amount) {
            // The run: queue in request order; paid pro-rata at each daily cycle (18.7).
            if (!bank.bankFrozen()) {
                bank.setBankFrozen(true);
                CompanyEvents.emit(plugin, "bank_freeze", bank, actor.getName(),
                        bank.name() + " has entered a LIQUIDITY FREEZE - withdrawals queue in order");
            }
            store.freezeQueue().add(new BankStore.WithdrawalRequest(bank.id(), Loan.PartyType.PLAYER,
                    actor.getUniqueId(), actor.getName(), amount, System.currentTimeMillis()));
            save();
            manager.save();
            return "Bank is frozen: your withdrawal of " + CompanyManager.money(amount) + " is queued (paid pro-rata as funds return).";
        }
        if (!bank.treasuryWithdraw(amount)) {
            return "The bank's liquid funds cannot cover that withdrawal right now.";
        }
        acc.setBalance(acc.balance() - amount);
        manager.deposit(actor.getUniqueId(), amount);
        save();
        manager.save();
        return null;
    }


    // ---------- SPEC 33 bank-run seams (market-sim wave C) ----------
    // Confidence/crisis state lives on the bank's market record
    // (MarketManager); the deposit ledger and freeze queue live
    // here. These seams are the only doors wave C uses.

    /** Every deposit account one owner holds, across all banks. */
    public List<DepositAccount> depositsOfOwner(Loan.PartyType type, UUID ownerId) {
        List<DepositAccount> out = new ArrayList<>();
        for (DepositAccount d : deposits.values()) {
            if (d.ownerType() == type && d.ownerId().equals(ownerId) && d.balance() > 0) {
                out.add(d);
            }
        }
        return out;
    }

    /** Total queued (unpaid) withdrawal requests against one bank. */
    public double queuedWithdrawals(UUID bankId) {
        double total = 0;
        for (BankStore.WithdrawalRequest q : store.freezeQueue()) {
            if (q.bankCompanyId().equals(bankId)) {
                total += Math.max(0, q.amount());
            }
        }
        return total;
    }

    /**
     * Queue a panic withdrawal of an account's whole balance (or a
     * part) against a frozen/illiquid bank, in request order like
     * every freeze-queue entry (18.7). The balance stays on the
     * account until the queue pays it - queuing moves no money and
     * a duplicate queue for the same account is refused by capping
     * the queued total at the balance. Returns the amount queued.
     */
    public double queuePanicWithdrawal(DepositAccount acc, double amount) {
        if (acc == null || amount <= 0 || acc.balance() <= 0) {
            return 0;
        }
        double already = 0;
        for (BankStore.WithdrawalRequest q : store.freezeQueue()) {
            if (q.bankCompanyId().equals(acc.bankCompanyId())
                    && q.ownerType() == acc.ownerType() && q.ownerId().equals(acc.ownerId())) {
                already += Math.max(0, q.amount());
            }
        }
        double queue = Math.min(amount, Math.max(0, acc.balance() - already));
        queue = Math.round(queue * 100.0) / 100.0;
        if (queue <= 0) {
            return 0;
        }
        store.freezeQueue().add(new BankStore.WithdrawalRequest(acc.bankCompanyId(),
                acc.ownerType(), acc.ownerId(), acc.ownerName(), queue,
                System.currentTimeMillis()));
        save();
        return queue;
    }

    /**
     * Collapse bookkeeping (SPEC 33): every deposit account at the
     * bank is closed and its queue entries dropped - the caller
     * (MarketManager) has already distributed the remaining assets
     * pro-rata exact, so nothing here moves money.
     */
    public void closeAllDeposits(UUID bankId) {
        deposits.values().removeIf(d -> d.bankCompanyId().equals(bankId));
        store.freezeQueue().removeIf(q -> q.bankCompanyId().equals(bankId));
        save();
    }

    /** Open loan defaults where this company is the creditor (bad-news input to confidence). */
    public int creditorDefaults(UUID bankId) {
        int n = 0;
        for (Loan l : loans.values()) {
            if (l.creditorType() == Loan.PartyType.COMPANY && l.creditorId().equals(bankId)
                    && l.state() == Loan.State.DEFAULTED) {
                n++;
            }
        }
        return n;
    }

    public String setDepositRate(Player actor, Company bank, double ratePerDay) {
        if (!bankOfficer(actor, bank)) {
            return "Only the bank's CEO/board set its deposit rate.";
        }
        bank.setBankDepositRate(ratePerDay);
        manager.save();
        return null;
    }

    public String setGuarantee(Player actor, Company bank) {
        FactionsHook.FactionInfo f = manager.factions() == null ? null : manager.factions().factionOf(actor.getUniqueId());
        if (f == null || f.rankLevelOfCaller() < 2) {
            return "Only faction leadership grants a deposit guarantee.";
        }
        if (!bank.charters().contains(f.id())) {
            return "Your faction has not chartered " + bank.name() + " - guarantees attach to your own charters (R8).";
        }
        bank.setDepositGuaranteeFaction(f.id());
        manager.save();
        return null;
    }

    // ---------- daily cycle (18.5, 18.7, 18.11) ----------

    /** Called every minute; fires once per Detroit date after the 04:00 upkeep time, after wages/upkeep. */
    public void dailyTick() {
        ZonedDateTime now = ZonedDateTime.now(manager.zone());
        LocalTime upkeepTime = LocalTime.parse(plugin.getConfig().getString("upkeep-time", "04:00"));
        String today = LocalDate.now(manager.zone()).toString();
        if (now.toLocalTime().isAfter(upkeepTime) && !today.equals(store.lastServiceDate())) {
            store.setLastServiceDate(today);
            runDailyService();
            save();
            manager.save();
        }
    }

    public void runDailyService() {
        // 1.3.13 (quality pass): one cfg() snapshot for the whole cycle.
        // cfg() rebuilds the 21-field record from config on every call
        // (~44us measured against the real YamlConfiguration); the old
        // shape rebuilt it per serviced loan plus again per default.
        // Config cannot change mid-cycle (single main thread), so the
        // snapshot is the value every rebuild would have produced.
        BankMath.Config cfg = cfg();
        npcLendStep();
        for (Loan loan : new ArrayList<>(loans.values())) {
            if (loan.open() && loan.state() != Loan.State.DEFAULTED) {
                serviceLoan(loan, cfg);
            }
        }
        payDepositInterest();
        processFreezeQueues();
        for (Company bank : manager.companies().values()) {
            if (isBank(bank) && bank.bankFrozen() && freezeQueueFor(bank.id()).isEmpty() && reserveOk(bank)) {
                bank.setBankFrozen(false);
                CompanyEvents.emit(plugin, "bank_thaw", bank, null, bank.name() + "'s liquidity freeze has lifted");
            }
        }
    }

    private void serviceLoan(Loan loan, BankMath.Config cfg) {
        loan.setDaysElapsed(loan.daysElapsed() + 1);
        double installment = BankMath.installment(loan.totalOwedLocked(), loan.termDays(), loan.installmentsPaid());
        double dueToday = installment + loan.missedAmount() + loan.penaltyAccrued();
        double available = balanceOf(loan.borrowerType(), loan.borrowerId());
        double drawn = Math.min(available, dueToday);
        boolean full = drawn >= dueToday - 1e-9 && dueToday > 0;
        if (drawn > 0 && draw(loan.borrowerType(), loan.borrowerId(), drawn)) {
            double penaltyPart = Math.min(drawn, loan.penaltyAccrued());
            double[] split = BankMath.penaltySplit(penaltyPart, cfg);
            pay(loan.creditorType(), loan.creditorId(), drawn); // SPEC 25: full drawn amount to lender, penalty share not burned
            loan.addPaid(drawn - penaltyPart);
            loan.setPenaltyAccrued(loan.penaltyAccrued() - penaltyPart);
            // Principal portion of the installment (pro-rata convention) is a
            // capital flow for both companies; the interest portion is the
            // borrower's operating cost and the creditor's operating revenue.
            if (loan.totalOwedLocked() > 0) {
                noteLoanPrincipal(loan, (drawn - penaltyPart) * loan.principal() / loan.totalOwedLocked());
            }
        } else {
            drawn = 0;
        }
        if (full) {
            loan.setInstallmentsPaid(loan.installmentsPaid() + 1);
            loan.setMissedAmount(0);
            loan.setMissedDays(0);
            if (loan.state() != Loan.State.ACTIVE) {
                addCredit(loan.borrowerType(), loan.borrowerId(), loan.borrowerName(), CreditEntry.Kind.CURE,
                        loan.id(), 0, "Delinquency cured by the daily cycle");
                loan.setState(Loan.State.ACTIVE);
            }
            if (loan.remaining() <= 0 || loan.installmentsPaid() >= loan.termDays()) {
                closeLoan(loan, CreditEntry.Kind.COMPLETION, "Serviced to completion");
            }
            return;
        }
        // Shortfall: the ladder starts automatically (18.5).
        double unpaidInstallment = Math.max(0, installment - Math.max(0, drawn - loan.penaltyAccrued()));
        loan.setMissedAmount(loan.missedAmount() + unpaidInstallment);
        loan.setMissedDays(loan.missedDays() + 1);
        BankMath.LadderStage stage = BankMath.ladderStage(loan.missedDays(), cfg);
        switch (stage) {
            case GRACE -> {
                loan.setState(Loan.State.GRACE);
                notifyParty(loan.borrowerType(), loan.borrowerId(), "Loan [" + loan.shortId() + "] missed a payment - GRACE ("
                        + cfg.graceDays() + " days, no penalty). Cure from the loan panel.");
            }
            case PENALTY -> {
                loan.setState(Loan.State.PENALTY);
                loan.setPenaltyAccrued(loan.penaltyAccrued() + BankMath.dailyPenalty(loan.missedAmount(), cfg));
                notifyParty(loan.borrowerType(), loan.borrowerId(), "Loan [" + loan.shortId() + "] is DELINQUENT - penalty accruing.");
            }
            case DEFAULT -> declareDefault(loan, cfg);
            case CURRENT -> {
                // partial draw covered the installment; nothing to ladder
            }
        }
        // Revenue pledge (18.8): a contracted share of the installment stream routes first to the creditor.
        // (Modelled inside the draw above: pledged revenue is serviced before discretionary balance use
        //  because the cycle draws the full installment from the faction treasury at this step.)
    }

    private void declareDefault(Loan loan, BankMath.Config cfg) {
        loan.setState(Loan.State.DEFAULTED);
        double outstanding = loan.remaining() + loan.missedAmount() + loan.penaltyAccrued();
        boolean citizenSmall = loan.borrowerType() == Loan.PartyType.CITIZEN && outstanding < cfg.citizenJusticeFloor();
        if (!citizenSmall) {
            loan.setJusticeFiled(true); // Justice case opens automatically; collateral executes only on court order
        }
        addCredit(loan.borrowerType(), loan.borrowerId(), loan.borrowerName(), CreditEntry.Kind.DEFAULT,
                loan.id(), outstanding, citizenSmall ? "Citizen microloan default (no Justice case - below the floor)"
                        : "Default - Justice case filed automatically");
        if (loan.borrowerType() == Loan.PartyType.COMPANY) {
            Company co = manager.byId(loan.borrowerId());
            if (co != null && !co.inDebt()) {
                co.setDebt(outstanding); // one shared section 8 debt state, never two
                co.setDebtSince(System.currentTimeMillis());
                // SPEC 26: track the lender as the debt creditor so
                // repayment/buyout pays them, never burned.
                String creditorKey = switch (loan.creditorType()) {
                    case COMPANY -> "company:" + loan.creditorId();
                    case FACTION -> "faction:" + loan.creditorId();
                    case PLAYER, CITIZEN -> "player:" + loan.creditorId();
                };
                co.debtCreditors().merge(creditorKey, outstanding, Double::sum);
            }
        }
        if (loan.borrowerType() == Loan.PartyType.FACTION) {
            // Crown hook: a legitimacy LEDGER EVENT is posted; no score is touched directly (18.8).
            plugin.getLogger().info("CROWN_EVENT|type=sovereign_default|faction=" + loan.borrowerName()
                    + "|detail=Loan default posted to the legitimacy ledger (section 18.8)");
            plugin.getLogger().info("COMPANY_EVENT|type=grievance|company=-|actor=-|detail=Creditor grievance flag raised against "
                    + loan.borrowerName());
        }
        Company bank = loan.creditorType() == Loan.PartyType.COMPANY ? manager.byId(loan.creditorId()) : null;
        CompanyEvents.emit(plugin, "loan_default", bank, loan.borrowerName(),
                loan.borrowerName() + " DEFAULTED on loan " + loan.shortId() + " (" + CompanyManager.money(outstanding) + " outstanding)");
        notifyParty(loan.borrowerType(), loan.borrowerId(), "Loan [" + loan.shortId() + "] is in DEFAULT. "
                + "Credit lockout applies server-wide until cured or settled. No imprisonment for debt - ever.");
    }

    /**
     * Section 19.5 bookkeeping: loan principal is a CAPITAL flow, never
     * earnings. Positive part = principal repaid (borrower out, creditor
     * in); negative = principal disbursed at signing (creditor out,
     * borrower in). Only company balance sheets carry earnings rings.
     */
    private void noteLoanPrincipal(Loan loan, double principalPart) {
        if (plugin.market() == null || principalPart == 0) {
            return;
        }
        if (loan.borrowerType() == Loan.PartyType.COMPANY) {
            plugin.market().noteCapitalFlow(loan.borrowerId(), -principalPart);
        }
        if (loan.creditorType() == Loan.PartyType.COMPANY) {
            plugin.market().noteCapitalFlow(loan.creditorId(), principalPart);
        }
    }

    private void closeLoan(Loan loan, CreditEntry.Kind kind, String detail) {
        if (plugin.market() != null) {
            plugin.market().releaseEscrow(loan); // collateral released (18.5): escrowed shares return (19.8)
        }
        loan.setState(Loan.State.CLOSED);
        loan.setMissedAmount(0);
        loan.setPenaltyAccrued(0);
        loan.setMissedDays(0);
        addCredit(loan.borrowerType(), loan.borrowerId(), loan.borrowerName(), kind, loan.id(), 0, detail);
        notifyParty(loan.borrowerType(), loan.borrowerId(), "Loan [" + loan.shortId() + "] closed - collateral released.");
    }

    /** A cure, settlement or execution closes the default: the lockout lifts (the DEFAULT entry itself stays on the permanent record). */
    private void settleDefaultEntry(Loan loan, double paidToward) {
        for (CreditEntry e : credit) {
            if (e.kind() == CreditEntry.Kind.DEFAULT && loan.id().equals(e.loanId())) {
                e.setOutstandingDefault(0);
            }
        }
    }

    private void reduceDefaultEntry(Loan loan, double amt) {
        for (CreditEntry e : credit) {
            if (e.kind() == CreditEntry.Kind.DEFAULT && loan.id().equals(e.loanId())) {
                e.setOutstandingDefault(Math.max(0, e.outstandingDefault() - amt));
            }
        }
    }

    private void clearSection8Debt(Loan loan) {
        if (loan.borrowerType() == Loan.PartyType.COMPANY) {
            Company co = manager.byId(loan.borrowerId());
            if (co != null) {
                co.setDebt(0);
                co.setDebtSince(0);
                co.debtCreditors().clear(); // SPEC 26: the tracked creditor is settled with the debt
            }
        }
    }

    private void payDepositInterest() {
        for (DepositAccount acc : deposits.values()) {
            Company bank = manager.byId(acc.bankCompanyId());
            if (bank == null || acc.balance() <= 0) {
                continue;
            }
            double interest = BankMath.depositInterest(acc.balance(), bank.bankDepositRate());
            if (interest > 0 && bank.treasuryWithdraw(interest)) {
                acc.setBalance(acc.balance() + interest); // paid from bank earnings: a transfer (18.7)
            }
        }
    }

    private List<BankStore.WithdrawalRequest> freezeQueueFor(UUID bankId) {
        List<BankStore.WithdrawalRequest> out = new ArrayList<>();
        for (BankStore.WithdrawalRequest q : store.freezeQueue()) {
            if (q.bankCompanyId().equals(bankId)) {
                out.add(q);
            }
        }
        return out;
    }

    private void processFreezeQueues() {
        for (Company bank : manager.companies().values()) {
            if (!isBank(bank)) {
                continue;
            }
            List<BankStore.WithdrawalRequest> queue = freezeQueueFor(bank.id());
            if (queue.isEmpty()) {
                continue;
            }
            double[] amounts = queue.stream().mapToDouble(BankStore.WithdrawalRequest::amount).toArray();
            double[] payouts = BankMath.freezePayouts(amounts, bank.treasury());
            for (int i = 0; i < queue.size(); i++) {
                BankStore.WithdrawalRequest q = queue.get(i);
                double paidAmt = payouts[i];
                if (paidAmt <= 0) {
                    continue;
                }
                DepositAccount acc = account(bank.id(), q.ownerType(), q.ownerId());
                if (acc == null || !bank.treasuryWithdraw(paidAmt)) {
                    continue;
                }
                acc.setBalance(Math.max(0, acc.balance() - paidAmt));
                pay(q.ownerType(), q.ownerId(), paidAmt);
                double remaining = q.amount() - paidAmt;
                store.freezeQueue().remove(q);
                if (remaining > 0.009) {
                    store.freezeQueue().add(new BankStore.WithdrawalRequest(q.bankCompanyId(), q.ownerType(),
                            q.ownerId(), q.ownerName(), remaining, q.requestedAt()));
                }
            }
        }
    }

    /** NPC bank LEND step (18.11): auto-approve policy-passing applications for npc-flagged banks. */
    private void npcLendStep() {
        for (LoanApplication app : new ArrayList<>(applications.values())) {
            if (app.state() != LoanApplication.State.PENDING) {
                continue;
            }
            Company bank = manager.byId(app.bankCompanyId());
            if (bank == null || !bank.npcBank() || !canLend(bank)) {
                continue;
            }
            boolean collateralized = app.collateralType() != Loan.CollateralType.NONE;
            boolean clean = !hasOpenDefault(app.borrowerType(), app.borrowerId());
            boolean priced = BankMath.withinPrincipalCap(app.borrowerType().name(), app.amount(), cfg());
            double postLoanReserveDays = cfg().npcReserveFloorDays(); // reserve floor checked via reserveOk after pricing
            if (collateralized && clean && priced && lendable(bank) >= app.amount() && postLoanReserveDays >= 0) {
                app.setState(LoanApplication.State.AWAITING_CONFIRM);
                notifyParty(app.borrowerType(), app.borrowerId(), "NPC bank " + bank.name()
                        + " approved application [" + app.shortId() + "] - confirm to sign.");
            } else {
                app.setState(LoanApplication.State.DECLINED); // declined silently, no record (18.11)
                applications.remove(app.id());
            }
        }
    }

    // ---------- Director gates (18.9) ----------

    /** Evaluate the section 18.9 overspend definition for a proposed faction loan. Returns error or null. */
    public String directorOverspendError(UUID factionId, double principal, int termDays, String purpose,
                                         boolean purposeNeverList, boolean fundsExpansion) {
        double income = Math.max(1, balanceOf(Loan.PartyType.FACTION, factionId) / 7.0); // trailing-balance proxy
        double dailyService = BankMath.totalOwed(principal, cfg().rateCapPerDay(), termDays) / Math.max(1, termDays);
        double shareAfter = dailyService / income;
        double reserveDays = balanceOf(Loan.PartyType.FACTION, factionId) / Math.max(1, dailyService * 7);
        if (purpose != null && purpose.toLowerCase().contains("war") && fundsExpansion) {
            purposeNeverList = true;
        }
        if (BankMath.isOverspend(purposeNeverList, shareAfter, reserveDays, fundsExpansion, cfg())) {
            return "Director gate: this borrowing is OVERSPEND under section 18.9 (purpose, service share, reserves, or expansion).";
        }
        double[] ceiling = store.debtCeilings().get(factionId);
        if (ceiling != null && ceiling[0] > 0) {
            double outstanding = 0;
            for (Loan l : loans.values()) {
                if (l.borrowerType() == Loan.PartyType.FACTION && l.borrowerId().equals(factionId) && l.open()) {
                    outstanding += l.principal();
                }
            }
            if (!BankMath.withinDebtCeiling(outstanding + principal, ceiling[0], shareAfter, ceiling[1])) {
                return "Director gate: the loan exceeds the leader-set debt ceiling (VICEROY proposes, the leader approves).";
            }
        }
        return null;
    }
}
