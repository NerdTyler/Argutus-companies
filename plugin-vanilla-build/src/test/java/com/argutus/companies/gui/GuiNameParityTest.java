package com.argutus.companies.gui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC 20.13 pin 18 (S5, pre-migration tail): both legs render
 * company names through CompanyManager.displayNameOf and resolve
 * typed names through CompanyManager.nameMatches, so collision
 * tags and ambiguity refusals cannot diverge between legs. The
 * GUI leg previously used neither helper (first-match byName,
 * raw name renders) - these pins hold the wiring in place.
 */
class GuiNameParityTest {

    private static String source(String rel) throws IOException {
        return Files.readString(Path.of("src/main/java/com/argutus/companies", rel));
    }

    @Test
    void guiResolvesTypedNamesThroughNameMatches() throws IOException {
        String menus = source("gui/Menus.java");
        assertTrue(menus.contains("nameMatches("), "Menus does not resolve through nameMatches");
        // All three typed-name prompts (loan sale buyer, credit
        // lookup, deposit/withdraw bank pick) route via the helper.
        int routes = menus.split("typedCompanyMatches\\(player,", -1).length - 1;
        assertTrue(routes >= 3, "expected >= 3 typedCompanyMatches call sites, found " + routes);
        // No first-match company resolution survives on the GUI leg
        // (the Factions hook's own byName is a different receiver).
        assertFalse(menus.contains("manager().byName("),
                "Menus still resolves a company name by first-match byName");
    }

    @Test
    void guiRendersCompanyNamesThroughDisplayNameOf() throws IOException {
        String menus = source("gui/Menus.java");
        assertTrue(menus.contains("displayNameOf("), "Menus does not render through displayNameOf");
        assertFalse(menus.contains("co.name()"), "a raw co.name() render survives in Menus");
        assertFalse(menus.contains("target.name()"), "a raw target.name() render survives in Menus");
    }

    @Test
    void textLegUsesTheSameHelperPair() throws IOException {
        String command = source("command/CompanyCommand.java");
        assertTrue(command.contains("nameMatches("), "text leg does not resolve through nameMatches");
        assertTrue(command.contains("displayNameOf("), "text leg does not render through displayNameOf");
        // The bank credit verb - the GUI lookup's twin - resolves
        // its company leg through nameMatches too, not byName.
        assertFalse(command.contains("manager().byName("),
                "CompanyCommand still resolves a company name by first-match byName");
    }
}
