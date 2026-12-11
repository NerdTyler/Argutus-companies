package com.argutus.companies.logic;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToDoubleFunction;

/**
 * Deposit-jurisdiction contract tax (SPEC section 24, Companies
 * 1.3.22 — Tyler's order 2026-12-11: "make sure taxes are being
 * collected depending on where the materials are being deposited",
 * "even if its a command or gui deposit"). Pure.
 *
 * A DELIVERY contract's completion tax is apportioned over tax lots:
 * every actually-credited deposit records the claim-owning faction
 * at the deposit location (chest block for the chest door, the
 * actor's location for the command/GUI door), that faction's
 * government id at deposit time, and the credited units. Wilderness
 * deposits record a null faction and pay no tax — there is no
 * collector. The completion tax is
 * {@code fundedTotal x sum(lotUnits / amount x lotRate)}, each
 * jurisdiction paid its own slice.
 *
 * Units delivered with no lot (pre-1.3.22 partials) form one legacy
 * share judged at the fallback jurisdiction the manager resolves
 * (stamped delivery point's claim owner, else acceptor HQ) — no tax
 * escape and no retroactive repricing of completed contracts.
 *
 * Conservation: each slice is rounded to the cent, the tax total is
 * the sum of the rounded slices, and the net is the funded total
 * minus that sum, so net + slices == funded total exactly.
 */
public final class DepositTaxMath {

    private DepositTaxMath() {
    }

    /** One credited deposit's jurisdiction. Null faction = wilderness (no collector). */
    public record Lot(UUID factionId, String governmentId, int units) {
    }

    /** One jurisdiction's tax slice of a completion payout. */
    public record Slice(UUID factionId, String governmentId, double amount) {
    }

    /** Net payout plus the per-jurisdiction slices taken from the funded total. */
    public record Result(double net, double totalTax, List<Slice> slices) {
    }

    public static double roundCents(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /**
     * Apportion the completion tax. {@code rateForGov} resolves a
     * government id to its climate tax rate (the manager passes the
     * climate table; wilderness/null government and a null faction
     * always rate 0). {@code fallback} is the legacy-share
     * jurisdiction template (its units field is ignored; the legacy
     * unit count is derived), or null for no collector.
     */
    public static Result apportion(double fundedTotal, int amount, List<Lot> lots,
                                   Lot fallback, ToDoubleFunction<String> rateForGov) {
        double total = Math.max(0, fundedTotal);
        if (amount <= 0 || total <= 0) {
            return new Result(total, 0, List.of());
        }
        List<Lot> effective = new ArrayList<>();
        int lotUnits = 0;
        if (lots != null) {
            for (Lot lot : lots) {
                if (lot == null || lot.units() <= 0) {
                    continue;
                }
                effective.add(lot);
                lotUnits += lot.units();
            }
        }
        int legacyUnits = Math.max(0, amount - lotUnits);
        if (legacyUnits > 0 && fallback != null) {
            effective.add(new Lot(fallback.factionId(), fallback.governmentId(), legacyUnits));
            lotUnits += legacyUnits;
        }
        // Lots can only be credited up to the quota, so lotUnits ==
        // amount on a completed contract; the max() guards a corrupt
        // over-lotted record from taxing more than the funded total.
        double denominator = Math.max(amount, lotUnits);
        List<Slice> slices = new ArrayList<>();
        double totalTax = 0;
        for (Lot lot : effective) {
            double rate = lot.factionId() == null || lot.governmentId() == null
                    ? 0 : clampRate(rateForGov.applyAsDouble(lot.governmentId()));
            if (rate <= 0) {
                continue;
            }
            double slice = roundCents(total * (lot.units() / denominator) * rate);
            if (slice <= 0) {
                continue;
            }
            slices.add(new Slice(lot.factionId(), lot.governmentId(), slice));
            totalTax += slice;
        }
        totalTax = roundCents(totalTax);
        return new Result(total - totalTax, totalTax, List.copyOf(slices));
    }

    /**
     * SERVICE-contract tax (SPEC section 29, 1.3.27): the whole
     * funded total is judged at ONE jurisdiction - a company
     * acceptor (player-led or NPC-led alike) at its HQ faction, a
     * player acceptor at the poster jurisdiction. A null lot or a
     * wilderness lot (null faction) collects nothing: there is no
     * collector. Same rate source and conservation as apportion.
     */
    public static Result singleJurisdiction(double fundedTotal, Lot jurisdiction,
                                            ToDoubleFunction<String> rateForGov) {
        if (jurisdiction == null) {
            double total = Math.max(0, fundedTotal);
            return new Result(total, 0, List.of());
        }
        return apportion(fundedTotal, 1,
                List.of(new Lot(jurisdiction.factionId(), jurisdiction.governmentId(), 1)),
                null, rateForGov);
    }

    private static double clampRate(double rate) {
        if (Double.isNaN(rate)) {
            return 0;
        }
        return Math.max(0, Math.min(1, rate));
    }
}
