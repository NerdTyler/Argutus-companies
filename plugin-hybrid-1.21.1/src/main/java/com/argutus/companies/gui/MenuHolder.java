package com.argutus.companies.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

import java.util.UUID;

/**
 * Inventory holder carrying menu state (house pattern, as in
 * ArgutusFactions' PickMenu): which screen, which page, and the
 * subject company / member / contract the screen acts on.
 *
 * Named MenuHolder since 1.3.13 (quality pass): the bare name
 * "Holder" collided with MarketMath.Holder — a share holder, a
 * different concept — and the two met constantly in Menus (a
 * marketHolder(MenuHolder) returns a MarketMath.Holder). One name
 * per concept; the qualified form also follows ArgutusCore's
 * &lt;Feature&gt;Holder convention (JobsHolder, SkillsHolder).
 * Runtime GUI state only — never persisted, so the rename touches
 * no saved data.
 */
public final class MenuHolder implements InventoryHolder {

    public final String screen;
    public int page;
    /** Second list's page on a two-list screen (borrower screen's pending-confirmation row). */
    public int subPage;
    /** Subject company (own company for management screens, target for rival/state screens). */
    public UUID companyId;
    /** The list the screen pages, noted for the footer (1.3.10, audit S1): total entries and page size; -1 = unnoted. */
    public int listTotal = -1;
    public int listPageSize = 45;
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
    /**
     * The screen this one was opened FROM (GUI-flow fix wave 1.3.10,
     * audit S5/S6/S2): a detail screen's Back returns to this exact
     * holder — list page, sub-page and subject intact — instead of a
     * fresh page-0 copy of the parent screen. Set by the navigation
     * that opens the detail; null for screens opened cold (commands,
     * the hub).
     */
    public MenuHolder parent;
    private Inventory inventory;

    public MenuHolder(String screen) {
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
