package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ContractMathTest {

    @Test
    void privateContractsPayFullReward() {
        assertEquals(1000, ContractMath.grossPayout(1000, false, 0.8), 0.001);
        assertEquals(0, ContractMath.premiumOwed(1000, false, 1.25), 0.001);
        assertEquals(0, ContractMath.discountKept(1000, false, 0.8), 0.001);
    }

    @Test
    void fascistStatePaysCheaper() {
        assertEquals(800, ContractMath.grossPayout(1000, true, 0.8), 0.001);
        assertEquals(200, ContractMath.discountKept(1000, true, 0.8), 0.001);
        assertEquals(0, ContractMath.premiumOwed(1000, true, 0.8), 0.001);
    }

    @Test
    void juntaStatePaysPremium() {
        assertEquals(1250, ContractMath.grossPayout(1000, true, 1.25), 0.001);
        assertEquals(250, ContractMath.premiumOwed(1000, true, 1.25), 0.001);
        assertEquals(0, ContractMath.discountKept(1000, true, 1.25), 0.001);
    }

    @Test
    void taxAndFee() {
        assertEquals(100, ContractMath.taxOn(1000, 0.10), 0.001);
        assertEquals(0, ContractMath.taxOn(1000, 0), 0.001);
        assertEquals(0, ContractMath.escrowFee(1000, 0), 0.001);
        assertEquals(20, ContractMath.escrowFee(1000, 2), 0.001);
    }
}
