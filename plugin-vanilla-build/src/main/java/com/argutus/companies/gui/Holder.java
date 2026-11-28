package com.argutus.companies.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.UUID;

/**
 * Inventory holder carrying menu state (house pattern, as in
 * ArgutusFactions' PickMenu): which screen, which page, and the
 * subject company / member / contract the screen acts on.
 */
public final class Holder implements InventoryHolder {

    public final String screen;
    public int page;
    /** Subject company (own company for management screens, target for rival/state screens). */
    public UUID companyId;
    /** Member being managed (member detail screen). */
    public UUID memberId;
    /** Contract being viewed (contract detail screen). */
    public UUID contractId;
    /** Loan / loan application being viewed (bank screens, SPEC section 18). */
    public UUID loanId;
    public UUID appId;
    /** Bank company a borrower screen acts on (may differ from the subject company). */
    public UUID bankId;
    /** Why a picker is open: "state", "spy", "appointee", "candidate", "browse". */
    public String purpose;
    private Inventory inventory;

    public Holder(String screen) {
        this.screen = screen;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
