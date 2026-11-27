package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EspionageMathTest {

    @Test
    void governmentModifiers() {
        assertEquals(25, EspionageMath.defenceOf("fascist"));
        assertEquals(15, EspionageMath.defenceOf("junta"));
        assertEquals(-25, EspionageMath.defenceOf("anarchist"));
        assertEquals(0, EspionageMath.defenceOf("republic"));
        assertEquals(0, EspionageMath.defenceOf(null));
        assertEquals(10, EspionageMath.attackBonusOf("oligarchy"));
        assertEquals(0, EspionageMath.attackBonusOf("monarchy"));
    }

    @Test
    void chanceCombinesAndClamps() {
        assertEquals(60, EspionageMath.successChance(60, null, null, false));
        assertEquals(35, EspionageMath.successChance(60, null, "fascist", false));
        assertEquals(85, EspionageMath.successChance(60, null, "anarchist", false));
        assertEquals(95, EspionageMath.successChance(60, "oligarchy", "anarchist", true)); // 60+10+25+15=110 -> clamped
        assertEquals(5, EspionageMath.successChance(10, null, "fascist", false));           // 10-25 -> clamped low
        assertEquals(75, EspionageMath.successChance(60, null, null, true));               // mole helps
    }

    @Test
    void siphonTakesTheCut() {
        assertEquals(100, EspionageMath.siphonAmount(1000, 10), 0.001);
        assertEquals(0, EspionageMath.siphonAmount(0, 10), 0.001);
        assertEquals(0, EspionageMath.siphonAmount(1000, 0), 0.001);
    }

    @Test
    void attributionRisk() {
        assertEquals(20, EspionageMath.attributionChance(true));
        assertEquals(60, EspionageMath.attributionChance(false));
    }
}
