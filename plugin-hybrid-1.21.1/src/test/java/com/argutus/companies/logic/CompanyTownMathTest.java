package com.argutus.companies.logic;

import com.argutus.companies.CompanyManager;
import com.argutus.companies.hook.NpcsHook;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 27 (1.3.25) company towns, Companies side: the facts
 * contract shape, the npcCeo heuristic, and the reflective seam
 * signatures NPCs binds (companyTownFacts / companyDissolved /
 * companyTownCommand). The town record itself is NPCs-side.
 */
class CompanyTownMathTest {

    @Test
    void factsShapeIsExactlyTheContract() {
        UUID ceo = UUID.randomUUID();
        UUID f1 = UUID.randomUUID();
        UUID f2 = UUID.randomUUID();
        Map<String, Object> facts = CompanyTownMath.facts(
                "Acme", ceo, 1234.5, f1.toString(),
                Set.of(f2, f1), Set.of(f2),
                Set.of("world:3:-2", "world:1:0"), false);
        assertEquals(Set.of("name", "ceo", "treasury", "hqFactionId",
                "tenancyGrants", "charters", "claims", "npcCeo"), facts.keySet());
        assertEquals("Acme", facts.get("name"));
        assertEquals(ceo.toString(), facts.get("ceo"));
        assertEquals(1234.5, facts.get("treasury"));
        assertEquals(f1.toString(), facts.get("hqFactionId"));
        // Lists are sorted strings, whatever order the sets held.
        List<String> grants = List.of(f1.toString(), f2.toString());
        grants = grants.stream().sorted().toList();
        assertEquals(grants, facts.get("tenancyGrants"));
        assertEquals(List.of(f2.toString()), facts.get("charters"));
        assertEquals(List.of("world:1:0", "world:3:-2"), facts.get("claims"));
        assertEquals(Boolean.FALSE, facts.get("npcCeo"));
    }

    @Test
    void factsNullsBecomeEmptyNeverNullValues() {
        Map<String, Object> facts = CompanyTownMath.facts(
                null, null, 0, null, null, null, null, true);
        assertEquals("", facts.get("name"));
        assertEquals("", facts.get("ceo"));
        assertEquals(0.0, facts.get("treasury"));
        assertEquals("", facts.get("hqFactionId")); // HQ in the wilderness (SPEC 28)
        assertEquals(List.of(), facts.get("tenancyGrants"));
        assertEquals(List.of(), facts.get("charters"));
        assertEquals(List.of(), facts.get("claims"));
        assertEquals(Boolean.TRUE, facts.get("npcCeo"));
        facts.values().forEach(v -> assertNotNull(v));
    }

    @Test
    void npcCeoHeuristic() {
        // Player CEO who has played: never NPC-led on these signals.
        assertFalse(CompanyTownMath.npcCeo(false, true, false));
        // NPC-director bank flag: NPC-led even if the seat uuid played.
        assertTrue(CompanyTownMath.npcCeo(true, true, false));
        // CEO is a known NPC citizen.
        assertTrue(CompanyTownMath.npcCeo(false, true, true));
        // CEO uuid never played (state-chartered / Director seat).
        assertTrue(CompanyTownMath.npcCeo(false, false, false));
        assertTrue(CompanyTownMath.npcCeo(true, false, true));
    }

    @Test
    void subcommandsMatchTheContract() {
        assertEquals(List.of("found", "list", "info", "policy", "treasury",
                "rename", "transfer", "dissolve"), CompanyTownMath.SUBCOMMANDS);
        assertTrue(CompanyTownMath.usage().contains("/company town"));
        assertFalse(CompanyTownMath.ABSENT_REFUSAL.isBlank());
        assertFalse(CompanyTownMath.DISABLED_REFUSAL.isBlank());
    }

    @Test
    void reflectiveSeamsExistWithContractSignatures() throws Exception {
        // NPCs binds CompanyManager.companyTownFacts(UUID) -> Map.
        var facts = CompanyManager.class.getMethod("companyTownFacts", UUID.class);
        assertEquals(Map.class, facts.getReturnType());
        // Dissolution notice + command forward live on the hook.
        // SPEC 28: the notice carries the HQ jurisdiction faction id
        // ("" = HQ in the wilderness) so NPCs transfers the town to
        // the faction owning the HQ location on disband.
        assertEquals(boolean.class, NpcsHook.class
                .getMethod("companyDissolved", UUID.class, String.class, String.class)
                .getReturnType());
        assertEquals(List.class, NpcsHook.class
                .getMethod("companyTownCommand", UUID.class, String[].class).getReturnType());
    }
}
