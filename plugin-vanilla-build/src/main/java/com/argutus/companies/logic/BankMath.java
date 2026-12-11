package com.argutus.companies.logic;

/**
 * Banking & loans arithmetic (SPEC section 18). Pure - no Bukkit, no
 * Vault. Every number comes from config via {@link Config}; the defaults
 * here are the section 18.13 DESIGN DEFAULTS verbatim.
 *
 * Invariants (section 18.2): banking creates nothing. Every function in
 * this class only prices, schedules or splits transfers of money that
 * already exists; there is no mint anywhere in this chapter.
 */
public final class BankMath {

    /** All section 18.13 tuning values. */
    public record Config(double minCapital, double reserveFraction, double originationFeePercent,
                         double penaltyBurnShare, double rateCapPerDay, double personalMaxPrincipal,
                         double companyMaxPrincipal, double citizenMaxPrincipal, int maxTermDays,
                         int graceDays, int penaltyDays, double penaltyRatePerDay,
                         double directorMaxDebtServiceShare, int directorBorrowReserveFloorDays,
                         int directorBridgeHorizonDays, int npcReserveFloorDays,
                         double floorGarnishmentShare, double foundingLoanRatePerDay,
                         int foundingLoanTermDays, double citizenJusticeFloor,
                         double capitalWaiverRateDiscount) {

        public static Config defaults() {
            return new Config(2000, 0.40, 1, 0.5, 0.01, 1000, 20000, 150, 90,
                    3, 7, 0.01, 0.25, 14, 3, 14, 0.10, 0.0005, 60, 500, 0.25);
        }
    }

    /** Faith usury stances (section 18.10): Faith speaks FIRST. */
    public enum UsuryStance { PERMITTED, CAPPED, FORBIDDEN }

    /** Missed-payment ladder stages (section 18.6). */
    public enum LadderStage { CURRENT, GRACE, PENALTY, DEFAULT }

    private BankMath() {
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    // ---------- pricing (18.3) ----------

    /** Total owed, locked at signing: principal x (1 + ratePerDay x termDays). No compounding. */
    public static double totalOwed(double principal, double ratePerDay, int termDays) {
        if (principal <= 0 || termDays <= 0) {
            return 0;
        }
        return round2(principal * (1 + Math.max(0, ratePerDay) * termDays));
    }

    /** Equal daily installment; the final installment absorbs rounding. */
    public static double installment(double totalOwed, int termDays, int installmentIndex) {
        if (termDays <= 0 || totalOwed <= 0) {
            return 0;
        }
        double base = round2(totalOwed / termDays);
        if (installmentIndex >= termDays - 1) {
            return round2(totalOwed - base * (termDays - 1));
        }
        return base;
    }

    /** Origination fee (percent of principal), paid to the bank at signing (SPEC 25; was burned under 18.2). */
    public static double originationFee(double principal, Config cfg) {
        return round2(Math.max(0, principal) * Math.max(0, cfg.originationFeePercent()) / 100.0);
    }

    /**
     * Prepayment recompute (18.3): interest is charged only on days
     * elapsed. Returns the total owed if the loan were settled in full
     * after {@code daysElapsed} days.
     */
    public static double proRataTotal(double principal, double ratePerDay, int daysElapsed) {
        if (principal <= 0) {
            return 0;
        }
        return round2(principal * (1 + Math.max(0, ratePerDay) * Math.max(0, daysElapsed)));
    }

    /** Amount still owed today under the pro-rata rule, never below principal already due. */
    public static double settlementToday(double principal, double ratePerDay, int daysElapsed, double alreadyPaid) {
        return Math.max(0, round2(proRataTotal(principal, ratePerDay, daysElapsed) - Math.max(0, alreadyPaid)));
    }

    // ---------- usury matrix (18.10) ----------

    /**
     * Effective per-day rate cap. Faith is read FIRST: FORBIDDEN forces
     * the rate to 0 (lending stays legal, interest does not); CAPPED
     * contributes the faith cap; the government cap then applies within
     * the faith stance. Result = min of every cap that speaks, itself
     * clamped by the server config cap.
     */
    public static double effectiveRateCap(UsuryStance stance, double faithCapPerDay,
                                          double governmentCapPerDay, Config cfg) {
        if (stance == UsuryStance.FORBIDDEN) {
            return 0;
        }
        double cap = cfg.rateCapPerDay();
        if (stance == UsuryStance.CAPPED) {
            cap = Math.min(cap, Math.max(0, faithCapPerDay));
        }
        if (governmentCapPerDay >= 0) {
            cap = Math.min(cap, governmentCapPerDay);
        }
        return Math.max(0, cap);
    }

    /** Clamp a proposed rate into [0, cap]. A loan signed lawfully stays lawful (no retroactivity). */
    public static double clampRate(double proposedRate, double cap) {
        return Math.max(0, Math.min(Math.max(0, proposedRate), Math.max(0, cap)));
    }

    /**
     * An equity-pledge percent is a percent (audit C-2/C-3): clamped
     * to [0, 100] at application, signing and escrow. An unclamped
     * 250% pledge record "backstopping" a whole-float draw was a
     * total taking wearing a percent's clothes.
     */
    public static double clampEquityPercent(double equityPercent) {
        if (Double.isNaN(equityPercent)) {
            return 0;
        }
        return Math.max(0, Math.min(100, equityPercent));
    }

    // ---------- bank balance sheet (18.1, 18.7) ----------

    /** Equity = treasury minus deposit liabilities. Loan principal is an asset, never subtracted. */
    public static double equity(double treasury, double totalDeposits) {
        return round2(treasury - Math.max(0, totalDeposits));
    }

    /** Lendable funds = equity + deposits x (1 - reserveFraction). Rations existing money only. */
    public static double lendable(double treasury, double totalDeposits, Config cfg) {
        double eq = equity(treasury, totalDeposits);
        return round2(Math.max(0, eq) + Math.max(0, totalDeposits) * (1 - cfg.reserveFraction()));
    }

    /** Liquid funds a bank must hold against deposits at every daily cycle. */
    public static double requiredReserve(double totalDeposits, Config cfg) {
        return round2(Math.max(0, totalDeposits) * cfg.reserveFraction());
    }

    /** Reserve rule (18.7): liquid treasury must cover the reserve fraction of deposits. */
    public static boolean reserveOk(double treasury, double totalDeposits, Config cfg) {
        return treasury + 1e-9 >= requiredReserve(totalDeposits, cfg);
    }

    /** A bank may lend only with the charter capital held as equity (18.1). */
    public static boolean capitalOk(double treasury, double totalDeposits, Config cfg) {
        return equity(treasury, totalDeposits) + 1e-9 >= cfg.minCapital();
    }

    /** Deposit interest for one day: a transfer out of bank earnings (18.7). */
    public static double depositInterest(double balance, double depositRatePerDay) {
        return round2(Math.max(0, balance) * Math.max(0, depositRatePerDay));
    }

    // ---------- the ladder (18.6) ----------

    /** Ladder stage for a count of consecutive missed days: grace, then penalty, then default. */
    public static LadderStage ladderStage(int missedDays, Config cfg) {
        if (missedDays <= 0) {
            return LadderStage.CURRENT;
        }
        if (missedDays <= cfg.graceDays()) {
            return LadderStage.GRACE;
        }
        if (missedDays <= cfg.graceDays() + cfg.penaltyDays()) {
            return LadderStage.PENALTY;
        }
        return LadderStage.DEFAULT;
    }

    /** One day of penalty accrual on the missed amount, clamped to the usury rate cap (18.6/18.10). */
    public static double dailyPenalty(double missedAmount, Config cfg) {
        double rate = Math.min(cfg.penaltyRatePerDay(), cfg.rateCapPerDay());
        return round2(Math.max(0, missedAmount) * Math.max(0, rate));
    }

    /** Cure amount = missed installments + accrued penalty (18.6). */
    public static double cureAmount(double missedAmount, double accruedPenalty) {
        return round2(Math.max(0, missedAmount) + Math.max(0, accruedPenalty));
    }

    /** Late-penalty split: legacy shares; SPEC 25 pays BOTH shares to the lender. Returns {shareA, shareB}. */
    public static double[] penaltySplit(double penaltyCollected, Config cfg) {
        double burned = round2(Math.max(0, penaltyCollected) * cfg.penaltyBurnShare());
        return new double[]{round2(Math.max(0, penaltyCollected) - burned), burned};
    }

    // ---------- the run / freeze (18.7) ----------

    /**
     * Freeze payout: queued withdrawals are paid pro-rata from the
     * liquid funds actually available this cycle, in request order
     * (earlier requests are filled first up to their pro-rata share of
     * the total queue; nobody is silently deleted).
     */
    public static double[] freezePayouts(double[] queuedAmounts, double available) {
        double[] out = new double[queuedAmounts.length];
        double total = 0;
        for (double a : queuedAmounts) {
            total += Math.max(0, a);
        }
        if (total <= 0 || available <= 0) {
            return out;
        }
        if (available >= total) {
            for (int i = 0; i < out.length; i++) {
                out[i] = round2(Math.max(0, queuedAmounts[i]));
            }
            return out;
        }
        double remaining = available;
        for (int i = 0; i < out.length && remaining > 0; i++) {
            double share = round2(available * Math.max(0, queuedAmounts[i]) / total);
            out[i] = Math.min(Math.max(0, queuedAmounts[i]), Math.min(share, remaining));
            remaining = round2(remaining - out[i]);
        }
        return out;
    }

    // ---------- garnishment floor + Republic carve-out (18.6, R10) ----------

    /**
     * Court-ordered garnishment share. Server-wide FLOOR: no faction law
     * may run softer than banking.floor.garnishment-share (0.10 design
     * default); harsher is lawful. ONE carve-out: a Republic may forbid
     * garnishment entirely, zeroing ONLY this component - the DEFAULT
     * credit record and the server-wide credit lockout still bind
     * Republics (handled by the credit-record functions, not here).
     */
    public static double garnishmentShare(double factionLawShare, boolean republicForbidsGarnishment,
                                          String governmentId, Config cfg) {
        if (republicForbidsGarnishment && "republic".equalsIgnoreCase(governmentId)) {
            return 0;
        }
        return Math.max(cfg.floorGarnishmentShare(), Math.max(0, factionLawShare));
    }

    /** Garnishment drawn from one wage payment. */
    public static double garnishmentAmount(double wage, double share) {
        return round2(Math.max(0, wage) * Math.max(0, Math.min(1, share)));
    }

    /**
     * Per-loan garnishment draws against ONE landing amount (audit
     * LOW-7): loans draw in order, each from the REMAINDER left after
     * the earlier loans drew - never each from the full landing, which
     * stacked the combined draw past one loan's court share. The
     * SHARES are exactly as locked (garnishmentShare and the R10
     * Republic carve-out above are untouched - a zeroed share draws 0
     * and leaves the remainder whole for the next loan); only the base
     * each subsequent draw is computed from changes.
     */
    public static double[] garnishmentDraws(double landingAmount, double[] shares) {
        double[] out = new double[shares.length];
        double remaining = Math.max(0, landingAmount);
        for (int i = 0; i < shares.length; i++) {
            out[i] = garnishmentAmount(remaining, shares[i]);
            remaining = round2(remaining - out[i]);
        }
        return out;
    }

    // ---------- credit record / lockout (18.6, 18.14) ----------

    /** Server-wide credit lockout: an open (uncured) default blocks all new credit, everywhere. */
    public static boolean creditLockedOut(boolean hasOpenDefault) {
        return hasOpenDefault;
    }

    /** Section 17.4's "outstanding debt (face value, all creditors)" read from this ledger. */
    public static double outstandingDebt(double activePrincipalRemaining, double accruedPenalties, double section8Arrears) {
        return round2(Math.max(0, activePrincipalRemaining) + Math.max(0, accruedPenalties) + Math.max(0, section8Arrears));
    }

    // ---------- principal caps (18.3, 18.11) ----------

    public static double maxPrincipal(String borrowerType, Config cfg) {
        if (borrowerType == null) {
            return cfg.personalMaxPrincipal();
        }
        return switch (borrowerType.toUpperCase()) {
            case "COMPANY", "FACTION" -> cfg.companyMaxPrincipal();
            case "CITIZEN" -> cfg.citizenMaxPrincipal();
            default -> cfg.personalMaxPrincipal();
        };
    }

    public static boolean withinPrincipalCap(String borrowerType, double principal, Config cfg) {
        return principal > 0 && principal <= maxPrincipal(borrowerType, cfg) + 1e-9;
    }

    public static boolean termOk(int termDays, Config cfg) {
        return termDays >= 1 && termDays <= cfg.maxTermDays();
    }

    // ---------- Director borrowing gates (18.9) ----------

    /**
     * Overspend, defined (18.9): borrowing is overspend if the purpose
     * is a NEVER-list act, OR post-signing debt service exceeds the
     * service-share cap, OR reserves exceed the borrow-reserve floor
     * (spend reserves instead), OR the loan funds expansion.
     */
    public static boolean isOverspend(boolean purposeIsNeverList, double debtServiceShareAfter,
                                      double reserveDaysOfOperatingCosts, boolean fundsExpansion, Config cfg) {
        if (purposeIsNeverList || fundsExpansion) {
            return true;
        }
        if (debtServiceShareAfter > cfg.directorMaxDebtServiceShare() + 1e-9) {
            return true;
        }
        return reserveDaysOfOperatingCosts > cfg.directorBorrowReserveFloorDays();
    }

    /** NPC-faction Director bridge test (18.9): defensive, projected shortfall inside the horizon only. */
    public static boolean bridgeLoanAllowed(boolean defensivePurpose, int projectedShortfallWithinDays,
                                            double principal, double smallestSufficientPrincipal, Config cfg) {
        return defensivePurpose
                && projectedShortfallWithinDays >= 0
                && projectedShortfallWithinDays <= cfg.directorBridgeHorizonDays()
                && principal > 0
                && principal <= smallestSufficientPrincipal + 1e-9;
    }

    /** VICEROY debt-ceiling test (18.9): max outstanding principal + max daily service share. */
    public static boolean withinDebtCeiling(double outstandingAfter, double maxOutstanding,
                                            double dailyServiceShareAfter, double maxDailyServiceShare) {
        if (maxOutstanding <= 0) {
            return false; // ceiling zero (the default) = every loan needs a human signature
        }
        return outstandingAfter <= maxOutstanding + 1e-9
                && dailyServiceShareAfter <= maxDailyServiceShare + 1e-9;
    }

    // ---------- sovereign capital-claim waiver (18.8, R12) ----------

    /** Rate after the capital-waiver discount: the floor is waivable for a LOWER rate, never higher. */
    public static double waivedRate(double ratePerDay, Config cfg) {
        return round2Rate(Math.max(0, ratePerDay) * (1 - cfg.capitalWaiverRateDiscount()));
    }

    private static double round2Rate(double v) {
        return Math.round(v * 1_000_000.0) / 1_000_000.0;
    }

    // ---------- founding loans (18.14, R13) ----------

    /** Founding-loan terms: token rate, fixed term, unsecured. */
    public static double foundingLoanTotal(double principal, Config cfg) {
        return totalOwed(principal, cfg.foundingLoanRatePerDay(), cfg.foundingLoanTermDays());
    }
}
