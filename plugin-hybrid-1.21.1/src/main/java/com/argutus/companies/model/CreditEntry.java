package com.argutus.companies.model;

import java.util.UUID;

/**
 * One permanent credit-record entry (SPEC sections 18.6, 18.14).
 * Records are permanent; expungement follows Justice's rule
 * (pardon/amnesty only) and is an admin act, never automatic.
 */
public final class CreditEntry {

    public enum Kind { COMPLETION, CURE, DEFAULT, WAIVER, SETTLEMENT }

    private final Loan.PartyType borrowerType;
    private final UUID borrowerId;
    private final String borrowerName;
    private final Kind kind;
    private final UUID loanId;
    private double outstandingDefault; // uncured defaulted balance (DEFAULT entries only)
    private final String detail;
    private final long at;

    public CreditEntry(Loan.PartyType borrowerType, UUID borrowerId, String borrowerName, Kind kind,
                       UUID loanId, double outstandingDefault, String detail, long at) {
        this.borrowerType = borrowerType;
        this.borrowerId = borrowerId;
        this.borrowerName = borrowerName;
        this.kind = kind;
        this.loanId = loanId;
        this.outstandingDefault = Math.max(0, outstandingDefault);
        this.detail = detail == null ? "" : detail;
        this.at = at;
    }

    public Loan.PartyType borrowerType() { return borrowerType; }
    public UUID borrowerId() { return borrowerId; }
    public String borrowerName() { return borrowerName; }
    public Kind kind() { return kind; }
    public UUID loanId() { return loanId; }
    public double outstandingDefault() { return outstandingDefault; }
    public void setOutstandingDefault(double v) { this.outstandingDefault = Math.max(0, v); }
    public String detail() { return detail; }
    public long at() { return at; }
    public String borrowerKey() { return borrowerType + "|" + borrowerId; }
}
