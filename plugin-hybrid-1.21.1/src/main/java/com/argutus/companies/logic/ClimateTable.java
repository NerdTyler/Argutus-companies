package com.argutus.companies.logic;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The government climate table (SPEC section 7): what a faction's
 * government means for companies in its borders. Pure data + lookups;
 * every value is config-overridable under climate.<govId>.<key>, with
 * the SPEC defaults baked in here.
 */
public final class ClimateTable {

    public record Climate(
            boolean charterRequired,
            double taxRate,
            double upkeepSubsidy,
            double contractRate,
            int firstWindowMin,
            double tributePerClaim,
            double claimCostFactor,
            double faithPremium,
            double crewAmp,
            boolean seizuresAllowed) {

        public static Climate wilderness() {
            return new Climate(false, 0, 0, 1.0, 0, 0, 1.0, 0, 1.0, false);
        }
    }

    private final Map<String, Climate> byGov = new LinkedHashMap<>();

    public ClimateTable(FileConfiguration config) {
        // SPEC defaults.
        put("fascist",     new Climate(true,  0.10, 0.5,  0.8,  30, 0, 1.0, 0,    1.0, true));
        put("monarchy",    new Climate(true,  0.05, 0,    1.0,  15, 0, 1.0, 0,    1.0, true));
        put("junta",       new Climate(false, 0.05, 0,    1.25, 0,  0, 1.0, 0,    1.0, true));
        put("theocracy",   new Climate(false, 0.05, 0,    1.0,  0,  0, 1.0, 0.10, 1.0, true));
        put("feudal",      new Climate(false, 0.05, 0.25, 1.0,  0,  0, 0.5, 0,    1.0, true));
        put("warband",     new Climate(false, 0,    0,    1.0,  0,  1, 1.0, 0,    1.0, true));
        put("technocracy", new Climate(false, 0.05, 0,    1.0,  0,  0, 1.0, 0,    1.0, true));
        put("republic",    new Climate(false, 0.05, 0,    1.0,  0,  0, 1.0, 0,    1.0, false));
        put("collective",  new Climate(false, 0.05, 0,    1.0,  0,  0, 1.0, 0,    1.5, true));
        put("oligarchy",   new Climate(false, 0.01, 0,    1.0,  0,  0, 1.0, 0,    1.0, true));
        put("anarchist",   new Climate(false, 0,    0,    1.0,  0,  0, 1.0, 0,    1.0, false));

        if (config != null && config.isConfigurationSection("climate")) {
            for (String gov : config.getConfigurationSection("climate").getKeys(false)) {
                Climate base = byGov.getOrDefault(gov.toLowerCase(), Climate.wilderness());
                String p = "climate." + gov + ".";
                put(gov, new Climate(
                        config.getBoolean(p + "charter-required", base.charterRequired()),
                        config.getDouble(p + "tax-rate", base.taxRate()),
                        config.getDouble(p + "upkeep-subsidy", base.upkeepSubsidy()),
                        config.getDouble(p + "contract-rate", base.contractRate()),
                        config.getInt(p + "first-window-min", base.firstWindowMin()),
                        config.getDouble(p + "tribute-per-claim", base.tributePerClaim()),
                        config.getDouble(p + "claim-cost-factor", base.claimCostFactor()),
                        config.getDouble(p + "faith-premium", base.faithPremium()),
                        config.getDouble(p + "crew-amp", base.crewAmp()),
                        config.getBoolean(p + "seizures-allowed", base.seizuresAllowed())));
            }
        }
    }

    private void put(String gov, Climate c) {
        byGov.put(gov.toLowerCase(), c);
    }

    /** Climate for a government id; wilderness (no state) when null/unknown. */
    public Climate of(String governmentId) {
        if (governmentId == null) {
            return Climate.wilderness();
        }
        return byGov.getOrDefault(governmentId.toLowerCase(), Climate.wilderness());
    }

    public Map<String, Climate> all() {
        return byGov;
    }
}
