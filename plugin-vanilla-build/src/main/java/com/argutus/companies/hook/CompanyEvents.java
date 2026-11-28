package com.argutus.companies.hook;

import com.argutus.companies.model.Company;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * MC Bridge company-event posts (SPEC section 11). The bridge tails the
 * server log; the plugin emits ONE structured log line per company
 * event and the bridge renders/posts it. Format (pipe-delimited,
 * stable - mirrors ArgutusFactions' FactionEvents):
 *
 *   COMPANY_EVENT|type=<type>|company=<name>|actor=<playerName or ->|detail=<free text, no pipes>
 *
 * Types: founded, dissolved, pushout, strike_start, strike_end,
 * takeover, debt_buyout, nationalized, collectivized, evicted,
 * charter_revoked, requisition, bank_freeze, bank_thaw, loan_default,
 * grievance, capital_waiver. This class is the ONLY emitter - keep
 * the format stable.
 */
public final class CompanyEvents {

    private CompanyEvents() {
    }

    public static void emit(JavaPlugin plugin, String type, Company company, String actorName, String detail) {
        String safeDetail = detail == null ? "" : detail.replace("|", "/").replace("\n", " ");
        plugin.getLogger().info("COMPANY_EVENT|type=" + type
                + "|company=" + (company == null ? "-" : company.name())
                + "|actor=" + (actorName == null ? "-" : actorName)
                + "|detail=" + safeDetail);
    }

    public static void founded(JavaPlugin plugin, Company co, String founderName) {
        emit(plugin, "founded", co, founderName,
                "A new company is incorporated: " + co.name() + " (CEO " + founderName + ")");
    }

    public static void dissolved(JavaPlugin plugin, Company co, String actorName, String how) {
        emit(plugin, "dissolved", co, actorName, co.name() + " has been dissolved (" + how + ")");
    }

    public static void pushout(JavaPlugin plugin, Company co, String newCeoName) {
        emit(plugin, "pushout", co, newCeoName,
                "Board pushout at " + co.name() + ": " + newCeoName + " is the new CEO");
    }

    public static void strikeStart(JavaPlugin plugin, Company co) {
        emit(plugin, "strike_start", co, null, "The workers of " + co.name() + " are ON STRIKE");
    }

    public static void strikeEnd(JavaPlugin plugin, Company co, String how) {
        emit(plugin, "strike_end", co, null, "The strike at " + co.name() + " is over (" + how + ")");
    }

    public static void takeover(JavaPlugin plugin, Company co, String buyerName) {
        emit(plugin, "takeover", co, buyerName, co.name() + " has been taken over by " + buyerName);
    }

    public static void debtBuyout(JavaPlugin plugin, Company co, String buyerName) {
        emit(plugin, "debt_buyout", co, buyerName,
                buyerName + " bought the debt of " + co.name() + " and seized its HQ");
    }

    public static void nationalized(JavaPlugin plugin, Company co, String factionName) {
        emit(plugin, "nationalized", co, null, co.name() + " has been NATIONALIZED by " + factionName);
    }

    public static void collectivized(JavaPlugin plugin, Company co, String factionName) {
        emit(plugin, "collectivized", co, null,
                co.name() + " has been collectivized by the workers of " + factionName);
    }

    public static void evicted(JavaPlugin plugin, Company co, String factionName) {
        emit(plugin, "evicted", co, null,
                co.name() + " has been evicted from the territory of " + factionName);
    }

    public static void charterRevoked(JavaPlugin plugin, Company co, String factionName) {
        emit(plugin, "charter_revoked", co, null,
                factionName + " revoked the charter of " + co.name());
    }

    public static void requisition(JavaPlugin plugin, Company co, String factionName) {
        emit(plugin, "requisition", co, null,
                factionName + " requisitioned company land from " + co.name());
    }
}
