package com.argutus.companies.logic;

import org.bukkit.configuration.file.FileConfiguration;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The config-backed HQ law matrix (SPEC section 21): HqLawMath's SPEC
 * defaults, tunable per government and relation under
 * hq-law.<govId>.state|member|foreign. Built exactly like ClimateTable
 * - a null config (tests, early boot) reads as the SPEC defaults.
 */
public final class HqLawTable {

    private final Map<String, Map<HqLawMath.Relation, HqLawMath.Requirement>> matrix =
            HqLawMath.defaultMatrix();

    public HqLawTable(FileConfiguration config) {
        if (config != null && config.isConfigurationSection("hq-law")) {
            for (String gov : config.getConfigurationSection("hq-law").getKeys(false)) {
                String g = gov.toLowerCase(Locale.ROOT);
                Map<HqLawMath.Relation, HqLawMath.Requirement> row =
                        matrix.computeIfAbsent(g, k -> new LinkedHashMap<>());
                for (HqLawMath.Relation rel : HqLawMath.Relation.values()) {
                    HqLawMath.Requirement req = HqLawMath.parse(
                            config.getString("hq-law." + g + "." + rel.name().toLowerCase(Locale.ROOT)));
                    if (req != null) row.put(rel, req);
                }
            }
        }
    }

    /** The instrument an HQ designation needs; NONE for wilderness / unknown governments. */
    public HqLawMath.Requirement requirement(String governmentId, HqLawMath.Relation relation) {
        return HqLawMath.requirement(matrix, governmentId, relation);
    }

    /** Judge one designation under the configured matrix. */
    public HqLawMath.Verdict verdict(String governmentId, HqLawMath.Relation relation,
                                     boolean hasCharter, boolean hasTenancy) {
        return HqLawMath.verdict(matrix, governmentId, relation, hasCharter, hasTenancy);
    }

    public Map<String, Map<HqLawMath.Relation, HqLawMath.Requirement>> matrix() {
        return matrix;
    }
}
