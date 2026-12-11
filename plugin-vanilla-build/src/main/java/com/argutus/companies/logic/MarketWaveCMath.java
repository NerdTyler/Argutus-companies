package com.argutus.companies.logic;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SPEC 33 (1.3.31) market-sim wave C - pure math: options,
 * commodity futures, proxy fights, bank runs/panics. Tyler's order
 * 2026-12-11 "add it" (final wave; wave A SPEC 31, wave B SPEC 32).
 *
 * Money discipline (SPEC 26, no burned money, no mint): an option
 * writer's escrow is cash really drawn before the contract can be
 * bought, the premium splits writer/tax exact to the cent, and
 * expiry pays intrinsic only out of that escrow - the writer's loss
 * stops at the collateral and the remainder returns. Futures are a
 * zero-sum margin pool per commodity cohort: every side posts real
 * margin, winners are paid from losers' forfeited margin (capped
 * pro-rata when the pool is short - an unmatched directional book
 * has no counterparty to mint from), margins otherwise return, and
 * the uniform tax is withheld on a realised gain. A bank collapse
 * distributes only the assets actually swept, pro-rata exact.
 * Everything here is deterministic: same inputs, same cents.
 */
public final class MarketWaveCMath {

    private MarketWaveCMath() {
    }

    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    public static double floor2(double v) {
        return Math.floor(v * 100.0) / 100.0;
    }

    private static double clean(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? 0 : v;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, clean(v)));
    }

    public static String money(double v) {
        return String.format(Locale.ROOT, "$%,.2f", clean(v));
    }

    // ---------- options ----------

    /**
     * Realised volatility from the close price history: the standard
     * deviation of per-close log returns, floored/capped so a flat
     * or empty history still prices a sane premium and a wild one
     * cannot price an absurd one. Fewer than two returns reads the
     * floor (no evidence of movement).
     */
    public static double volatility(List<Double> priceHistory, double floor, double cap) {
        double lo = Math.max(0, clean(floor));
        double hi = Math.max(lo, clean(cap));
        if (priceHistory == null || priceHistory.size() < 3) {
            return lo;
        }
        double sum = 0;
        int n = 0;
        for (int i = 1; i < priceHistory.size(); i++) {
            double a = clean(priceHistory.get(i - 1));
            double b = clean(priceHistory.get(i));
            if (a > 0 && b > 0) {
                sum += Math.log(b / a);
                n++;
            }
        }
        if (n < 2) {
            return lo;
        }
        double mean = sum / n;
        double var = 0;
        for (int i = 1; i < priceHistory.size(); i++) {
            double a = clean(priceHistory.get(i - 1));
            double b = clean(priceHistory.get(i));
            if (a > 0 && b > 0) {
                double d = Math.log(b / a) - mean;
                var += d * d;
            }
        }
        return clamp(Math.sqrt(var / n), lo, hi);
    }

    /**
     * Premium for one contract (sharesPerContract shares, at the
     * money: strike = spot at writing). Volatility-scaled time
     * value: spot x shares x (basePercent + vol x volFactor x
     * sqrt(termDays/30) + |sentiment| x sentimentFactor) / 100,
     * floored at one cent so a contract is never free. Sentiment
     * raises the premium either way - news is uncertainty.
     */
    public static double optionPremium(double spot, int sharesPerContract, int contracts,
                                       double vol, double sentiment, int termDays,
                                       double basePercent, double volFactorPercent,
                                       double sentimentFactorPercent) {
        if (spot <= 0 || sharesPerContract <= 0 || contracts <= 0) {
            return 0;
        }
        double timeScale = Math.sqrt(Math.max(1, termDays) / 30.0);
        double percent = Math.max(0, clean(basePercent))
                + clamp(vol, 0, 2) * Math.max(0, clean(volFactorPercent)) * timeScale
                + Math.abs(clamp(sentiment, -1, 1)) * Math.max(0, clean(sentimentFactorPercent));
        double raw = clean(spot) * sharesPerContract * contracts * percent / 100.0;
        return Math.max(0.01, round2(raw));
    }

    /** Writer escrow: a percent of strike notional, cash-secured, drawn before sale. */
    public static double optionEscrow(double strike, int sharesPerContract, int contracts,
                                      double collateralPercent) {
        if (strike <= 0 || sharesPerContract <= 0 || contracts <= 0) {
            return 0;
        }
        return round2(clean(strike) * sharesPerContract * contracts
                * clamp(collateralPercent, 0, 200) / 100.0);
    }

    /** Intrinsic value at a price: calls pay above strike, puts below; never negative. */
    public static double intrinsic(boolean call, double strike, double price,
                                   int sharesPerContract, int contracts) {
        if (sharesPerContract <= 0 || contracts <= 0) {
            return 0;
        }
        double perShare = call ? clean(price) - clean(strike) : clean(strike) - clean(price);
        return round2(Math.max(0, perShare) * sharesPerContract * contracts);
    }

    /** Premium split: uniform withholding floored to the cent, writer lands the rest exact. */
    public record PremiumSplit(double tax, double writerNet) {
    }

    public static PremiumSplit premiumSplit(double premium, double taxRate) {
        double p = round2(Math.max(0, clean(premium)));
        double tax = floor2(p * clamp(taxRate, 0, 1));
        return new PremiumSplit(tax, round2(p - tax));
    }

    /**
     * Expiry settlement out of escrow exact to the cent: buyer gets
     * intrinsic capped at the escrow (the writer's loss stops at
     * the collateral), the remainder returns to the writer.
     * payout + remainder == escrow, always.
     */
    public record OptionSettlement(double payout, double remainder, boolean cappedAtEscrow) {
    }

    public static OptionSettlement optionSettlement(double escrow, double intrinsicValue) {
        double e = round2(Math.max(0, clean(escrow)));
        double want = round2(Math.max(0, clean(intrinsicValue)));
        double payout = Math.min(e, want);
        return new OptionSettlement(payout, round2(e - payout), want > e + 1e-9);
    }

    /**
     * Mark-to-market value of a bought option before expiry:
     * intrinsic (capped at escrow) plus the unexpired share of the
     * premium as time value, the whole capped at the escrow that
     * actually backs it.
     */
    public static double optionValue(double escrow, double intrinsicValue, double premium,
                                     int closesLeft, int termDays) {
        double e = Math.max(0, clean(escrow));
        double timeValue = termDays > 0
                ? Math.max(0, clean(premium)) * clamp((double) closesLeft / termDays, 0, 1)
                : 0;
        return round2(Math.min(e, Math.max(0, clean(intrinsicValue)) + timeValue));
    }

    // ---------- commodity futures ----------

    /** Normalise a commodity word; null when not a traded commodity. */
    public static String commodity(String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "wheat" -> "wheat";
            case "iron" -> "iron";
            case "gold" -> "gold";
            default -> null;
        };
    }

    /**
     * One close of spot movement, deterministic: mean reversion
     * toward the base price, a harvest cycle for wheat (sine over
     * the configured period - planting scarcity up, harvest glut
     * down), war pressure lifting iron/gold (and wheat a little),
     * and realm sentiment lifting all three. The total move is
     * clamped to +/- maxMovePercent per close and the spot floored
     * at a tenth of base so it can never die or explode.
     */
    public static double spotNext(String commodity, double spot, double base,
                                  double avgSentiment, double warPressure,
                                  long closeIndex, int harvestPeriodCloses,
                                  double maxMovePercent) {
        double b = Math.max(0.01, clean(base));
        double s = spot > 0 ? clean(spot) : b;
        double reversion = (b - s) / b * 0.05;
        double harvest = 0;
        if ("wheat".equals(commodity) && harvestPeriodCloses > 0) {
            harvest = Math.sin(2 * Math.PI * (closeIndex % harvestPeriodCloses)
                    / harvestPeriodCloses) * 0.02;
        }
        double warWeight = switch (commodity == null ? "" : commodity) {
            case "iron" -> 0.04;
            case "gold" -> 0.03;
            default -> 0.015;
        };
        double war = clamp(warPressure, 0, 1) * warWeight;
        double mood = clamp(avgSentiment, -1, 1) * 0.02;
        double move = clamp(reversion + harvest + war + mood,
                -Math.abs(clean(maxMovePercent)) / 100.0,
                Math.abs(clean(maxMovePercent)) / 100.0);
        return round2(Math.max(b * 0.1, s * (1 + move)));
    }

    /** Margin one side posts: a percent of entry notional. */
    public static double futureMargin(double entrySpot, int unitsPerContract, int contracts,
                                      double marginPercent) {
        if (entrySpot <= 0 || unitsPerContract <= 0 || contracts <= 0) {
            return 0;
        }
        return round2(clean(entrySpot) * unitsPerContract * contracts
                * clamp(marginPercent, 0, 200) / 100.0);
    }

    /** Signed P&amp;L at a spot: long gains as spot rises, short as it falls. */
    public static double futurePnl(boolean longSide, double entrySpot, double spot,
                                   int unitsPerContract, int contracts) {
        if (unitsPerContract <= 0 || contracts <= 0) {
            return 0;
        }
        double delta = clean(spot) - clean(entrySpot);
        return round2((longSide ? delta : -delta) * unitsPerContract * contracts);
    }

    /**
     * Zero-sum cohort settlement exact to the cent. Each contract
     * posted margin; losers forfeit min(margin, |P&amp;L|) into the
     * pool, winners claim their P&amp;L from the pool pro-rata when
     * the pool is short (unmatched directional risk pays only what
     * the other side actually posted - nothing is minted), the
     * uniform tax is withheld on a winner's realised gain, and
     * every contract's remaining margin returns. Conservation:
     * sum(payouts) + sum(tax) == sum(margins) whenever the pool
     * covers claims or not - the pool never creates a cent.
     * Keys are contract ids (any unique string).
     */
    public record FutureLeg(double payout, double tax, double gain) {
    }

    public static Map<String, FutureLeg> futureSettlement(
            Map<String, Double> margins, Map<String, Double> pnls, double taxRate) {
        Map<String, FutureLeg> out = new LinkedHashMap<>();
        double pool = 0;
        double claims = 0;
        Map<String, Double> forfeit = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : margins.entrySet()) {
            double margin = round2(Math.max(0, clean(e.getValue())));
            double pnl = round2(clean(pnls.getOrDefault(e.getKey(), 0.0)));
            double f = pnl < 0 ? Math.min(margin, -pnl) : 0;
            forfeit.put(e.getKey(), f);
            pool += f;
            if (pnl > 0) {
                claims += pnl;
            }
        }
        pool = round2(pool);
        claims = round2(claims);
        double cover = claims > 0 ? Math.min(1.0, pool / claims) : 1.0;
        double paidGains = 0;
        // Winners first in key order; the last winner absorbs the
        // rounding remainder so the pool empties exact.
        List<String> winners = margins.keySet().stream()
                .filter(k -> round2(clean(pnls.getOrDefault(k, 0.0))) > 0)
                .sorted().toList();
        Map<String, Double> gains = new LinkedHashMap<>();
        for (int i = 0; i < winners.size(); i++) {
            String k = winners.get(i);
            double pnl = round2(clean(pnls.getOrDefault(k, 0.0)));
            double gain = i == winners.size() - 1 && claims > pool
                    ? round2(pool - paidGains)
                    : floor2(pnl * cover);
            gain = Math.max(0, Math.min(pnl, gain));
            gains.put(k, gain);
            paidGains = round2(paidGains + gain);
        }
        for (Map.Entry<String, Double> e : margins.entrySet()) {
            double margin = round2(Math.max(0, clean(e.getValue())));
            double gain = gains.getOrDefault(e.getKey(), 0.0);
            double tax = floor2(gain * clamp(taxRate, 0, 1));
            double payout = round2(margin - forfeit.getOrDefault(e.getKey(), 0.0)
                    + gain - tax);
            out.put(e.getKey(), new FutureLeg(Math.max(0, payout), tax, gain));
        }
        return out;
    }

    /** Mark-to-market value of an open future: margin plus P&amp;L, floored at zero. */
    public static double futureValue(double margin, double pnl) {
        return round2(Math.max(0, clean(margin) + clean(pnl)));
    }

    // ---------- proxy fights ----------

    /** Accumulator threshold: shares needed to open a proxy fight. */
    public static boolean proxyThresholdMet(int shares, int outstanding, double thresholdPercent) {
        if (outstanding <= 0 || shares <= 0) {
            return false;
        }
        return shares * 100.0 >= outstanding * clamp(thresholdPercent, 0, 100) - 1e-9;
    }

    /**
     * Tally: support must beat opposition AND reach the quorum
     * share of outstanding - a thin turnout cannot install a CEO.
     */
    public record ProxyTally(int supportShares, int opposeShares, boolean passed) {
    }

    public static ProxyTally proxyTally(Map<String, Boolean> votes,
                                        Map<String, Integer> holdings,
                                        int outstanding, double quorumPercent) {
        int support = 0;
        int oppose = 0;
        if (votes != null && holdings != null) {
            for (Map.Entry<String, Boolean> e : votes.entrySet()) {
                int shares = Math.max(0, holdings.getOrDefault(e.getKey(), 0));
                if (Boolean.TRUE.equals(e.getValue())) {
                    support += shares;
                } else {
                    oppose += shares;
                }
            }
        }
        boolean quorum = outstanding > 0
                && support * 100.0 >= outstanding * clamp(quorumPercent, 0, 100) - 1e-9;
        return new ProxyTally(support, oppose, quorum && support > oppose);
    }

    // ---------- bank runs / panics ----------

    /**
     * Confidence target from fundamentals, in [0,1]: reserve cover
     * (treasury over deposits) is the spine, sentiment nudges,
     * debt/missed/defaulted paper and a freeze drag. A bank with
     * no deposits has nothing to run on and reads full confidence
     * unless it is in debt or frozen.
     */
    public static double confidenceTarget(double treasury, double deposits,
                                          double sentiment, boolean inDebt,
                                          boolean frozen, int missedOrDefaulted) {
        double t = Math.max(0, clean(treasury));
        double d = Math.max(0, clean(deposits));
        double cover = d <= 0 ? 1.0 : clamp(t / d, 0, 1.5) / 1.5;
        double target = 0.25 + 0.65 * cover
                + clamp(sentiment, -1, 1) * 0.3
                - (inDebt ? 0.25 : 0)
                - (frozen ? 0.2 : 0)
                - Math.min(3, Math.max(0, missedOrDefaulted)) * 0.1;
        return clamp(target, 0, 1);
    }

    /** Confidence moves toward its target by a bounded step per close (panic is fast, trust is slow). */
    public static double confidenceNext(double current, double target,
                                        double fallStep, double riseStep) {
        double c = clamp(current, 0, 1);
        double t = clamp(target, 0, 1);
        if (t < c) {
            return clamp(Math.max(t, c - Math.abs(clean(fallStep))), 0, 1);
        }
        return clamp(Math.min(t, c + Math.abs(clean(riseStep))), 0, 1);
    }

    /** Bad news hits confidence immediately, scaled by the headline's weight. */
    public static double confidenceAfterNews(double current, double sentimentDelta) {
        return clamp(clamp(current, 0, 1) + clamp(sentimentDelta, -1, 1) * 0.8, 0, 1);
    }

    public static boolean panic(double confidence, double panicThreshold) {
        return clamp(confidence, 0, 1) < clamp(panicThreshold, 0, 1);
    }

    /** Liquidity shortfall a bailout must cover to make depositors whole. */
    public static double bailoutNeed(double treasury, double deposits) {
        return round2(Math.max(0, clean(deposits) - Math.max(0, clean(treasury))));
    }

    /**
     * Collapse distribution exact to the cent: remaining assets
     * pro-rata over deposit claims (largest remainder), never more
     * than the assets swept, never more than a claim.
     */
    public static Map<String, Double> collapsePayouts(double assets,
                                                      Map<String, Double> claims) {
        return MarketWaveBMath.proRataExact(
                round2(Math.max(0, clean(assets))), claims == null ? Map.of() : claims);
    }

    // ---------- readouts ----------

    public static String waveCLine(int openOptions, double optionEscrow,
                                  String futuresSummary, int proxyFights,
                                  int banksInCrisis) {
        return "Market wave C: " + openOptions + " open option(s) backed by "
                + money(optionEscrow) + " escrow; futures " + futuresSummary
                + "; " + proxyFights + " proxy fight(s) live; "
                + banksInCrisis + " bank(s) in liquidity crisis.";
    }
}
