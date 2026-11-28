package com.argutus.companies.model;

import com.argutus.companies.logic.BankMath;

import java.util.UUID;

/**
 * An unsigned loan application (SPEC section 18.3). Declines and
 * counters are recorded nowhere public; only SIGNED loans touch the
 * credit record.
 */
public final class LoanApplication {

    public enum State { PENDING, COUNTERED, AWAITING_CONFIRM, DECLINED, SIGNED, EXPIRED }

    private final UUID id;
    private final UUID bankCompanyId;
    private final Loan.PartyType borrowerType;
    private final UUID borrowerId;
    private final String borrowerName;
    private double amount;
    private double ratePerDay;
    private int termDays;
    private final Loan.CollateralType collateralType;
    private final String collateralRef;
    private final double equityPercent;
    private boolean capitalWaiver;
    private final String purpose;
    private final long createdAt;
    private State state = State.PENDING;

    public LoanApplication(UUID id, UUID bankCompanyId, Loan.PartyType borrowerType, UUID borrowerId,
                           String borrowerName, double amount, double ratePerDay, int termDays,
                           Loan.CollateralType collateralType, String collateralRef, double equityPercent,
                           String purpose, long createdAt) {
        this.id = id;
        this.bankCompanyId = bankCompanyId;
        this.borrowerType = borrowerType;
        this.borrowerId = borrowerId;
        this.borrowerName = borrowerName;
        this.amount = amount;
        this.ratePerDay = ratePerDay;
        this.termDays = termDays;
        this.collateralType = collateralType == null ? Loan.CollateralType.NONE : collateralType;
        this.collateralRef = collateralRef;
        this.equityPercent = BankMath.clampEquityPercent(equityPercent);
        this.purpose = purpose == null ? "" : purpose;
        this.createdAt = createdAt;
    }

    public UUID id() { return id; }
    public String shortId() { return id.toString().substring(0, 8); }
    public UUID bankCompanyId() { return bankCompanyId; }
    public Loan.PartyType borrowerType() { return borrowerType; }
    public UUID borrowerId() { return borrowerId; }
    public String borrowerName() { return borrowerName; }
    public double amount() { return amount; }
    public void setAmount(double v) { this.amount = v; }
    public double ratePerDay() { return ratePerDay; }
    public void setRatePerDay(double v) { this.ratePerDay = v; }
    public int termDays() { return termDays; }
    public void setTermDays(int v) { this.termDays = v; }
    public Loan.CollateralType collateralType() { return collateralType; }
    public String collateralRef() { return collateralRef; }
    public double equityPercent() { return equityPercent; }
    public boolean capitalWaiver() { return capitalWaiver; }
    public void setCapitalWaiver(boolean v) { this.capitalWaiver = v; }
    public String purpose() { return purpose; }
    public long createdAt() { return createdAt; }
    public State state() { return state; }
    public void setState(State s) { this.state = s; }
}
