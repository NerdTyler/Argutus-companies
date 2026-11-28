package com.argutus.companies.model;

import java.util.UUID;

/**
 * A deposit account at a bank (SPEC section 18.7). Deposits are
 * LIABILITIES of the bank, not escrow - the depositor is told so on
 * the deposit screen. No deposit insurance exists by default (R8);
 * a chartering faction may opt in as a charter guarantee.
 */
public final class DepositAccount {

    private final UUID bankCompanyId;
    private final Loan.PartyType ownerType;
    private final UUID ownerId;
    private final String ownerName;
    private double balance;

    public DepositAccount(UUID bankCompanyId, Loan.PartyType ownerType, UUID ownerId, String ownerName, double balance) {
        this.bankCompanyId = bankCompanyId;
        this.ownerType = ownerType;
        this.ownerId = ownerId;
        this.ownerName = ownerName;
        this.balance = Math.max(0, balance);
    }

    public UUID bankCompanyId() { return bankCompanyId; }
    public Loan.PartyType ownerType() { return ownerType; }
    public UUID ownerId() { return ownerId; }
    public String ownerName() { return ownerName; }
    public double balance() { return balance; }
    public void setBalance(double v) { this.balance = Math.max(0, v); }
    public String key() { return bankCompanyId + "|" + ownerType + "|" + ownerId; }
}
