package com.argutus.companies.model;

import org.bukkit.Material;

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
    /**
     * §71 gift-flag (1.3.14): declared at ACCEPTANCE by the performing
     * company's CEO on a faction-posted contract (irrevocable — there
     * is deliberately no unset path). On completion the escrow refunds
     * to the poster's treasury instead of paying the company, and the
     * waived payout books as a gift through the NPCs record seam.
     */
    private boolean giftDeclared;
    /**
     * Origin/destination stamp (1.3.4): the posting town's display name
     * and the designated delivery chest, in the NPCs TownStore location
     * format "world;x;y;z". Stamped at post time by the NPCs/Director
     * rail via {@link #stampDelivery} (reflective seam, same pattern as
     * the other setters the NPCs hook drives); null on contracts posted
     * through Companies' own flows, which have no town store. Listings
     * surface both fields so a hauler can plan the run before accepting,
     * and the delivery point is what the deposit-only chest guard keys
     * on. Never parsed for game logic beyond block matching.
     */
    private String originTown;
    private String deliveryPoint;

    /**
     * The delivery-item guard (1.3.15): true only when the id resolves
     * to a real Bukkit material via {@link Material#matchMaterial}.
     * The live defect: a Director-materials contract posted with item
     * "WOOL" — no such material exists in MC 26.3 (only WHITE_WOOL and
     * the other concrete colours) — was undeliverable, and the hauler
     * only found out at delivery time. Null/blank never deliver.
     */
    public static boolean deliverableItem(String item) {
        return item != null && !item.isBlank() && Material.matchMaterial(item) != null;
    }

    /** The one refusal wording for an undeliverable item id, naming the id. */
    public static String unknownItemMessage(String item) {
        return "Unknown item '" + item + "' - not a real material"
                + " (use a concrete material name, e.g. WHITE_WOOL).";
    }

    public Contract(UUID id, PosterType posterType, UUID posterId, String posterName, String posterGov,
                    Kind kind, String item, int amount, String description, double reward,
                    boolean openToIndividuals, long createdAt, long expiresAt) {
        // 1.3.15 guard rail, at the ONE chokepoint every creation path
        // funnels through: CompanyManager.postContract (player command
        // + GUI wizard), the NPCs Director/shortfall hook (which builds
        // this model reflectively and inserts it into the manager's
        // contract map, bypassing postContract entirely), and the
        // store's load path. A DELIVERY contract whose item cannot
        // resolve can never be delivered, so it is refused HERE, at
        // construction: postContract pre-checks and returns the refusal
        // as a normal error before any escrow moves; the reflective
        // hook's newInstance fails (its caller logs the failure and
        // gets null, so its escrow-refund path runs); the store load
        // catches IllegalArgumentException per record and skips only
        // the bad record, with a log line naming the item. SERVICE
        // contracts carry no item and are untouched.
        if (kind == Kind.DELIVERY && !deliverableItem(item)) {
            throw new IllegalArgumentException(unknownItemMessage(item)
                    + " Delivery contract not created.");
        }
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
    public boolean giftDeclared() { return giftDeclared; }
    public void setGiftDeclared(boolean v) { this.giftDeclared = v; }
    public String originTown() { return originTown; }
    public void setOriginTown(String v) { this.originTown = v; }
    public String deliveryPoint() { return deliveryPoint; }
    public void setDeliveryPoint(String v) { this.deliveryPoint = v; }

    /** NPCs hook seam (1.3.4): stamp origin town + delivery chest at post time. */
    public void stampDelivery(String originTown, String deliveryPoint) {
        this.originTown = originTown;
        this.deliveryPoint = deliveryPoint;
    }

    /**
     * The listing's origin segment, shared by the GUI lore and the text
     * board so the two surfaces cannot drift: "Capital · Argutus" when
     * the town stamp exists, else the poster's name alone.
     */
    public String originLine() {
        return originTown != null ? originTown + " · " + posterName : posterName;
    }

    /**
     * The listing's destination segment: "Capital chest · world 123, 64,
     * -45" when a delivery point is stamped, else null (unstamped
     * contracts name no chest; delivery runs through the command/GUI
     * flow as before).
     */
    public String deliveryLine() {
        String[] p = pointParts();
        if (p == null) {
            return null;
        }
        String place = originTown != null ? originTown : posterName;
        return place + " chest · " + p[0] + " " + p[1] + ", " + p[2] + ", " + p[3];
    }

    /** The stamped point as {world, x, y, z} strings, or null when absent/malformed. */
    public String[] pointParts() {
        if (deliveryPoint == null) {
            return null;
        }
        String[] p = deliveryPoint.split(";");
        if (p.length != 4) {
            return null;
        }
        try {
            Integer.parseInt(p[1]);
            Integer.parseInt(p[2]);
            Integer.parseInt(p[3]);
        } catch (NumberFormatException e) {
            return null;
        }
        return p;
    }
}
