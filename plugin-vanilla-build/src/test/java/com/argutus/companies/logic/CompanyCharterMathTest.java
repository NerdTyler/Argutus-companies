package com.argutus.companies.logic;

import com.argutus.companies.CompanyManager;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.model.Company;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 28 (1.3.26) company-founded sovereign factions, Companies
 * side: the company-friendly government list, the charter grammar,
 * the confirm quote, the defensive success reading that gates the
 * dissolve-into-faction marking, and the additive record fields.
 * The HQ-jurisdiction dissolution inheritance (Tyler 2026-12-11
 * 15:20) rides companyTownFacts' hqFactionId + the 3-arg notice;
 * the facts shape itself is pinned in CompanyTownMathTest.
 */
class CompanyCharterMathTest {

    @Test
    void defaultGovernmentsAreTheCompanyFriendlyFour() {
        assertEquals(List.of("oligarchy", "technocracy", "republic", "junta"),
                CompanyCharterMath.DEFAULT_GOVERNMENTS);
        for (String gov : CompanyCharterMath.DEFAULT_GOVERNMENTS) {
            assertTrue(CompanyCharterMath.GOVERNMENT_REASONS.containsKey(gov),
                    "every default government carries its climate reasoning: " + gov);
        }
        // The refused rest of the climate table never sneaks in.
        for (String gov : List.of("fascist", "monarchy", "theocracy", "feudal",
                "warband", "collective", "anarchist")) {
            assertFalse(CompanyCharterMath.DEFAULT_GOVERNMENTS.contains(gov), gov);
        }
    }

    @Test
    void configOverrideNormalizesAndEmptyFallsBack() {
        assertEquals(List.of("republic", "oligarchy"),
                CompanyCharterMath.normalizeGovernments(
                        List.of(" Republic ", "oligarchy", "REPUBLIC", "", "  ")));
        assertEquals(CompanyCharterMath.DEFAULT_GOVERNMENTS,
                CompanyCharterMath.normalizeGovernments(null));
        assertEquals(CompanyCharterMath.DEFAULT_GOVERNMENTS,
                CompanyCharterMath.normalizeGovernments(List.of()));
    }

    @Test
    void effectiveListIntersectsWithNpcsAndNeverWidens() {
        // NPCs offers a theocracy too: the local list still refuses it.
        assertEquals(List.of("oligarchy", "republic"),
                CompanyCharterMath.effectiveGovernments(
                        CompanyCharterMath.DEFAULT_GOVERNMENTS,
                        List.of("theocracy", "republic", "oligarchy")));
        // NPCs absent/old (null/empty): local list stands for display.
        assertEquals(CompanyCharterMath.DEFAULT_GOVERNMENTS,
                CompanyCharterMath.effectiveGovernments(
                        CompanyCharterMath.DEFAULT_GOVERNMENTS, null));
        assertEquals(CompanyCharterMath.DEFAULT_GOVERNMENTS,
                CompanyCharterMath.effectiveGovernments(
                        CompanyCharterMath.DEFAULT_GOVERNMENTS, List.of()));
        // Total disagreement: nothing charterable, never a widening.
        assertEquals(List.of(),
                CompanyCharterMath.effectiveGovernments(
                        CompanyCharterMath.DEFAULT_GOVERNMENTS, List.of("theocracy")));
    }

    @Test
    void parseTownGovernmentAndFlags() {
        var p = CompanyCharterMath.parse(new String[]{"Resurection", "oligarchy"});
        assertEquals("Resurection", p.town());
        assertEquals("oligarchy", p.government());
        assertFalse(p.secede());
        assertFalse(p.dissolve());
        assertFalse(p.confirm());

        var q = CompanyCharterMath.parse(new String[]{
                "New", "Resurection", "City", "Republic", "dissolve", "secede"});
        assertEquals("New Resurection City", q.town());
        assertEquals("republic", q.government());
        assertTrue(q.secede());
        assertTrue(q.dissolve());

        var r = CompanyCharterMath.parse(new String[]{
                "Resurection", "junta", "secede", "confirm"});
        assertTrue(r.secede());
        assertTrue(r.confirm());
        assertFalse(r.dissolve());

        // --flags anywhere, for towns that would eat a trailing flag.
        var s = CompanyCharterMath.parse(new String[]{
                "--dissolve", "Secede", "Town", "technocracy"});
        assertEquals("Secede Town", s.town());
        assertTrue(s.dissolve());
        assertFalse(s.secede());
    }

    @Test
    void parseRefusesMalformedShapes() {
        assertNull(CompanyCharterMath.parse(null));
        assertNull(CompanyCharterMath.parse(new String[]{}));
        assertNull(CompanyCharterMath.parse(new String[]{"oligarchy"}));
        assertNull(CompanyCharterMath.parse(new String[]{"Town", "secede", "dissolve"}));
    }

    @Test
    void confirmKeyPinsExactRequest() {
        var a = CompanyCharterMath.parse(new String[]{"Town", "oligarchy", "secede"});
        var b = CompanyCharterMath.parse(new String[]{"town", "oligarchy", "secede"});
        var c = CompanyCharterMath.parse(new String[]{"Town", "oligarchy", "dissolve"});
        var d = CompanyCharterMath.parse(new String[]{"Town", "republic", "secede"});
        assertEquals(a.key(), b.key());
        assertFalse(a.key().equals(c.key()), "arming secede never confirms dissolve");
        assertFalse(a.key().equals(d.key()), "arming one government never confirms another");
        assertEquals("/company charter Town oligarchy secede", a.command());
        // RepeatConfirm window: same key inside, never after expiry.
        var armed = RepeatConfirm.arm(a.key(), 1_000L);
        assertTrue(RepeatConfirm.matches(armed, a.key(), 1_001L));
        assertFalse(RepeatConfirm.matches(armed, c.key(), 1_001L));
        assertFalse(RepeatConfirm.matches(armed, a.key(),
                1_000L + RepeatConfirm.WINDOW_MILLIS));
    }

    @Test
    void confirmQuoteNamesCostSecessionAndDissolveChoice() {
        var plain = CompanyCharterMath.parse(new String[]{"Town", "oligarchy"});
        String quote = String.join("\n",
                CompanyCharterMath.confirmLines("MecCorp", plain, 40_000));
        assertTrue(quote.contains("25,000"), quote);
        assertTrue(quote.contains("endows"), quote);
        assertTrue(quote.contains("No secession"), quote);
        assertTrue(quote.contains("State-linked"), quote);
        assertTrue(quote.contains("40,000"), quote);

        var hard = CompanyCharterMath.parse(
                new String[]{"Town", "junta", "secede", "dissolve"});
        String hardQuote = String.join("\n",
                CompanyCharterMath.confirmLines("MecCorp", hard, 40_000));
        assertTrue(hardQuote.contains("secession cost"), hardQuote);
        assertTrue(hardQuote.contains("Dissolve"), hardQuote);
        assertTrue(hardQuote.contains("untouched"), hardQuote);
        assertEquals(25_000.0, CompanyCharterMath.CHARTER_COST);
    }

    @Test
    void successReadingIsDefensive() {
        assertTrue(CompanyCharterMath.succeeded(
                "Town is now the sovereign capital of the new faction."));
        assertTrue(CompanyCharterMath.succeeded(
                "&aResurection has been chartered as an oligarchy."));
        assertTrue(CompanyCharterMath.succeeded("The faction was founded."));
        // Refusals and ambiguity never read as success: a failure
        // must never dissolve the company.
        assertFalse(CompanyCharterMath.succeeded(null));
        assertFalse(CompanyCharterMath.succeeded(""));
        assertFalse(CompanyCharterMath.succeeded("You cannot charter that town."));
        assertFalse(CompanyCharterMath.succeeded(
                "Insufficient treasury to endow the faction."));
        assertFalse(CompanyCharterMath.succeeded("That town is already sovereign."));
        assertFalse(CompanyCharterMath.succeeded("Only the CEO may do that."));
        assertFalse(CompanyCharterMath.succeeded("Unknown town."));
        assertFalse(CompanyCharterMath.succeeded("Done."));
        // A success marker under a refusal marker still refuses.
        assertFalse(CompanyCharterMath.succeeded(
                "The faction was not founded: the host refused secession."));
    }

    @Test
    void reflectiveSeamsExistWithContractSignatures() throws Exception {
        // The NPCs core engine contract (SPEC 28), bound reflectively
        // by NpcsHook; the Companies-side surface NPCs may read back.
        assertEquals(String.class, NpcsHook.class.getMethod("charterTownFaction",
                UUID.class, String.class, String.class, boolean.class, boolean.class)
                .getReturnType());
        assertEquals(List.class, NpcsHook.class
                .getMethod("charterableGovernments", String.class).getReturnType());
        assertEquals(List.class, CompanyManager.class
                .getMethod("charterGovernments").getReturnType());
        assertEquals(String.class, CompanyManager.class
                .getMethod("hqFactionId", Company.class).getReturnType());
    }

    @Test
    void charterFieldsRoundTripCodecAndOldRecordsLoadClean() {
        Company co = new Company(UUID.randomUUID(), "MecCorp", UUID.randomUUID(), 1L);
        co.setRevision(3);
        co.setWriter("vanilla");
        co.setCharteredFaction("Resurection");
        co.setDissolvedIntoFaction(true);
        Map<String, String> fields = RecordCodec.encodeCompany(co);
        Company back = RecordCodec.decodeCompany(fields);
        assertEquals("Resurection", back.charteredFaction());
        assertTrue(back.dissolvedIntoFaction());
        assertEquals(fields, RecordCodec.encodeCompany(back));

        // Additive: a pre-SPEC-28 record has neither field.
        fields.remove("chartered-faction");
        fields.remove("dissolved-into-faction");
        Company old = RecordCodec.decodeCompany(fields);
        assertNull(old.charteredFaction());
        assertFalse(old.dissolvedIntoFaction());

        // absorbEntityFrom carries the mark across a refresh, so a
        // filed cross-server disband suppresses the town notice on
        // the owner too.
        Company live = new Company(co.id(), "MecCorp", co.ceo(), 1L);
        live.absorbEntityFrom(back);
        assertEquals("Resurection", live.charteredFaction());
        assertTrue(live.dissolvedIntoFaction());
    }
}
