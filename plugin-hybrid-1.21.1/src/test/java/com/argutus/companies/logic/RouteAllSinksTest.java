package com.argutus.companies.logic;

import com.argutus.companies.model.Company;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SPEC 26 (route all sinks): allocation conserves exactly; records additive. */
class RouteAllSinksTest {

    @Test
    void proRataSlicesSumToTotalExactly() {
        Map<String, Double> owed = Map.of("faction:a", 30.0, "faction:b", 10.0, "endowment", 60.0);
        Map<String, Double> slices = RouteAllSinksMath.allocateProRata(owed, 37.77);
        assertEquals(37.77, slices.values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
        assertEquals(37.77 * 0.6, slices.get("endowment"), 1e-9);
    }

    @Test
    void proRataShortfallAndFullPayment() {
        Map<String, Double> owed = Map.of("faction:a", 25.0, "endowment", 25.0);
        // Shortfall: half paid, half becomes tracked creditor debt.
        assertEquals(25.0, RouteAllSinksMath.allocateProRata(owed, 25).values()
                .stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
        // Full: slices equal what was owed.
        Map<String, Double> full = RouteAllSinksMath.allocateProRata(owed, 50);
        assertEquals(25.0, full.get("faction:a"), 1e-9);
        assertEquals(25.0, full.get("endowment"), 1e-9);
        assertTrue(RouteAllSinksMath.allocateProRata(owed, 0).isEmpty());
        assertTrue(RouteAllSinksMath.allocateProRata(Map.of(), 10).isEmpty());
    }

    @Test
    void spreadQuoteConserves() {
        MarketMath.Config cfg = MarketMath.Config.defaults();
        MarketMath.BuyQuote buy = MarketMath.buyQuote(100, 10, cfg);
        assertEquals(buy.totalCost(), buy.value() + buy.spread(), 1e-9);
        MarketMath.SellQuote sell = MarketMath.sellQuote(100, 10, cfg);
        assertEquals(sell.value(), sell.sellerReceives() + sell.spread(), 1e-9);
        assertTrue(buy.spread() > 0);
    }

    @Test
    void endowmentAndCreditorsRoundTripCodec() {
        Company co = new Company(UUID.randomUUID(), "Acme", UUID.randomUUID(), 1L);
        co.setRevision(3);
        co.setWriter("test");
        co.creditEndowment(123.45);
        co.setDebt(80);
        co.debtCreditors().put("faction:" + UUID.randomUUID(), 50.0);
        co.debtCreditors().put(RouteAllSinksMath.ENDOWMENT_KEY, 30.0);
        Company back = RecordCodec.decodeCompany(RecordCodec.encodeCompany(co));
        assertEquals(123.45, back.endowmentFund(), 1e-9);
        assertEquals(80.0, back.debtCreditors().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
    }

    @Test
    void oldRecordLoadsWithZeroEndowmentNoCreditors() {
        Company co = new Company(UUID.randomUUID(), "Old", UUID.randomUUID(), 1L);
        co.setRevision(1);
        co.setWriter("test");
        Map<String, String> fields = RecordCodec.encodeCompany(co);
        fields.remove("endowment-fund");
        fields.remove("debt-creditors");
        Company back = RecordCodec.decodeCompany(fields);
        assertEquals(0, back.endowmentFund(), 1e-9);
        assertTrue(back.debtCreditors().isEmpty());
    }
}
