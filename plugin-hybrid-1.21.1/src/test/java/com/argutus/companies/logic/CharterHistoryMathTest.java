package com.argutus.companies.logic;

import com.argutus.companies.model.CharterTerms;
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
 * SPEC 30 (1.3.28) charter history: mandatory rent by government,
 * renewal demand/counter math, tax-farm split exactness, token
 * flavours, and the additive persistence shape (old records load
 * clean, terms round-trip).
 */
class CharterHistoryMathTest {

    @Test
    void rentDefaultsByGovernment() {
        assertEquals(1000, CharterHistoryMath.defaultRent("fascist"));
        assertEquals(750, CharterHistoryMath.defaultRent("monarchy"));
        for (String gov : List.of("junta", "theocracy", "feudal", "technocracy", "collective")) {
            assertEquals(500, CharterHistoryMath.defaultRent(gov), gov);
        }
        assertEquals(400, CharterHistoryMath.defaultRent("republic"));
        assertEquals(250, CharterHistoryMath.defaultRent("warband"));
        assertEquals(100, CharterHistoryMath.defaultRent("oligarchy")); // legacy only
        assertEquals(0, CharterHistoryMath.defaultRent("anarchist"));
        assertEquals(0, CharterHistoryMath.defaultRent(null));
        assertEquals(0, CharterHistoryMath.defaultRent("wilderness"));
    }

    @Test
    void charterlessAndRentOnlyGovernments() {
        assertTrue(CharterHistoryMath.charterless("oligarchy"));
        assertTrue(CharterHistoryMath.charterless("anarchist"));
        assertFalse(CharterHistoryMath.charterless("republic"));
        assertFalse(CharterHistoryMath.charterless("fascist"));
        assertTrue(CharterHistoryMath.rentOnlyRenewal("republic"));
        assertTrue(CharterHistoryMath.rentOnlyRenewal("oligarchy"));
        assertTrue(CharterHistoryMath.rentOnlyRenewal("anarchist"));
        assertFalse(CharterHistoryMath.rentOnlyRenewal("monarchy"));
        assertTrue(CharterHistoryMath.irrevocable("republic"));
        assertFalse(CharterHistoryMath.irrevocable("fascist"));
    }

    @Test
    void demandIsDeterministicAndBounded() {
        var fascist = CharterHistoryMath.demand("fascist", 1000);
        assertEquals(1.25, fascist.rentMultiplier(), 0.001);
        assertEquals(500, fascist.fee(), 0.001);
        assertTrue(fascist.monopolyScope());
        assertEquals(1250, CharterHistoryMath.renewedRent(1000, fascist.rentMultiplier()), 0.001);

        var republic = CharterHistoryMath.demand("republic", 400);
        assertEquals(1.0, republic.rentMultiplier(), 0.001);
        assertEquals(0, republic.fee(), 0.001);
        assertFalse(republic.monopolyScope());

        var unknown = CharterHistoryMath.demand("martian", 500);
        assertTrue(unknown.rentMultiplier() >= 1.0 && unknown.rentMultiplier() <= 1.5);
        assertEquals(CharterHistoryMath.demand("junta", 500),
                CharterHistoryMath.demand("junta", 500));
    }

    @Test
    void counterHalvesConcessionsAndFeeIsSmall() {
        var demand = CharterHistoryMath.demand("fascist", 1000);
        var softened = CharterHistoryMath.countered(demand);
        assertEquals(1.13, softened.rentMultiplier(), 0.001); // 1 + 0.25/2, cent-rounded
        assertEquals(250, softened.fee(), 0.001);
        assertFalse(softened.monopolyScope());
        assertEquals(50, CharterHistoryMath.counterFee(1000), 0.001);
        assertEquals(10, CharterHistoryMath.counterFee(100), 0.001); // floor
    }

    @Test
    void standingAndCounterChanceBounded() {
        int rich = CharterHistoryMath.standing(100_000, 500, 20, 0);
        int poor = CharterHistoryMath.standing(0, 1000, 1, 3);
        assertTrue(rich > poor);
        assertTrue(rich <= 100 && poor >= 0);
        for (String gov : List.of("fascist", "monarchy", "junta", "theocracy",
                "feudal", "technocracy", "collective", "warband")) {
            int chance = CharterHistoryMath.counterChancePercent(gov, 100, 0);
            assertTrue(chance >= 10 && chance <= 75, gov + " " + chance);
            int floored = CharterHistoryMath.counterChancePercent(gov, 0, 99);
            assertEquals(10, floored, gov);
        }
        // Technocracy bargains; fascists barely do.
        assertTrue(CharterHistoryMath.counterChancePercent("technocracy", 50, 0)
                > CharterHistoryMath.counterChancePercent("fascist", 50, 0));
        assertTrue(CharterHistoryMath.counterSucceeds(0, 10));
        assertFalse(CharterHistoryMath.counterSucceeds(10, 10));
        assertFalse(CharterHistoryMath.counterSucceeds(99, 75));
    }

    @Test
    void farmSplitExactToTheCent() {
        var split = CharterHistoryMath.farmSplit(100, 20);
        assertEquals(20, split.kept(), 0.001);
        assertEquals(80, split.remit(), 0.001);
        var odd = CharterHistoryMath.farmSplit(33.33, 20);
        assertEquals(33.33, odd.kept() + odd.remit(), 0.001);
        var tiny = CharterHistoryMath.farmSplit(0.01, 40);
        assertEquals(0.01, tiny.kept() + tiny.remit(), 0.001);
        // Share above the contracted bounds is impossible by construction.
        assertEquals(40, CharterHistoryMath.clampFarmShare(90), 0.001);
        assertEquals(5, CharterHistoryMath.clampFarmShare(1), 0.001);
        assertFalse(CharterHistoryMath.farmShareInBounds(41));
        assertFalse(CharterHistoryMath.farmShareInBounds(4));
        assertTrue(CharterHistoryMath.farmShareInBounds(20));
        var capped = CharterHistoryMath.farmSplit(100, 90);
        assertEquals(40, capped.kept(), 0.001);
    }

    @Test
    void tokenFlavoursDefaultOffShape() {
        assertEquals("LEATHER", CharterHistoryMath.defaultToken("feudal").material());
        assertEquals(2, CharterHistoryMath.defaultToken("feudal").count());
        assertEquals("LEATHER", CharterHistoryMath.defaultToken(null).material());
        assertEquals("GOLD_INGOT", CharterHistoryMath.defaultToken("monarchy").material());
    }

    @Test
    void termsRoundTripFlatShape() {
        UUID faction = UUID.randomUUID();
        CharterTerms t = new CharterTerms(faction, "monarchy", 750,
                1000, 2000, 3000);
        t.setState(CharterTerms.State.VIOLATION);
        t.setMonopolyScope(true);
        t.setViolations(2);
        t.setArrears(1500);
        t.setDemandRentMultiplier(1.15);
        t.setDemandFee(300);
        t.setDemandMonopolyScope(true);
        t.setDemandConditions("royal favour; pipes | semicolons survive");
        t.setDemandGeneratedAt(2500);
        t.setCounterUsed(true);
        t.setFarmSharePercent(20);
        t.setFarmTerritory("Kingdom; of | Pipes");
        t.setFarmExpiresAt(9000);
        t.setFarmSuspended(true);
        t.setFarmCollected(1000);
        t.setFarmRemitted(700);
        t.setFarmKept(200);
        t.setFarmQueuedRemit(100);

        Map<UUID, CharterTerms> back = CharterHistoryMath.decodeTerms(
                CharterHistoryMath.encodeTerms(List.of(t)));
        CharterTerms r = back.get(faction);
        assertEquals("monarchy", r.governmentId());
        assertEquals(750, r.rentAmount(), 0.001);
        assertEquals(CharterTerms.State.VIOLATION, r.state());
        assertTrue(r.monopolyScope());
        assertEquals(2, r.violations());
        assertEquals(1500, r.arrears(), 0.001);
        assertEquals(1.15, r.demandRentMultiplier(), 0.001);
        assertEquals("royal favour; pipes | semicolons survive", r.demandConditions());
        assertTrue(r.counterUsed());
        assertEquals(20, r.farmSharePercent(), 0.001);
        assertEquals("Kingdom; of | Pipes", r.farmTerritory());
        assertTrue(r.farmSuspended());
        assertEquals(1000, r.farmCollected(), 0.001);
        assertEquals(700, r.farmRemitted(), 0.001);
        assertEquals(200, r.farmKept(), 0.001);
        assertEquals(100, r.farmQueuedRemit(), 0.001);
        // Ledger identity: collected = kept + remitted + queued.
        assertEquals(r.farmCollected(), r.farmKept() + r.farmRemitted() + r.farmQueuedRemit(), 0.001);
    }

    @Test
    void oldRecordsLoadCleanAndTermsSurviveCodec() {
        Company co = new Company(UUID.randomUUID(), "Old Co", UUID.randomUUID(), 42);
        UUID faction = UUID.randomUUID();
        co.charters().add(faction);
        co.setRevision(3);
        co.setWriter("test");
        Map<String, String> encoded = RecordCodec.encodeCompany(co);
        // Simulate a pre-SPEC-30 record: no charter-terms field at all.
        encoded.remove("charter-terms");
        Company decoded = RecordCodec.decodeCompany(encoded);
        assertTrue(decoded.charters().contains(faction));
        assertTrue(decoded.charterTerms().isEmpty()); // migrates in the manager, one period out

        co.charterTerms().put(faction, new CharterTerms(faction, "fascist", 1000, 1, 2, 3));
        Company roundTripped = RecordCodec.decodeCompany(RecordCodec.encodeCompany(co));
        assertEquals(1000, roundTripped.charterTerms().get(faction).rentAmount(), 0.001);
        assertEquals("fascist", roundTripped.charterTerms().get(faction).governmentId());
        assertNull(CharterHistoryMath.decodeTerms(null).get(faction));
        assertTrue(CharterHistoryMath.decodeTerms("garbage;also|bad").isEmpty());
    }

    @Test
    void dueHelpersAndCuredState() {
        CharterTerms t = new CharterTerms(UUID.randomUUID(), "junta", 500, 0, 100, 200);
        assertFalse(CharterHistoryMath.rentDue(t, 99));
        assertTrue(CharterHistoryMath.rentDue(t, 100));
        assertTrue(CharterHistoryMath.renewalDue(t, 200));
        assertEquals(CharterTerms.State.ACTIVE, CharterHistoryMath.curedState(t));
        t.setDemandGeneratedAt(150);
        assertEquals(CharterTerms.State.DUE, CharterHistoryMath.curedState(t));
        assertFalse(t.farmActive(50));
        t.setFarmSharePercent(20);
        t.setFarmExpiresAt(1000);
        assertTrue(t.farmActive(50));
        t.setState(CharterTerms.State.VIOLATION);
        assertFalse(t.farmActive(50)); // violation suspends the farm
        assertTrue(t.farmContracted(50));
    }
}
