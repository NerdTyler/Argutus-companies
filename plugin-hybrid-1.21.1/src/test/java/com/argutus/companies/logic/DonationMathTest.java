package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * §71 Companies-side seam pins (1.3.14): write-off valuation,
 * waiver-at-acceptance gating, and the state-levy gate that
 * refuses every non-§71 use.
 */
class DonationMathTest {

    // ---------- write-off valuation: owed − paid, exactly ----------

    @Test
    void writeOffValueIsOwedMinusPaid() {
        assertEquals(750.0, DonationMath.writeOffValue(1000, 250), 1e-9);
        assertEquals(100.55, DonationMath.writeOffValue(100.55, 0), 1e-9);
        assertEquals(0.01, DonationMath.writeOffValue(500.01, 500), 1e-9);
    }

    @Test
    void writeOffValueNeverNegative() {
        assertEquals(0.0, DonationMath.writeOffValue(1000, 1000), 1e-9);
        assertEquals(0.0, DonationMath.writeOffValue(1000, 1250), 1e-9);
    }

    @Test
    void writeOffSurfaceNeedsFactionBorrowerCompanyCreditorOpenLoan() {
        assertTrue(DonationMath.writeOffSurface("FACTION", "COMPANY", true));
        assertFalse(DonationMath.writeOffSurface("PLAYER", "COMPANY", true));
        assertFalse(DonationMath.writeOffSurface("COMPANY", "COMPANY", true));
        assertFalse(DonationMath.writeOffSurface("FACTION", "FACTION", true));
        assertFalse(DonationMath.writeOffSurface("FACTION", "COMPANY", false));
    }

    // ---------- waiver: at acceptance, faction-posted, company CEO only ----------

    @Test
    void giftDeclarationOnlyFactionPostedCompanyCeo() {
        assertTrue(DonationMath.giftDeclarationAllowed("FACTION", true, true));
        assertFalse(DonationMath.giftDeclarationAllowed("PLAYER", true, true));
        assertFalse(DonationMath.giftDeclarationAllowed("COMPANY", true, true));
        assertFalse(DonationMath.giftDeclarationAllowed("FACTION", false, true));  // individual acceptor
        assertFalse(DonationMath.giftDeclarationAllowed("FACTION", true, false));  // board, not CEO
        assertFalse(DonationMath.giftDeclarationAllowed(null, true, true));
    }

    // ---------- state-levy: ONLY Collective sweep + Technocracy auto-debit ----------

    @Test
    void levyGovernmentGateHonoursOnlyTheTwo71Rows() {
        assertTrue(DonationMath.levyGovernmentAllowed("collective"));
        assertTrue(DonationMath.levyGovernmentAllowed("technocracy"));
        assertTrue(DonationMath.levyGovernmentAllowed("Collective"));
        assertTrue(DonationMath.levyGovernmentAllowed("TECHNOCRACY"));
    }

    @Test
    void levyGovernmentGateRefusesIssuedNeverTakenRows() {
        // Fascist/Junta assessments are ISSUED by NPCs, never taken —
        // the seam must refuse them (no general debit backdoor).
        assertFalse(DonationMath.levyGovernmentAllowed("fascist"));
        assertFalse(DonationMath.levyGovernmentAllowed("junta"));
    }

    @Test
    void levyGovernmentGateRefusesEveryOtherGovernment() {
        for (String gov : new String[]{"monarchy", "theocracy", "republic", "oligarchy",
                "feudal", "warband", "anarchist", "", "none"}) {
            assertFalse(DonationMath.levyGovernmentAllowed(gov), gov);
        }
        assertFalse(DonationMath.levyGovernmentAllowed(null));
    }

    @Test
    void levyAmountMustBePositiveAndCovered() {
        assertTrue(DonationMath.levyAllowed("collective", 1000, 750));
        assertTrue(DonationMath.levyAllowed("technocracy", 1000, 1000));
        assertFalse(DonationMath.levyAllowed("collective", 1000, 0));
        assertFalse(DonationMath.levyAllowed("collective", 1000, -5));
        assertFalse(DonationMath.levyAllowed("collective", 1000, 1000.01));
        assertFalse(DonationMath.levyAllowed("fascist", 1000, 100));
    }

    // ---------- audit-fix SMALL-2 / SMALL-3 (1.3.14) ----------

    @Test
    void giftDeclaredMarkerMatchesTheGuiWording() {
        assertEquals("GIFT-DECLARED", DonationMath.GIFT_DECLARED_MARKER);
    }

    @Test
    void deliveryPaidOutLineAppliesOnlyToNonGiftCompletions() {
        // A gift completion pays nothing — its waiver announce is
        // the whole story; a normal delivery keeps the paid-out line.
        assertFalse(DonationMath.deliveryPaidOutApplies(true));
        assertTrue(DonationMath.deliveryPaidOutApplies(false));
    }

    @Test
    void formStringsAreTheBookedVocabulary() {
        assertEquals("WRITE_OFF", DonationMath.FORM_WRITE_OFF);
        assertEquals("WAIVER", DonationMath.FORM_WAIVER);
        assertEquals("COIN", DonationMath.FORM_COIN);
    }
}
