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

    // ---------- audit A-2: Junta pays exactly what funds it ----------

    @Test
    void juntaFundedPaysGrossExactly() {
        // Escrow R + premium withdraw 0.25R funds gross 1.25R - to the cent.
        assertEquals(1250.00, ContractMath.fundedTotal(1000, true, 1.25, true), 0.001);
        assertEquals(25000.00, ContractMath.fundedTotal(20000, true, 1.25, true), 0.001);
    }

    @Test
    void juntaPremiumWithdrawFailurePaysBaseRewardExactly() {
        // The old code paid 1.25R anyway (minting 0.25R); base pay stands = R.
        assertEquals(1000.00, ContractMath.fundedTotal(1000, true, 1.25, false), 0.001);
        assertEquals(20000.00, ContractMath.fundedTotal(20000, true, 1.25, false), 0.001);
    }

    @Test
    void fascistPathUnchangedByFundingRule() {
        // 0.8R to the acceptor; the 0.2R discount refunds from the same escrow.
        assertEquals(800.00, ContractMath.fundedTotal(1000, true, 0.8, false), 0.001);
        assertEquals(800.00, ContractMath.fundedTotal(1000, true, 0.8, true), 0.001);
        assertEquals(1000.00, ContractMath.fundedTotal(1000, true, 1.0, false), 0.001);
        assertEquals(1000.00, ContractMath.fundedTotal(1000, false, 1.25, false), 0.001);
    }

    @Test
    void taxAndFee() {
        assertEquals(100, ContractMath.taxOn(1000, 0.10), 0.001);
        assertEquals(0, ContractMath.taxOn(1000, 0), 0.001);
        assertEquals(0, ContractMath.escrowFee(1000, 0), 0.001);
        assertEquals(20, ContractMath.escrowFee(1000, 2), 0.001);
    }
}
