package com.argutus.companies.logic;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 1.3.12 shipped-code audit NEW-1 — the text leg's member-record
 * resolver. The records map is built from the company's own
 * membership records (UUID -> display name), never from the
 * online-player list, so every pin here is an OFFLINE member
 * resolving: that reach is the whole fix.
 */
class MemberRecordsTest {

    private static final UUID CEO = UUID.randomUUID();
    private static final UUID BOARD = UUID.randomUUID();
    private static final UUID EMPLOYEE = UUID.randomUUID();

    private static Map<UUID, String> records() {
        Map<UUID, String> m = new LinkedHashMap<>();
        m.put(CEO, "Alice");
        m.put(BOARD, "Bob");
        m.put(EMPLOYEE, "Carol");
        return m;
    }

    @Test
    void exactNameResolvesTheRecord() {
        MemberRecords.Resolution r = MemberRecords.resolve(records(), "Bob");
        assertEquals(MemberRecords.Kind.FOUND, r.kind());
        assertEquals(BOARD, r.id());
    }

    @Test
    void resolutionIsCaseInsensitiveLikeByName() {
        MemberRecords.Resolution r = MemberRecords.resolve(records(), "cArOl");
        assertEquals(MemberRecords.Kind.FOUND, r.kind());
        assertEquals(EMPLOYEE, r.id());
    }

    @Test
    void surroundingWhitespaceIsTrimmed() {
        MemberRecords.Resolution r = MemberRecords.resolve(records(), "  Alice  ");
        assertEquals(MemberRecords.Kind.FOUND, r.kind());
        assertEquals(CEO, r.id());
    }

    @Test
    void unknownNameFindsNothing() {
        MemberRecords.Resolution r = MemberRecords.resolve(records(), "Mallory");
        assertEquals(MemberRecords.Kind.NOT_FOUND, r.kind());
        assertNull(r.id());
    }

    @Test
    void blankAndNullInputFindNothing() {
        assertEquals(MemberRecords.Kind.NOT_FOUND, MemberRecords.resolve(records(), " ").kind());
        assertEquals(MemberRecords.Kind.NOT_FOUND, MemberRecords.resolve(records(), null).kind());
        assertEquals(MemberRecords.Kind.NOT_FOUND, MemberRecords.resolve(null, "Bob").kind());
        assertEquals(MemberRecords.Kind.NOT_FOUND, MemberRecords.resolve(Map.of(), "Bob").kind());
    }

    @Test
    void aSharedDisplayNameIsAmbiguousNeverASilentPick() {
        Map<UUID, String> dup = new LinkedHashMap<>(records());
        dup.put(UUID.randomUUID(), "bob");
        MemberRecords.Resolution r = MemberRecords.resolve(dup, "Bob");
        assertEquals(MemberRecords.Kind.AMBIGUOUS, r.kind());
        assertNull(r.id());
    }

    @Test
    void completionNamesAreTheRecordsSortedAndDeduplicated() {
        Map<UUID, String> m = new LinkedHashMap<>();
        m.put(UUID.randomUUID(), "carol");
        m.put(UUID.randomUUID(), "Alice");
        m.put(UUID.randomUUID(), "alice");
        m.put(UUID.randomUUID(), "Bob");
        assertEquals(List.of("Alice", "Bob", "carol"), MemberRecords.completionNames(m));
    }

    @Test
    void completionNamesTolerateEmptyAndNamelessRecords() {
        assertEquals(List.of(), MemberRecords.completionNames(null));
        assertEquals(List.of(), MemberRecords.completionNames(Map.of()));
        Map<UUID, String> m = new LinkedHashMap<>();
        m.put(UUID.randomUUID(), null);
        m.put(UUID.randomUUID(), " ");
        assertEquals(List.of(), MemberRecords.completionNames(m));
    }
}
