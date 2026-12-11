package com.argutus.companies.logic;

import java.util.List;
import java.util.Set;

/**
 * Industry identity (SPEC section 5). An industry is an ArgutusCore job
 * id; each maps to the Skills bucket its bonus XP lands in (mirroring
 * ArgutusCore's Job -> skillBucket wiring, with DIGGER feeding
 * EXCAVATION and HUNTER feeding COMBAT as in the skills module).
 * Work detection works on material names so this class stays pure.
 */
public final class Industries {

    public record Industry(String jobId, String display, String skillName) {
    }

    public static final List<Industry> ALL = List.of(
            new Industry("miner", "Mining", "MINING"),
            new Industry("woodcutter", "Logging & Forestry", "WOODCUTTING"),
            new Industry("digger", "Excavation", "EXCAVATION"),
            new Industry("farmer", "Farming", "FARMING"),
            new Industry("fisher", "Fishing", "FISHING"),
            new Industry("hunter", "Security & Hunting", "COMBAT"),
            // Banking (SPEC section 18.1): a chartered company industry, not a
            // Core job - it earns no skill XP, so its skill bucket is null and
            // work detection never matches it.
            new Industry("banking", "Banking & Loans", null),
            // Builder (SPEC 28, Tyler 2026-12-11 15:23): construction
            // companies for build competition, NPC-founded included.
            // Like banking it is a company capability, not a Core job:
            // no skill bucket, and building is placement work judged
            // NPCs-side, never a break-block work event here.
            new Industry("builder", "Construction & Building", null));

    private static final Set<String> DIGGER_BLOCKS = Set.of(
            "DIRT", "GRASS_BLOCK", "GRAVEL", "SAND", "RED_SAND", "CLAY",
            "SOUL_SAND", "SOUL_SOIL", "MYCELIUM", "PODZOL", "COARSE_DIRT",
            "ROOTED_DIRT", "MUD", "DRIED_KELP_BLOCK");

    private static final Set<String> FARMER_BLOCKS = Set.of(
            "WHEAT", "CARROTS", "POTATOES", "BEETROOTS", "MELON", "PUMPKIN",
            "SUGAR_CANE", "COCOA", "NETHER_WART", "SWEET_BERRY_BUSH",
            "CAVE_VINES", "BAMBOO", "KELP", "CACTUS");

    private Industries() {
    }

    public static Industry byId(String jobId) {
        if (jobId == null) {
            return null;
        }
        for (Industry i : ALL) {
            if (i.jobId().equalsIgnoreCase(jobId)) {
                return i;
            }
        }
        return null;
    }

    public static boolean valid(String jobId) {
        return byId(jobId) != null;
    }

    /** Whether breaking this block counts as work for the given industry. */
    public static boolean isWorkBlock(String jobId, String materialName) {
        if (jobId == null || materialName == null) {
            return false;
        }
        String m = materialName.toUpperCase();
        return switch (jobId.toLowerCase()) {
            case "miner" -> m.contains("ORE") || m.equals("ANCIENT_DEBRIS");
            case "woodcutter" -> m.endsWith("_LOG") || m.endsWith("_WOOD") || m.endsWith("_STEM")
                    || m.endsWith("_HYPHAE");
            case "digger" -> DIGGER_BLOCKS.contains(m);
            case "farmer" -> FARMER_BLOCKS.contains(m);
            default -> false; // fisher / hunter work is event-based, not block-based
        };
    }
}
