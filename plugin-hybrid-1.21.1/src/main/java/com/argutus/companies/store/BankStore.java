package com.argutus.companies.store;

import com.argutus.companies.model.CreditEntry;
import com.argutus.companies.model.DepositAccount;
import com.argutus.companies.model.Loan;
import com.argutus.companies.model.LoanApplication;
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
 * YAML persistence for the banking ledger (SPEC section 18.14):
 * banking.yml holds loans, applications, deposit accounts, the
 * credit record, the withdrawal freeze queue and Director debt
 * ceilings. Same house pattern as CompanyStore.
 */
public final class BankStore {

    /** A queued withdrawal waiting on a frozen bank's liquidity (18.7). */
    public record WithdrawalRequest(UUID bankCompanyId, Loan.PartyType ownerType, UUID ownerId,
                                    String ownerName, double amount, long requestedAt) {
    }

    private final File file;
    private final Logger logger;
    private String lastServiceDate = "";
    /** faction id -> "maxOutstanding|maxDailyServiceShare" (VICEROY ceiling, 18.9). */
    private final Map<UUID, double[]> debtCeilings = new HashMap<>();
    private final List<WithdrawalRequest> freezeQueue = new ArrayList<>();

    public BankStore(File dataFolder, Logger logger) {
        this.file = new File(dataFolder, "banking.yml");
        this.logger = logger;
    }

    public String lastServiceDate() { return lastServiceDate; }
    public void setLastServiceDate(String v) { this.lastServiceDate = v == null ? "" : v; }
    public Map<UUID, double[]> debtCeilings() { return debtCeilings; }
    public List<WithdrawalRequest> freezeQueue() { return freezeQueue; }

    public record Loaded(List<Loan> loans, List<LoanApplication> applications,
                         List<DepositAccount> deposits, List<CreditEntry> credit) {
    }

    public Loaded loadAll() {
        List<Loan> loans = new ArrayList<>();
        List<LoanApplication> apps = new ArrayList<>();
        List<DepositAccount> deposits = new ArrayList<>();
        List<CreditEntry> credit = new ArrayList<>();
        if (!file.exists()) {
            return new Loaded(loans, apps, deposits, credit);
        }
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
        lastServiceDate = yml.getString("meta.last-service-date", "");
        ConfigurationSection ceil = yml.getConfigurationSection("ceilings");
        if (ceil != null) {
            for (String k : ceil.getKeys(false)) {
                try {
                    debtCeilings.put(UUID.fromString(k),
                            new double[]{ceil.getDouble(k + ".max-outstanding", 0), ceil.getDouble(k + ".max-service-share", 0)});
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        ConfigurationSection fq = yml.getConfigurationSection("freeze-queue");
        if (fq != null) {
            for (String k : fq.getKeys(false)) {
                ConfigurationSection q = fq.getConfigurationSection(k);
                if (q == null) {
                    continue;
                }
                try {
                    freezeQueue.add(new WithdrawalRequest(UUID.fromString(q.getString("bank", "")),
                            Loan.PartyType.valueOf(q.getString("owner-type", "PLAYER")),
                            UUID.fromString(q.getString("owner-id", "")), q.getString("owner-name", "?"),
                            q.getDouble("amount", 0), q.getLong("at", 0)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        ConfigurationSection ls = yml.getConfigurationSection("loans");
        if (ls != null) {
            for (String key : ls.getKeys(false)) {
                ConfigurationSection c = ls.getConfigurationSection(key);
                if (c == null) {
                    continue;
                }
                try {
                    Loan loan = new Loan(UUID.fromString(key),
                            Loan.PartyType.valueOf(c.getString("creditor-type", "COMPANY")),
                            UUID.fromString(c.getString("creditor-id", "")), c.getString("creditor-name", "?"),
                            Loan.PartyType.valueOf(c.getString("borrower-type", "PLAYER")),
                            UUID.fromString(c.getString("borrower-id", "")), c.getString("borrower-name", "?"),
                            c.getDouble("principal", 0), c.getDouble("rate", 0), c.getInt("term-days", 30),
                            c.getDouble("total-owed", 0),
                            Loan.CollateralType.valueOf(c.getString("collateral-type", "NONE")),
                            c.getString("collateral-ref"), c.getDouble("equity-percent", 0),
                            c.getBoolean("capital-waiver", false), c.getString("purpose", ""),
                            c.getLong("signed-at", 0));
                    loan.setState(Loan.State.valueOf(c.getString("state", "ACTIVE")));
                    loan.setPaidTotal(c.getDouble("paid-total", 0));
                    loan.setInstallmentsPaid(c.getInt("installments-paid", 0));
                    loan.setDaysElapsed(c.getInt("days-elapsed", 0));
                    loan.setMissedDays(c.getInt("missed-days", 0));
                    loan.setMissedAmount(c.getDouble("missed-amount", 0));
                    loan.setPenaltyAccrued(c.getDouble("penalty-accrued", 0));
                    loan.setJusticeFiled(c.getBoolean("justice-filed", false));
                    loan.setCourtOrder(c.getBoolean("court-order", false));
                    loan.setGarnishmentActive(c.getBoolean("garnishment-active", false));
                    loan.setGarnishmentShare(c.getDouble("garnishment-share", 0));
                    loan.setFoundingLoan(c.getBoolean("founding-loan", false));
                    loans.add(loan);
                } catch (IllegalArgumentException e) {
                    logger.warning("Skipping malformed loan entry " + key + ": " + e.getMessage());
                }
            }
        }
        ConfigurationSection as = yml.getConfigurationSection("applications");
        if (as != null) {
            for (String key : as.getKeys(false)) {
                ConfigurationSection c = as.getConfigurationSection(key);
                if (c == null) {
                    continue;
                }
                try {
                    LoanApplication app = new LoanApplication(UUID.fromString(key),
                            UUID.fromString(c.getString("bank", "")),
                            Loan.PartyType.valueOf(c.getString("borrower-type", "PLAYER")),
                            UUID.fromString(c.getString("borrower-id", "")), c.getString("borrower-name", "?"),
                            c.getDouble("amount", 0), c.getDouble("rate", 0), c.getInt("term-days", 30),
                            Loan.CollateralType.valueOf(c.getString("collateral-type", "NONE")),
                            c.getString("collateral-ref"), c.getDouble("equity-percent", 0),
                            c.getString("purpose", ""), c.getLong("created-at", 0));
                    app.setState(LoanApplication.State.valueOf(c.getString("state", "PENDING")));
                    app.setCapitalWaiver(c.getBoolean("capital-waiver", false));
                    apps.add(app);
                } catch (IllegalArgumentException e) {
                    logger.warning("Skipping malformed application entry " + key + ": " + e.getMessage());
                }
            }
        }
        ConfigurationSection ds = yml.getConfigurationSection("deposits");
        if (ds != null) {
            for (String key : ds.getKeys(false)) {
                ConfigurationSection c = ds.getConfigurationSection(key);
                if (c == null) {
                    continue;
                }
                try {
                    deposits.add(new DepositAccount(UUID.fromString(c.getString("bank", "")),
                            Loan.PartyType.valueOf(c.getString("owner-type", "PLAYER")),
                            UUID.fromString(c.getString("owner-id", "")), c.getString("owner-name", "?"),
                            c.getDouble("balance", 0)));
                } catch (IllegalArgumentException e) {
                    logger.warning("Skipping malformed deposit entry " + key + ": " + e.getMessage());
                }
            }
        }
        ConfigurationSection cs = yml.getConfigurationSection("credit");
        if (cs != null) {
            for (String key : cs.getKeys(false)) {
                ConfigurationSection c = cs.getConfigurationSection(key);
                if (c == null) {
                    continue;
                }
                try {
                    credit.add(new CreditEntry(
                            Loan.PartyType.valueOf(c.getString("borrower-type", "PLAYER")),
                            UUID.fromString(c.getString("borrower-id", "")), c.getString("borrower-name", "?"),
                            CreditEntry.Kind.valueOf(c.getString("kind", "COMPLETION")),
                            c.getString("loan") == null ? null : UUID.fromString(c.getString("loan")),
                            c.getDouble("outstanding-default", 0), c.getString("detail", ""),
                            c.getLong("at", 0)));
                } catch (IllegalArgumentException e) {
                    logger.warning("Skipping malformed credit entry " + key + ": " + e.getMessage());
                }
            }
        }
        return new Loaded(loans, apps, deposits, credit);
    }

    public void saveAll(List<Loan> loans, List<LoanApplication> apps,
                        List<DepositAccount> deposits, List<CreditEntry> credit) {
        YamlConfiguration yml = new YamlConfiguration();
        yml.set("meta.last-service-date", lastServiceDate);
        for (Map.Entry<UUID, double[]> e : debtCeilings.entrySet()) {
            yml.set("ceilings." + e.getKey() + ".max-outstanding", e.getValue()[0]);
            yml.set("ceilings." + e.getKey() + ".max-service-share", e.getValue()[1]);
        }
        int qi = 0;
        for (WithdrawalRequest q : freezeQueue) {
            String p = "freeze-queue." + (qi++) + ".";
            yml.set(p + "bank", q.bankCompanyId().toString());
            yml.set(p + "owner-type", q.ownerType().name());
            yml.set(p + "owner-id", q.ownerId().toString());
            yml.set(p + "owner-name", q.ownerName());
            yml.set(p + "amount", q.amount());
            yml.set(p + "at", q.requestedAt());
        }
        for (Loan loan : loans) {
            String p = "loans." + loan.id() + ".";
            yml.set(p + "creditor-type", loan.creditorType().name());
            yml.set(p + "creditor-id", loan.creditorId().toString());
            yml.set(p + "creditor-name", loan.creditorName());
            yml.set(p + "borrower-type", loan.borrowerType().name());
            yml.set(p + "borrower-id", loan.borrowerId().toString());
            yml.set(p + "borrower-name", loan.borrowerName());
            yml.set(p + "principal", loan.principal());
            yml.set(p + "rate", loan.ratePerDay());
            yml.set(p + "term-days", loan.termDays());
            yml.set(p + "total-owed", loan.totalOwedLocked());
            yml.set(p + "collateral-type", loan.collateralType().name());
            yml.set(p + "collateral-ref", loan.collateralRef());
            yml.set(p + "equity-percent", loan.equityPercent());
            yml.set(p + "capital-waiver", loan.capitalWaiver());
            yml.set(p + "purpose", loan.purpose());
            yml.set(p + "signed-at", loan.signedAt());
            yml.set(p + "state", loan.state().name());
            yml.set(p + "paid-total", loan.paidTotal());
            yml.set(p + "installments-paid", loan.installmentsPaid());
            yml.set(p + "days-elapsed", loan.daysElapsed());
            yml.set(p + "missed-days", loan.missedDays());
            yml.set(p + "missed-amount", loan.missedAmount());
            yml.set(p + "penalty-accrued", loan.penaltyAccrued());
            yml.set(p + "justice-filed", loan.justiceFiled());
            yml.set(p + "court-order", loan.courtOrder());
            yml.set(p + "garnishment-active", loan.garnishmentActive());
            yml.set(p + "garnishment-share", loan.garnishmentShare());
            yml.set(p + "founding-loan", loan.foundingLoan());
        }
        for (LoanApplication app : apps) {
            if (app.state() == LoanApplication.State.DECLINED || app.state() == LoanApplication.State.SIGNED
                    || app.state() == LoanApplication.State.EXPIRED) {
                continue; // terminal applications are not persisted (declines live nowhere public, 18.3)
            }
            String p = "applications." + app.id() + ".";
            yml.set(p + "bank", app.bankCompanyId().toString());
            yml.set(p + "borrower-type", app.borrowerType().name());
            yml.set(p + "borrower-id", app.borrowerId().toString());
            yml.set(p + "borrower-name", app.borrowerName());
            yml.set(p + "amount", app.amount());
            yml.set(p + "rate", app.ratePerDay());
            yml.set(p + "term-days", app.termDays());
            yml.set(p + "collateral-type", app.collateralType().name());
            yml.set(p + "collateral-ref", app.collateralRef());
            yml.set(p + "equity-percent", app.equityPercent());
            yml.set(p + "capital-waiver", app.capitalWaiver());
            yml.set(p + "purpose", app.purpose());
            yml.set(p + "created-at", app.createdAt());
            yml.set(p + "state", app.state().name());
        }
        int di = 0;
        for (DepositAccount d : deposits) {
            String p = "deposits." + (di++) + ".";
            yml.set(p + "bank", d.bankCompanyId().toString());
            yml.set(p + "owner-type", d.ownerType().name());
            yml.set(p + "owner-id", d.ownerId().toString());
            yml.set(p + "owner-name", d.ownerName());
            yml.set(p + "balance", d.balance());
        }
        int ci = 0;
        for (CreditEntry e : credit) {
            String p = "credit." + (ci++) + ".";
            yml.set(p + "borrower-type", e.borrowerType().name());
            yml.set(p + "borrower-id", e.borrowerId().toString());
            yml.set(p + "borrower-name", e.borrowerName());
            yml.set(p + "kind", e.kind().name());
            yml.set(p + "loan", e.loanId() == null ? null : e.loanId().toString());
            yml.set(p + "outstanding-default", e.outstandingDefault());
            yml.set(p + "detail", e.detail());
            yml.set(p + "at", e.at());
        }
        try {
            saveAtomic(file, yml);
        } catch (IOException e) {
            logger.severe("Failed to save banking.yml: " + e.getMessage());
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
