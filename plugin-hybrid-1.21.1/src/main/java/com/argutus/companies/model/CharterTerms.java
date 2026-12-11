package com.argutus.companies.model;

import java.util.UUID;

/**
 * SPEC 30 (1.3.28) charter-history terms for ONE (company, faction)
 * charter: the rent contract behind Company.charters(). Additive -
 * a pre-SPEC-30 record has a charter with no terms, and the manager
 * migrates it with rent due one period out (no retroactive rent).
 * Pure state; rules live in CompanyManager + CharterHistoryMath.
 */
public final class CharterTerms {

    /** ACTIVE = in good standing; DUE = renewal negotiation open;
     *  VIOLATION = rent arrears / failed farm remit, privileges suspended. */
    public enum State { ACTIVE, DUE, VIOLATION }

    private final UUID factionId;
    private String governmentId;
    private double rentAmount;
    private long grantedAt;
    private long rentDueAt;
    private long renewalDueAt;
    private State state = State.ACTIVE;
    private boolean monopolyScope;
    private int violations;
    private double arrears;

    // Renewal demand (generated at renewal-due; cleared on accept/relocate).
    private double demandRentMultiplier = 1.0;
    private double demandFee;
    private boolean demandMonopolyScope;
    private String demandConditions;
    private long demandGeneratedAt;
    private boolean counterUsed;

    // Tax farm (share 0 = no farm contract on this charter).
    private double farmSharePercent;
    private String farmTerritory;
    private long farmExpiresAt;
    private boolean farmSuspended;
    private double farmCollected;
    private double farmRemitted;
    private double farmKept;
    private double farmQueuedRemit;

    public CharterTerms(UUID factionId, String governmentId, double rentAmount,
                        long grantedAt, long rentDueAt, long renewalDueAt) {
        this.factionId = factionId;
        this.governmentId = governmentId;
        this.rentAmount = Math.max(0, rentAmount);
        this.grantedAt = grantedAt;
        this.rentDueAt = rentDueAt;
        this.renewalDueAt = renewalDueAt;
    }

    public CharterTerms copy() {
        CharterTerms t = new CharterTerms(factionId, governmentId, rentAmount,
                grantedAt, rentDueAt, renewalDueAt);
        t.state = state;
        t.monopolyScope = monopolyScope;
        t.violations = violations;
        t.arrears = arrears;
        t.demandRentMultiplier = demandRentMultiplier;
        t.demandFee = demandFee;
        t.demandMonopolyScope = demandMonopolyScope;
        t.demandConditions = demandConditions;
        t.demandGeneratedAt = demandGeneratedAt;
        t.counterUsed = counterUsed;
        t.farmSharePercent = farmSharePercent;
        t.farmTerritory = farmTerritory;
        t.farmExpiresAt = farmExpiresAt;
        t.farmSuspended = farmSuspended;
        t.farmCollected = farmCollected;
        t.farmRemitted = farmRemitted;
        t.farmKept = farmKept;
        t.farmQueuedRemit = farmQueuedRemit;
        return t;
    }

    public UUID factionId() { return factionId; }
    public String governmentId() { return governmentId; }
    public void setGovernmentId(String v) { this.governmentId = v; }
    public double rentAmount() { return rentAmount; }
    public void setRentAmount(double v) { this.rentAmount = Math.max(0, v); }
    public long grantedAt() { return grantedAt; }
    public void setGrantedAt(long v) { this.grantedAt = v; }
    public long rentDueAt() { return rentDueAt; }
    public void setRentDueAt(long v) { this.rentDueAt = v; }
    public long renewalDueAt() { return renewalDueAt; }
    public void setRenewalDueAt(long v) { this.renewalDueAt = v; }
    public State state() { return state; }
    public void setState(State v) { this.state = v == null ? State.ACTIVE : v; }
    public boolean monopolyScope() { return monopolyScope; }
    public void setMonopolyScope(boolean v) { this.monopolyScope = v; }
    public int violations() { return violations; }
    public void setViolations(int v) { this.violations = Math.max(0, v); }
    public double arrears() { return arrears; }
    public void setArrears(double v) { this.arrears = Math.max(0, v); }

    public double demandRentMultiplier() { return demandRentMultiplier; }
    public void setDemandRentMultiplier(double v) { this.demandRentMultiplier = v; }
    public double demandFee() { return demandFee; }
    public void setDemandFee(double v) { this.demandFee = Math.max(0, v); }
    public boolean demandMonopolyScope() { return demandMonopolyScope; }
    public void setDemandMonopolyScope(boolean v) { this.demandMonopolyScope = v; }
    public String demandConditions() { return demandConditions; }
    public void setDemandConditions(String v) { this.demandConditions = v; }
    public long demandGeneratedAt() { return demandGeneratedAt; }
    public void setDemandGeneratedAt(long v) { this.demandGeneratedAt = v; }
    public boolean counterUsed() { return counterUsed; }
    public void setCounterUsed(boolean v) { this.counterUsed = v; }
    public boolean demandOpen() { return demandGeneratedAt > 0; }
    public void clearDemand() {
        demandRentMultiplier = 1.0;
        demandFee = 0;
        demandMonopolyScope = false;
        demandConditions = null;
        demandGeneratedAt = 0;
        counterUsed = false;
    }

    public double farmSharePercent() { return farmSharePercent; }
    public void setFarmSharePercent(double v) { this.farmSharePercent = Math.max(0, v); }
    public String farmTerritory() { return farmTerritory; }
    public void setFarmTerritory(String v) { this.farmTerritory = v; }
    public long farmExpiresAt() { return farmExpiresAt; }
    public void setFarmExpiresAt(long v) { this.farmExpiresAt = v; }
    public boolean farmSuspended() { return farmSuspended; }
    public void setFarmSuspended(boolean v) { this.farmSuspended = v; }
    public double farmCollected() { return farmCollected; }
    public void setFarmCollected(double v) { this.farmCollected = Math.max(0, v); }
    public double farmRemitted() { return farmRemitted; }
    public void setFarmRemitted(double v) { this.farmRemitted = Math.max(0, v); }
    public double farmKept() { return farmKept; }
    public void setFarmKept(double v) { this.farmKept = Math.max(0, v); }
    public double farmQueuedRemit() { return farmQueuedRemit; }
    public void setFarmQueuedRemit(double v) { this.farmQueuedRemit = Math.max(0, v); }

    /** A farm contract exists and has not expired (suspension judged separately). */
    public boolean farmContracted(long now) {
        return farmSharePercent > 0 && farmExpiresAt > now;
    }

    /** Farm actively splitting taxes right now. */
    public boolean farmActive(long now) {
        return farmContracted(now) && !farmSuspended && state != State.VIOLATION;
    }

    public void clearFarm() {
        farmSharePercent = 0;
        farmTerritory = null;
        farmExpiresAt = 0;
        farmSuspended = false;
        // farmQueuedRemit survives: queued money is still owed to the
        // sovereign and retries until it lands (never burned).
    }
}
