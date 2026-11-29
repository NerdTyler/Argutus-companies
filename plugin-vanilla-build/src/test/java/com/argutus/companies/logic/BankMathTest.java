package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SPEC section 18: pricing, reserve/run, ladder, garnishment floor + Republic carve-out, Director gates. */
class BankMathTest {

    // ---------- audit C-2/C-3: the pledge percent is a percent ----------

    @Test
    void equityPercentClampsToZeroToOneHundred() {
        assertEquals(0, BankMath.clampEquityPercent(-5), 0.001);
        assertEquals(0, BankMath.clampEquityPercent(Double.NaN), 0.001);
        assertEquals(60, BankMath.clampEquityPercent(60), 0.001);
        assertEquals(100, BankMath.clampEquityPercent(100), 0.001);
        assertEquals(100, BankMath.clampEquityPercent(250), 0.001);
    }

    private final BankMath.Config cfg = BankMath.Config.defaults();

    @Test
    void defaultsMatchSection1813() {
        assertEquals(2000, cfg.minCapital());
        assertEquals(0.40, cfg.reserveFraction());
        assertEquals(1, cfg.originationFeePercent());
        assertEquals(0.5, cfg.penaltyBurnShare());
        assertEquals(0.01, cfg.rateCapPerDay());
        assertEquals(1000, cfg.personalMaxPrincipal());
        assertEquals(20000, cfg.companyMaxPrincipal());
        assertEquals(150, cfg.citizenMaxPrincipal());
        assertEquals(90, cfg.maxTermDays());
        assertEquals(3, cfg.graceDays());
        assertEquals(7, cfg.penaltyDays());
        assertEquals(0.25, cfg.directorMaxDebtServiceShare());
        assertEquals(0.10, cfg.floorGarnishmentShare());
        assertEquals(0.0005, cfg.foundingLoanRatePerDay());
        assertEquals(60, cfg.foundingLoanTermDays());
    }

    @Test
    void totalOwedIsSimpleAndLocked() {
        assertEquals(1300, BankMath.totalOwed(1000, 0.01, 30), 1e-9);
        assertEquals(1000, BankMath.totalOwed(1000, 0, 30), 1e-9); // interest-free faith loan still prices
        assertEquals(0, BankMath.totalOwed(0, 0.01, 30), 1e-9);
    }

    @Test
    void installmentsAreEqualAndSumToTotal() {
        double total = BankMath.totalOwed(1000, 0.01, 30);
        double sum = 0;
        for (int i = 0; i < 30; i++) {
            sum += BankMath.installment(total, 30, i);
        }
        assertEquals(total, sum, 1e-6);
        double odd = 100.0;
        double oddSum = 0;
        for (int i = 0; i < 3; i++) {
            oddSum += BankMath.installment(odd, 3, i);
        }
        assertEquals(odd, oddSum, 1e-6); // final installment absorbs rounding
    }

    @Test
    void originationFeeBurnsOnePercent() {
        assertEquals(10, BankMath.originationFee(1000, cfg), 1e-9);
        assertEquals(0, BankMath.originationFee(0, cfg), 1e-9);
    }

    @Test
    void prepayChargesInterestOnlyOnDaysElapsed() {
        // Locked total for 30 days would be 1300; settling at day 10 costs 1100.
        assertEquals(1100, BankMath.proRataTotal(1000, 0.01, 10), 1e-9);
        assertEquals(600, BankMath.settlementToday(1000, 0.01, 10, 500), 1e-9);
        assertEquals(0, BankMath.settlementToday(1000, 0.01, 10, 5000), 1e-9);
    }

    @Test
    void usuryFaithSpeaksFirst() {
        // FORBIDDEN forces rate 0 whatever the government says.
        assertEquals(0, BankMath.effectiveRateCap(BankMath.UsuryStance.FORBIDDEN, 0.005, 0.01, cfg), 1e-9);
        // CAPPED faith binds below a looser government cap.
        assertEquals(0.005, BankMath.effectiveRateCap(BankMath.UsuryStance.CAPPED, 0.005, 0.01, cfg), 1e-9);
        // Government cap binds within a permitting faith.
        assertEquals(0.002, BankMath.effectiveRateCap(BankMath.UsuryStance.PERMITTED, 0.005, 0.002, cfg), 1e-9);
        // Server config cap is the outer wall.
        assertEquals(0.01, BankMath.effectiveRateCap(BankMath.UsuryStance.PERMITTED, 0.005, 0.05, cfg), 1e-9);
        assertEquals(0.004, BankMath.clampRate(0.009, 0.004), 1e-9);
        assertEquals(0, BankMath.clampRate(-1, 0.004), 1e-9);
    }

    @Test
    void reserveAndLendableMath() {
        // Treasury 5000, deposits 4000: equity 1000, reserve 1600, lendable 1000 + 2400.
        assertEquals(1000, BankMath.equity(5000, 4000), 1e-9);
        assertEquals(1600, BankMath.requiredReserve(4000, cfg), 1e-9);
        assertEquals(3400, BankMath.lendable(5000, 4000, cfg), 1e-9);
        assertTrue(BankMath.reserveOk(1600, 4000, cfg));
        assertFalse(BankMath.reserveOk(1599, 4000, cfg));
        assertTrue(BankMath.capitalOk(6000, 4000, cfg));  // equity 2000 = min capital
        assertFalse(BankMath.capitalOk(5999, 4000, cfg));
        // Loans are assets: equity ignores outstanding principal by construction;
        // with equity 0 the lendable funds are exactly the lendable share of deposits.
        assertEquals(2400, BankMath.lendable(4000, 4000, cfg), 1e-9);
    }

    @Test
    void ladderGracePenaltyDefault() {
        assertEquals(BankMath.LadderStage.CURRENT, BankMath.ladderStage(0, cfg));
        assertEquals(BankMath.LadderStage.GRACE, BankMath.ladderStage(1, cfg));
        assertEquals(BankMath.LadderStage.GRACE, BankMath.ladderStage(3, cfg));
        assertEquals(BankMath.LadderStage.PENALTY, BankMath.ladderStage(4, cfg));
        assertEquals(BankMath.LadderStage.PENALTY, BankMath.ladderStage(10, cfg));
        assertEquals(BankMath.LadderStage.DEFAULT, BankMath.ladderStage(11, cfg));
    }

    @Test
    void penaltyAccrualCureAndSplit() {
        assertEquals(1.0, BankMath.dailyPenalty(100, cfg), 1e-9);
        assertEquals(150, BankMath.cureAmount(100, 50), 1e-9);
        double[] split = BankMath.penaltySplit(50, cfg);
        assertArrayEquals(new double[]{25, 25}, split, 1e-9); // half to lender, half burned
    }

    @Test
    void freezePayoutsAreProRataAndOrdered() {
        double[] paid = BankMath.freezePayouts(new double[]{100, 300}, 200);
        assertEquals(200, paid[0] + paid[1], 1e-6);
        assertTrue(paid[0] <= 100 && paid[1] <= 300);
        double[] full = BankMath.freezePayouts(new double[]{100, 300}, 1000);
        assertArrayEquals(new double[]{100, 300}, full, 1e-9);
        assertArrayEquals(new double[]{0, 0}, BankMath.freezePayouts(new double[]{100, 300}, 0), 1e-9);
    }

    @Test
    void garnishmentFloorAndRepublicCarveOut() {
        // Floor: a softer faction law is raised to 0.10.
        assertEquals(0.10, BankMath.garnishmentShare(0.05, false, "monarchy", cfg), 1e-9);
        assertEquals(0.10, BankMath.garnishmentShare(0, false, "republic", cfg), 1e-9);
        // Harsher is lawful.
        assertEquals(0.25, BankMath.garnishmentShare(0.25, false, "fascist", cfg), 1e-9);
        // R10 carve-out: a Republic forbidding garnishment zeroes ONLY the garnishment component.
        assertEquals(0, BankMath.garnishmentShare(0.25, true, "republic", cfg), 1e-9);
        // The carve-out belongs to Republics only.
        assertEquals(0.25, BankMath.garnishmentShare(0.25, true, "monarchy", cfg), 1e-9);
        assertEquals(20, BankMath.garnishmentAmount(200, 0.10), 1e-9);
    }

    @Test
    void garnishmentDrawsStackFromTheRemainder() {
        // Audit LOW-7: two defaulted loans at the 0.10 floor share draw
        // against ONE landing of 1000: the first takes 10% of 1000 =
        // 100, the second takes 10% of the 900 REMAINDER = 90 - not
        // another 100 off the full amount.
        assertArrayEquals(new double[]{100, 90},
                BankMath.garnishmentDraws(1000, new double[]{0.10, 0.10}), 1e-9);
        // A single loan is unchanged (the pre-fix behaviour for one loan).
        assertArrayEquals(new double[]{20},
                BankMath.garnishmentDraws(200, new double[]{0.10}), 1e-9);
        // No loans, no landing: nothing draws.
        assertArrayEquals(new double[]{}, BankMath.garnishmentDraws(1000, new double[]{}), 1e-9);
        assertArrayEquals(new double[]{0}, BankMath.garnishmentDraws(0, new double[]{0.5}), 1e-9);
    }

    @Test
    void garnishmentDrawsKeepTheRepublicCarveOut() {
        // The R10 carve-out is locked: garnishmentShare still zeroes a
        // forbidding Republic's component, and a zeroed share draws 0
        // while leaving the remainder WHOLE for the next loan (LOW-7's
        // remainder arithmetic must not resurrect or dilute it).
        double republicShare = BankMath.garnishmentShare(0.25, true, "republic", cfg);
        assertEquals(0, republicShare, 1e-9);
        assertArrayEquals(new double[]{0, 100},
                BankMath.garnishmentDraws(1000, new double[]{republicShare, 0.10}), 1e-9);
    }

    @Test
    void lockoutAndValuationReads() {
        assertTrue(BankMath.creditLockedOut(true));
        assertFalse(BankMath.creditLockedOut(false));
        assertEquals(1750, BankMath.outstandingDebt(1000, 250, 500), 1e-9);
    }

    @Test
    void principalCapsPerBorrowerType() {
        assertTrue(BankMath.withinPrincipalCap("PLAYER", 1000, cfg));
        assertFalse(BankMath.withinPrincipalCap("PLAYER", 1001, cfg));
        assertTrue(BankMath.withinPrincipalCap("COMPANY", 20000, cfg));
        assertTrue(BankMath.withinPrincipalCap("FACTION", 20000, cfg));
        assertTrue(BankMath.withinPrincipalCap("CITIZEN", 150, cfg));
        assertFalse(BankMath.withinPrincipalCap("CITIZEN", 151, cfg));
        assertTrue(BankMath.termOk(90, cfg));
        assertFalse(BankMath.termOk(91, cfg));
    }

    @Test
    void directorOverspendDefinition() {
        assertFalse(BankMath.isOverspend(false, 0.20, 10, false, cfg));
        assertTrue(BankMath.isOverspend(true, 0.10, 10, false, cfg));   // NEVER-list purpose
        assertTrue(BankMath.isOverspend(false, 0.26, 10, false, cfg));  // service share over 0.25
        assertTrue(BankMath.isOverspend(false, 0.10, 15, false, cfg));  // reserves over 14 days: spend them
        assertTrue(BankMath.isOverspend(false, 0.10, 10, true, cfg));   // expansion funding
    }

    @Test
    void directorBridgeAndCeiling() {
        assertTrue(BankMath.bridgeLoanAllowed(true, 3, 500, 500, cfg));
        assertFalse(BankMath.bridgeLoanAllowed(true, 4, 500, 500, cfg));  // beyond the 3-day horizon
        assertFalse(BankMath.bridgeLoanAllowed(false, 1, 500, 500, cfg)); // not defensive
        assertFalse(BankMath.bridgeLoanAllowed(true, 1, 600, 500, cfg));  // more than sufficient
        assertFalse(BankMath.withinDebtCeiling(100, 0, 0.1, 0.25));      // ceiling zero = human signature
        assertTrue(BankMath.withinDebtCeiling(100, 1000, 0.1, 0.25));
        assertFalse(BankMath.withinDebtCeiling(100, 1000, 0.3, 0.25));
    }

    @Test
    void capitalWaiverOnlyLowersTheRate() {
        assertEquals(0.0075, BankMath.waivedRate(0.01, cfg), 1e-9);
        assertTrue(BankMath.waivedRate(0.01, cfg) < 0.01);
    }

    @Test
    void foundingLoanCarriesTheTokenRate() {
        // R13: 0.0005/day over 60 days on 1000 = 1030 total.
        assertEquals(1030, BankMath.foundingLoanTotal(1000, cfg), 1e-9);
    }

    @Test
    void depositInterestIsATransferAmount() {
        assertEquals(1.0, BankMath.depositInterest(1000, 0.001), 1e-9);
        assertEquals(0, BankMath.depositInterest(1000, 0), 1e-9);
    }
}
