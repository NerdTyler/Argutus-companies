package com.argutus.companies.logic;

import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SPEC section 20.13 pin 1: the shared-record codecs round-trip
 * byte-stable (encode -> decode -> encode is the identity map),
 * revision/writer included, and a record missing either stamp is
 * rejected, not defaulted. The physical slice never enters the
 * shared record (20.2/20.3).
 */
class RecordCodecTest {

    private Company sampleCompany() {
        Company co = new Company(UUID.randomUUID(), "MecCorp, Inc.", UUID.randomUUID(), 123_000L);
        co.board().add(UUID.randomUUID());
        co.employees().put(UUID.randomUUID(), 111L);
        co.employees().put(UUID.randomUUID(), 222L);
        co.setTreasury(4321.55);
        co.setIndustry("mining");
        co.setDebt(125.5);
        co.setWage(40);
        co.tenancyGrants().add(UUID.randomUUID());
        co.charters().add(UUID.randomUUID());
        co.setRevision(7);
        co.setWriter("vanilla");
        co.setFoundingServer("vanilla");
        co.setOwnerServer("vanilla");
        co.setHomeFaction(UUID.randomUUID());
        co.holdingsIndex().put("vanilla", new Company.HoldingsSummary(14, true));
        co.holdingsIndex().put("hybrid", new Company.HoldingsSummary(3, false));
        // physical facts - must NOT cross
        co.claims().add("world:1:2");
        co.setHqKey("world:1:2");
        co.setStorageData("AAAA");
        return co;
    }

    @Test
    void companyRoundTripByteStable() {
        Company co = sampleCompany();
        Map<String, String> once = RecordCodec.encodeCompany(co);
        Company back = RecordCodec.decodeCompany(once);
        Map<String, String> twice = RecordCodec.encodeCompany(back);
        assertEquals(once, twice);
        assertEquals(co.name(), back.name());
        assertEquals(co.treasury(), back.treasury(), 0.000001);
        assertEquals(co.memberCount(), back.memberCount());
        assertEquals(7, back.revision());
        assertEquals("vanilla", back.writer());
        assertEquals(co.homeFaction(), back.homeFaction());
        assertEquals(14, back.holdingsIndex().get("vanilla").claims());
        assertTrue(back.holdingsIndex().get("vanilla").hq());
        assertEquals(3, back.holdingsIndex().get("hybrid").claims());
    }

    @Test
    void physicalFactsNeverEnterSharedRecord() {
        Map<String, String> m = RecordCodec.encodeCompany(sampleCompany());
        assertFalse(m.containsKey("claims"));
        assertFalse(m.containsKey("hq"));
        assertFalse(m.containsKey("storage"));
        Company back = RecordCodec.decodeCompany(m);
        assertTrue(back.claims().isEmpty());
        assertEquals(null, back.hqKey());
    }

    @Test
    void localSliceRoundTrip() {
        Company co = sampleCompany();
        Map<String, String> slice = RecordCodec.encodeLocalSlice(co);
        Company bare = new Company(co.id(), "X", co.ceo(), 0);
        RecordCodec.applyLocalSlice(bare, slice);
        assertEquals(co.claims(), bare.claims());
        assertEquals("world:1:2", bare.hqKey());
        assertEquals("AAAA", bare.storageData());
    }

    @Test
    void missingStampsRejectedNotDefaulted() {
        Map<String, String> m = RecordCodec.encodeCompany(sampleCompany());
        m.remove("revision");
        assertThrows(IllegalArgumentException.class, () -> RecordCodec.decodeCompany(m));
        Map<String, String> m2 = RecordCodec.encodeCompany(sampleCompany());
        m2.remove("writer");
        assertThrows(IllegalArgumentException.class, () -> RecordCodec.decodeCompany(m2));
        Map<String, String> m3 = RecordCodec.encodeCompany(sampleCompany());
        m3.put("revision", "not-a-number");
        assertThrows(IllegalArgumentException.class, () -> RecordCodec.decodeCompany(m3));
    }

    private MarketListing sampleListing(UUID companyId) {
        MarketListing l = new MarketListing(companyId);
        l.setListed(true);
        l.setAuthorized(10_000);
        l.setLastPrice(5.25);
        l.setPrevPrice(5.0);
        l.setPayoutRatio(0.5);
        l.setHasBaseline(true);
        l.setTreasuryAtLastClose(9000);
        l.holdings().put("PLAYER:" + UUID.randomUUID(), 700);
        l.holdings().put("CITIZEN:" + UUID.randomUUID(), 25);
        UUID loan = UUID.randomUUID();
        l.escrows().put(loan, 120);
        l.escrowSources().put(loan, Map.of("PLAYER:" + UUID.randomUUID(), 120));
        l.earningsRing().add(100.0);
        l.earningsRing().add(-50.0);
        l.treasuryCloses().add(8000.0);
        l.netCloses().add(7900.0);
        l.priceHistory().add(5.0);
        l.tradedToday().put("PLAYER:" + UUID.randomUUID(), 10);
        l.citizenHome().put(UUID.randomUUID(), "hybrid");
        l.setLastCloseDate("2026-11-30");
        l.setRevision(3);
        l.setWriter("hybrid");
        return l;
    }

    @Test
    void listingRoundTripByteStable() {
        MarketListing l = sampleListing(UUID.randomUUID());
        Map<String, String> once = RecordCodec.encodeListing(l);
        MarketListing back = RecordCodec.decodeListing(once);
        assertEquals(once, RecordCodec.encodeListing(back));
        assertEquals(l.outstanding(), back.outstanding());
        assertEquals(120, back.escrowedShares());
        assertEquals(3, back.revision());
        assertEquals("hybrid", back.writer());
        assertEquals("2026-11-30", back.lastCloseDate());
        assertEquals(1, back.citizenHome().size());
        assertTrue(back.citizenHome().containsValue("hybrid"));
    }

    @Test
    void listingMissingStampsRejected() {
        Map<String, String> m = RecordCodec.encodeListing(sampleListing(UUID.randomUUID()));
        m.remove("writer");
        assertThrows(IllegalArgumentException.class, () -> RecordCodec.decodeListing(m));
    }
}
