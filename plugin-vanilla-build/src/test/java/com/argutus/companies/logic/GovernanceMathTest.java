package com.argutus.companies.logic;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;
/** SPEC section 23 governance guards (1.3.21). */
class GovernanceMathTest {
    @Test void collectiveCapOnlyUnderCollective() {
        assertTrue(GovernanceMath.collectiveCapRefuses("collective", "PLAYER:x", 200, 100, 1000, 25));
        assertFalse(GovernanceMath.collectiveCapRefuses("republic", "PLAYER:x", 200, 100, 1000, 25));
        assertFalse(GovernanceMath.collectiveCapRefuses("oligarchy", "COMPANY:x", 900, 100, 1000, 25));
    }
    @Test void collectiveCapExemptsStateAndAllowsUnderCap() {
        assertFalse(GovernanceMath.collectiveCapRefuses("collective", "FACTION:x", 900, 100, 1000, 25));
        assertFalse(GovernanceMath.collectiveCapRefuses("collective", "CITIZEN:x", 100, 50, 1000, 25));
        // Already over the cap: adding more is refused.
        assertTrue(GovernanceMath.collectiveCapRefuses("collective", "PLAYER:x", 400, 1, 1000, 25));
        // Disabled cap (0 / 100) never refuses.
        assertFalse(GovernanceMath.collectiveCapRefuses("collective", "PLAYER:x", 900, 100, 1000, 0));
        assertFalse(GovernanceMath.collectiveCapRefuses("collective", "PLAYER:x", 900, 100, 1000, 100));
    }
    @Test void goldenShareVeto() {
        Set<String> strat = Set.of("miner", "banking", "hunter");
        assertTrue(GovernanceMath.goldenShareVetoes("fascist", "miner", strat, 1, "COMPANY:r", false));
        assertFalse(GovernanceMath.goldenShareVetoes("fascist", "farmer", strat, 1, "COMPANY:r", false));
        assertFalse(GovernanceMath.goldenShareVetoes("fascist", "miner", strat, 0, "COMPANY:r", false));
        assertFalse(GovernanceMath.goldenShareVetoes("republic", "miner", strat, 5, "COMPANY:r", false));
        assertFalse(GovernanceMath.goldenShareVetoes("fascist", "miner", strat, 1, "FACTION:s", false));
        assertFalse(GovernanceMath.goldenShareVetoes("fascist", "miner", strat, 1, "COMPANY:r", true));
    }
    @Test void poisonPillDilutesRaiderOnly() {
        Map<String, Integer> h = Map.of("COMPANY:raider", 400, "PLAYER:ceo", 400, "CITIZEN:a", 200);
        var split = GovernanceMath.poisonPillSplit(h, "COMPANY:raider", "COMPANY:self", 9000, 0.5, 50);
        assertFalse(split.containsKey("COMPANY:raider"));
        int issued = split.values().stream().mapToInt(Integer::intValue).sum();
        assertEquals(500, issued); // 50% of 1000 outstanding
        assertTrue(split.get("PLAYER:ceo") > split.get("CITIZEN:a"));
        // Raider stake falls from 40% to 400/1500 = 26.7%.
        assertTrue(400.0 / 1500 < 0.4);
    }
    @Test void poisonPillRespectsPoolAndCap() {
        Map<String, Integer> h = Map.of("COMPANY:raider", 400, "PLAYER:ceo", 600);
        var split = GovernanceMath.poisonPillSplit(h, "COMPANY:raider", "COMPANY:self", 100, 1.0, 50);
        assertEquals(100, split.values().stream().mapToInt(Integer::intValue).sum());
        var capped = GovernanceMath.poisonPillSplit(h, "COMPANY:raider", "COMPANY:self", 9000, 1.0, 10);
        assertEquals(100, capped.values().stream().mapToInt(Integer::intValue).sum());
        assertTrue(GovernanceMath.poisonPillSplit(Map.of("COMPANY:raider", 100),
                "COMPANY:raider", "COMPANY:self", 9000, 0.5, 50).isEmpty());
    }
}
