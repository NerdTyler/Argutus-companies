package com.argutus.companies.model;

import java.util.UUID;

/**
 * One contract-board posting (SPEC section 6). Escrow is held by the
 * plugin: the reward leaves the poster's wallet/treasury at post time
 * and is paid out (or refunded) by CompanyManager.
 */
public final class Contract {

    public enum PosterType { PLAYER, COMPANY, FACTION }
    public enum Kind { DELIVERY, SERVICE }
    public enum State { OPEN, ACCEPTED, COMPLETED, EXPIRED, CANCELLED }

    private final UUID id;
    private final PosterType posterType;
    private final UUID posterId;      // player uuid / company id / faction id
    private final String posterName;  // display snapshot
    private final String posterGov;   // government id when posterType == FACTION, else null
    private final Kind kind;
    private final String item;        // material name for DELIVERY, else null
    private final int amount;         // quota for DELIVERY
    private int delivered;
    private final String description;
    private final double reward;
    private State state;
    private UUID acceptorCompany;     // company id, or null
    private UUID acceptorPlayer;      // player uuid (individual accept), or null
    private final boolean openToIndividuals;
    private final long createdAt;
    private final long expiresAt;
    private long acceptedAt;
    /** SERVICE contracts: acceptor says the work is done, poster must confirm. */
    private boolean completionRequested;

    public Contract(UUID id, PosterType posterType, UUID posterId, String posterName, String posterGov,
                    Kind kind, String item, int amount, String description, double reward,
                    boolean openToIndividuals, long createdAt, long expiresAt) {
        this.id = id;
        this.posterType = posterType;
        this.posterId = posterId;
        this.posterName = posterName;
        this.posterGov = posterGov;
        this.kind = kind;
        this.item = item;
        this.amount = amount;
        this.description = description;
        this.reward = reward;
        this.openToIndividuals = openToIndividuals;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.state = State.OPEN;
    }

    public UUID id() { return id; }
    public PosterType posterType() { return posterType; }
    public UUID posterId() { return posterId; }
    public String posterName() { return posterName; }
    public String posterGov() { return posterGov; }
    public boolean stateContract() { return posterType == PosterType.FACTION; }
    public Kind kind() { return kind; }
    public String item() { return item; }
    public int amount() { return amount; }
    public int delivered() { return delivered; }
    public void setDelivered(int v) { this.delivered = v; }
    public String description() { return description; }
    public double reward() { return reward; }
    public State state() { return state; }
    public void setState(State s) { this.state = s; }
    public UUID acceptorCompany() { return acceptorCompany; }
    public void setAcceptorCompany(UUID c) { this.acceptorCompany = c; }
    public UUID acceptorPlayer() { return acceptorPlayer; }
    public void setAcceptorPlayer(UUID p) { this.acceptorPlayer = p; }
    public boolean openToIndividuals() { return openToIndividuals; }
    public long createdAt() { return createdAt; }
    public long expiresAt() { return expiresAt; }
    public long acceptedAt() { return acceptedAt; }
    public void setAcceptedAt(long v) { this.acceptedAt = v; }
    public boolean completionRequested() { return completionRequested; }
    public void setCompletionRequested(boolean v) { this.completionRequested = v; }
}
