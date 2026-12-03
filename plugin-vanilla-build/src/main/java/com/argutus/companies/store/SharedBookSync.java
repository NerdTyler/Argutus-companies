package com.argutus.companies.store;

import com.argutus.companies.logic.CrossServerMath;
import com.argutus.companies.store.SharedRecordStore.Kind;
import com.argutus.companies.store.SharedRecordStore.MutateResult;
import com.argutus.companies.store.SharedRecordStore.Snapshot;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * SPEC section 20 write-through engine (1.3.16 fix wave): the piece
 * that wires ordinary manager acts to the shared book per 20.4
 * rule 3. Bukkit-free so the production path itself is pinnable:
 * the managers hand this class the entity fields their live objects
 * encode to, and it publishes them as a THREE-WAY MERGE against the
 * record on disk (CrossServerMath.mergeFields) under the store's
 * lock + revision gate - never as a blind whole-record overwrite
 * from a boot-time cache (audit findings L1/L2).
 *
 * One instance per kind-pair lives in each manager; the baselines
 * map is this server's memory of the record as it last read or
 * wrote it, which is what makes "keys I changed" computable.
 */
public final class SharedBookSync {

    private final SharedRecordStore store;
    private final Logger logger;
    private final Map<UUID, Map<String, String>> companyBaselines = new HashMap<>();
    private final Map<UUID, Map<String, String>> listingBaselines = new HashMap<>();

    public SharedBookSync(SharedRecordStore store, Logger logger) {
        this.store = store;
        this.logger = logger;
    }

    public SharedRecordStore store() {
        return store;
    }

    // ---------- baselines ----------

    /** Remember the record exactly as last read/written (post-write snapshot). */
    public void primeCompany(UUID id, Map<String, String> fields) {
        if (fields == null) {
            companyBaselines.remove(id);
        } else {
            companyBaselines.put(id, new HashMap<>(fields));
        }
    }

    public void primeListing(UUID id, Map<String, String> fields) {
        if (fields == null) {
            listingBaselines.remove(id);
        } else {
            listingBaselines.put(id, new HashMap<>(fields));
        }
    }

    public void forgetCompany(UUID id) {
        companyBaselines.remove(id);
    }

    public void forgetListing(UUID id) {
        listingBaselines.remove(id);
    }

    public Map<String, String> companyBaseline(UUID id) {
        Map<String, String> b = companyBaselines.get(id);
        return b == null ? Map.of() : b;
    }

    public Map<String, String> listingBaseline(UUID id) {
        Map<String, String> b = listingBaselines.get(id);
        return b == null ? Map.of() : b;
    }

    // ---------- write-through ----------

    /**
     * Publish a company's current entity fields to the shared book.
     * Returns true when the book now holds the merged state (written
     * by us, or already equal). A record ABSENT from the book is
     * created only when {@code createIfAbsent} - ordinary acts pass
     * false, so a company dissolved on the peer is never resurrected
     * by a stale local save (L7); founding and the close's catch-up
     * sync pass true.
     */
    public boolean syncCompany(UUID id, Map<String, String> localFields, boolean createIfAbsent) {
        return sync(Kind.COMPANY, id, localFields, createIfAbsent, companyBaselines);
    }

    public boolean syncListing(UUID id, Map<String, String> localFields, boolean createIfAbsent) {
        return sync(Kind.LISTING, id, localFields, createIfAbsent, listingBaselines);
    }

    private boolean sync(Kind kind, UUID id, Map<String, String> localFields,
                         boolean createIfAbsent, Map<UUID, Map<String, String>> baselines) {
        if (store == null || !store.available() || localFields == null) {
            return false;
        }
        Snapshot snap = store.readFresh(kind, id);
        if (snap == null) {
            if (!createIfAbsent) {
                baselines.remove(id);
                return false;
            }
            if (!store.create(kind, id, CrossServerMath.withoutStamps(localFields))) {
                return false;
            }
            Snapshot created = store.readFresh(kind, id);
            if (created != null) {
                baselines.put(id, new HashMap<>(created.fields()));
            }
            return true;
        }
        Map<String, String> base = baselines.getOrDefault(id, Map.of());
        if (CrossServerMath.mergeIsNoop(base, localFields, snap.fields())) {
            baselines.put(id, new HashMap<>(snap.fields()));
            return true;
        }
        MutateResult r = store.mutate(kind, id,
                fresh -> CrossServerMath.mergeFields(base, localFields, fresh));
        if (r == MutateResult.OK) {
            Snapshot after = store.readFresh(kind, id);
            if (after != null) {
                baselines.put(id, new HashMap<>(after.fields()));
            }
            return true;
        }
        if (r == MutateResult.CONFLICT_REFUSED && logger != null) {
            logger.warning("ArgutusCompanies cross-server: write-through for " + kind + " " + id
                    + " refused twice (record changed under us); the local change will retry"
                    + " on the next save.");
        }
        return false;
    }

    /** True when the local entity state differs from the baseline (unsynced changes). */
    public boolean companyDirty(UUID id, Map<String, String> localFields) {
        return !CrossServerMath.withoutStamps(localFields)
                .equals(CrossServerMath.withoutStamps(companyBaseline(id)));
    }

    public boolean listingDirty(UUID id, Map<String, String> localFields) {
        return !CrossServerMath.withoutStamps(localFields)
                .equals(CrossServerMath.withoutStamps(listingBaseline(id)));
    }

    // ---------- reconciliation views (20.10, L7) ----------

    /** Ids the shared book currently holds for companies. */
    public Set<UUID> sharedCompanyIds() {
        return store == null ? Set.of() : Set.copyOf(store.recordIds(Kind.COMPANY));
    }

    public Set<UUID> sharedListingIds() {
        return store == null ? Set.of() : Set.copyOf(store.recordIds(Kind.LISTING));
    }

    public Snapshot freshCompany(UUID id) {
        return store == null ? null : store.readFresh(Kind.COMPANY, id);
    }

    public Snapshot freshListing(UUID id) {
        return store == null ? null : store.readFresh(Kind.LISTING, id);
    }
}
