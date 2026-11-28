package com.argutus.companies.model;

import com.argutus.companies.logic.BankMath;

import java.util.UUID;

/**
 * One signed loan (SPEC section 18.3) - the single debt instrument the
 * whole stack reads (section 18.14). Origination was a TRANSFER of
 * existing money; this record never represents minted currency.
 */
public final class Loan {

    public enum PartyType { PLAYER, COMPANY, FACTION, CITIZEN }
    public enum CollateralType { NONE, CLAIM, ITEM, EQUITY, REVENUE }
    public enum State { ACTIVE, GRACE, PENALTY, DEFAULTED, CLOSED, COLLATERAL_EXECUTED }

    private final UUID id;
    private PartyType creditorType;
    private UUID creditorId;
    private String creditorName;
    private final PartyType borrowerType;
    private final UUID borrowerId;
    private final String borrowerName;
    private final double principal;
    private final double ratePerDay;
    private final int termDays;
    private final double totalOwedLocked;
    private final CollateralType collateralType;
    private final String collateralRef;   // claim key / item note / revenue stream name
    private final double equityPercent;   // EQUITY collateral only
    private final boolean capitalWaiver;  // R12: sovereign capital claim pledged by recorded waiver
    private final String purpose;
    private final long signedAt;
    private State state = State.ACTIVE;
    private double paidTotal;
    private int installmentsPaid;
    private int daysElapsed;
    private int missedDays;
    private double missedAmount;
    private double penaltyAccrued;
    private boolean justiceFiled;
    private boolean courtOrder;           // Justice execution order (18.4: banks never self-help)
    private boolean garnishmentActive;
    private double garnishmentShare;
    private boolean foundingLoan;

    public Loan(UUID id, PartyType creditorType, UUID creditorId, String creditorName,
                PartyType borrowerType, UUID borrowerId, String borrowerName,
                double principal, double ratePerDay, int termDays, double totalOwedLocked,
                CollateralType collateralType, String collateralRef, double equityPercent,
                boolean capitalWaiver, String purpose, long signedAt) {
        this.id = id;
        this.creditorType = creditorType;
        this.creditorId = creditorId;
        this.creditorName = creditorName;
        this.borrowerType = borrowerType;
        this.borrowerId = borrowerId;
        this.borrowerName = borrowerName;
        this.principal = principal;
        this.ratePerDay = ratePerDay;
        this.termDays = termDays;
        this.totalOwedLocked = totalOwedLocked;
        this.collateralType = collateralType == null ? CollateralType.NONE : collateralType;
        this.collateralRef = collateralRef;
        // Audit C-3: the pledge percent is clamped to [0,100] wherever
        // it is recorded - including legacy records loaded from disk.
        this.equityPercent = BankMath.clampEquityPercent(equityPercent);
        this.capitalWaiver = capitalWaiver;
        this.purpose = purpose == null ? "" : purpose;
        this.signedAt = signedAt;
    }

    public UUID id() { return id; }
    public String shortId() { return id.toString().substring(0, 8); }
    public PartyType creditorType() { return creditorType; }
    public UUID creditorId() { return creditorId; }
    public String creditorName() { return creditorName; }
    /** Loan sale (18.3): the creditor steps change, the terms never do. */
    public void setCreditor(PartyType type, UUID id, String name) {
        this.creditorType = type; this.creditorId = id; this.creditorName = name;
    }
    public PartyType borrowerType() { return borrowerType; }
    public UUID borrowerId() { return borrowerId; }
    public String borrowerName() { return borrowerName; }
    public double principal() { return principal; }
    public double ratePerDay() { return ratePerDay; }
    public int termDays() { return termDays; }
    public double totalOwedLocked() { return totalOwedLocked; }
    public CollateralType collateralType() { return collateralType; }
    public String collateralRef() { return collateralRef; }
    public double equityPercent() { return equityPercent; }
    public boolean capitalWaiver() { return capitalWaiver; }
    public String purpose() { return purpose; }
    public long signedAt() { return signedAt; }
    public State state() { return state; }
    public void setState(State s) { this.state = s; }
    public boolean open() { return state != State.CLOSED && state != State.COLLATERAL_EXECUTED; }
    public double paidTotal() { return paidTotal; }
    public void setPaidTotal(double v) { this.paidTotal = v; }
    public void addPaid(double v) { this.paidTotal += v; }
    public int installmentsPaid() { return installmentsPaid; }
    public void setInstallmentsPaid(int v) { this.installmentsPaid = v; }
    public int daysElapsed() { return daysElapsed; }
    public void setDaysElapsed(int v) { this.daysElapsed = v; }
    public int missedDays() { return missedDays; }
    public void setMissedDays(int v) { this.missedDays = v; }
    public double missedAmount() { return missedAmount; }
    public void setMissedAmount(double v) { this.missedAmount = Math.max(0, v); }
    public double penaltyAccrued() { return penaltyAccrued; }
    public void setPenaltyAccrued(double v) { this.penaltyAccrued = Math.max(0, v); }
    public boolean justiceFiled() { return justiceFiled; }
    public void setJusticeFiled(boolean v) { this.justiceFiled = v; }
    public boolean courtOrder() { return courtOrder; }
    public void setCourtOrder(boolean v) { this.courtOrder = v; }
    public boolean garnishmentActive() { return garnishmentActive; }
    public void setGarnishmentActive(boolean v) { this.garnishmentActive = v; }
    public double garnishmentShare() { return garnishmentShare; }
    public void setGarnishmentShare(double v) { this.garnishmentShare = v; }
    public boolean foundingLoan() { return foundingLoan; }
    public void setFoundingLoan(boolean v) { this.foundingLoan = v; }

    /** Remaining scheduled balance under the locked total (before penalties). */
    public double remaining() { return Math.max(0, totalOwedLocked - paidTotal); }
}
