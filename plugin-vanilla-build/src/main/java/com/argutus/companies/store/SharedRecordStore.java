package com.argutus.companies.store;

import com.argutus.companies.logic.CrossServerMath;
import com.argutus.companies.logic.RecordCodec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * SPEC section 20.3: the shared directory, Shard-and-Refresh.
 * One file per record ({@code companies/<uuid>.yml},
 * {@code listings/<uuid>.yml}, {@code contracts/<uuid>.yml} since
 * 1.3.19 / section 22) plus the journal, payout-intent,
 * payout-claim, structural-intent and close-claim files of 20.6/20.7. Records are
 * the flat maps of logic/RecordCodec, serialized as sorted
 * {@code key<tab>value} lines - byte-stable for a given map.
 *
 * Discipline (spine rules 1-5): reads are always fresh from disk;
 * writes are temp-file + atomic rename under a per-record lock
 * directory; every mutation is revision-checked and retries
 * exactly once on mismatch before refusing honestly; a corrupt
 * record is quarantined and reads as ABSENT (money is never
 * invented from a torn read, 20.10). Bukkit-free so the whole
 * spine is unit-testable against a temp directory standing in for
 * the bind mount - two store instances on one directory ARE the
 * two servers.
 */
public final class SharedRecordStore {

    public enum Kind {
        COMPANY("companies"), LISTING("listings"), CONTRACT("contracts");
        final String dir;

        Kind(String dir) {
            this.dir = dir;
        }
    }

    public enum MutateResult {
        OK, CONFLICT_REFUSED, MISSING, UNAVAILABLE
    }

    /** A fresh read: the record map plus its parsed spine stamps. */
    public record Snapshot(Map<String, String> fields, long revision, String writer) {
    }

    private final Path root;
    private final String serverId;
    private final int lockStaleSeconds;
    private final Logger logger;

    public SharedRecordStore(Path sharedDir, String serverId, int lockStaleSeconds, Logger logger) {
        this.root = sharedDir;
        this.serverId = serverId;
        this.lockStaleSeconds = Math.max(1, lockStaleSeconds);
        this.logger = logger;
    }

    public String serverId() {
        return serverId;
    }

    public Path root() {
        return root;
    }

    /** J12: the shared book exists only while the mount does. */
    public boolean available() {
        return root != null && Files.isDirectory(root);
    }

    private Path dir(String name) {
        return root.resolve(name);
    }

    private Path recordFile(Kind kind, UUID id) {
        return dir(kind.dir).resolve(id + ".yml");
    }

    // ---------- serialization (sorted, byte-stable) ----------

    static String serialize(Map<String, String> fields) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : new TreeMap<>(fields).entrySet()) {
            sb.append(escape(e.getKey())).append('\t').append(escape(e.getValue() == null ? "" : e.getValue())).append('\n');
        }
        return sb.toString();
    }

    static Map<String, String> parse(String text) {
        Map<String, String> out = new TreeMap<>();
        for (String line : text.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            int tab = line.indexOf('\t');
            if (tab < 0) {
                throw new IllegalArgumentException("record line without separator");
            }
            out.put(unescape(line.substring(0, tab)), unescape(line.substring(tab + 1)));
        }
        return out;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                switch (n) {
                    case 't' -> sb.append('\t');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    default -> sb.append(n);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private void writeAtomic(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp-" + serverId);
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---------- reads (spine rule 1: always fresh) ----------

    /**
     * Load one record fresh from disk. Missing file = null. A file
     * that fails to parse or lacks its spine stamps is quarantined
     * ({@code <uuid>.yml.corrupt-<stamp>}), logged SEVERE, and reads
     * as ABSENT (20.10).
     */
    public Snapshot readFresh(Kind kind, UUID id) {
        if (!available()) {
            return null;
        }
        Path file = recordFile(kind, id);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            Map<String, String> fields = parse(Files.readString(file, StandardCharsets.UTF_8));
            RecordCodec.requireStamps(fields);
            return new Snapshot(fields, RecordCodec.revisionOf(fields), fields.get("writer"));
        } catch (Exception e) {
            quarantine(file, e);
            return null;
        }
    }

    private void quarantine(Path file, Exception cause) {
        try {
            Path q = file.resolveSibling(file.getFileName() + ".corrupt-" + System.currentTimeMillis());
            Files.move(file, q, StandardCopyOption.REPLACE_EXISTING);
            logger.severe("ArgutusCompanies cross-server: quarantined corrupt shared record "
                    + file.getFileName() + " (" + cause.getMessage() + ") -> " + q.getFileName());
        } catch (IOException io) {
            logger.severe("ArgutusCompanies cross-server: corrupt shared record " + file.getFileName()
                    + " could not be quarantined: " + io.getMessage());
        }
    }

    /** Every record id of a kind currently in the shared directory. */
    public List<UUID> recordIds(Kind kind) {
        List<UUID> out = new ArrayList<>();
        Path d = dir(kind.dir);
        if (!Files.isDirectory(d)) {
            return out;
        }
        try (var stream = Files.list(d)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".yml")).forEach(p -> {
                String name = p.getFileName().toString();
                try {
                    out.add(UUID.fromString(name.substring(0, name.length() - 4)));
                } catch (IllegalArgumentException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
        out.sort(UUID::compareTo);
        return out;
    }

    // ---------- locks (spine rule 3, 20.10) ----------

    /** A held per-record lock; close releases it. */
    public final class Lock implements AutoCloseable {
        private final Path lockDir;
        private boolean held = true;

        private Lock(Path lockDir) {
            this.lockDir = lockDir;
        }

        @Override
        public void close() {
            if (held) {
                held = false;
                deleteTree(lockDir);
            }
        }
    }

    /**
     * Acquire a per-record lock directory. Returns null when a FRESH
     * lock is held by someone else. A lock older than the stale
     * timeout is stolen and the steal is logged with the dead lock's
     * writer + age (20.10). Correctness never rests on the stamp -
     * the revision check behind the lock is the real guard.
     */
    public Lock acquireLock(String lockName) {
        if (!available()) {
            return null;
        }
        Path lockDir = dir("locks").resolve(lockName + ".lock");
        try {
            Files.createDirectories(lockDir.getParent());
            try {
                Files.createDirectory(lockDir);
                stampLock(lockDir);
                return new Lock(lockDir);
            } catch (java.nio.file.FileAlreadyExistsException held) {
                long created = lockCreatedMs(lockDir);
                long now = System.currentTimeMillis();
                if (!CrossServerMath.lockStale(created, now, lockStaleSeconds)) {
                    return null;
                }
                String deadWriter = lockWriter(lockDir);
                logger.warning("ArgutusCompanies cross-server: stealing stale lock " + lockName
                        + " (writer " + deadWriter + ", age " + ((now - created) / 1000) + "s)");
                deleteTree(lockDir);
                Files.createDirectory(lockDir);
                stampLock(lockDir);
                return new Lock(lockDir);
            }
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: lock " + lockName + " failed: " + e.getMessage());
            return null;
        }
    }

    private void stampLock(Path lockDir) throws IOException {
        Files.writeString(lockDir.resolve("stamp"),
                serverId + "\n" + System.currentTimeMillis() + "\n", StandardCharsets.UTF_8);
    }

    private long lockCreatedMs(Path lockDir) {
        try {
            String[] lines = Files.readString(lockDir.resolve("stamp"), StandardCharsets.UTF_8).split("\n");
            return Long.parseLong(lines[1].trim());
        } catch (Exception e) {
            return 0; // an unstamped lock is as old as time: stealable
        }
    }

    private String lockWriter(Path lockDir) {
        try {
            return Files.readString(lockDir.resolve("stamp"), StandardCharsets.UTF_8).split("\n")[0].trim();
        } catch (Exception e) {
            return "?";
        }
    }

    private static void deleteTree(Path p) {
        try {
            if (Files.isDirectory(p)) {
                try (var s = Files.list(p)) {
                    s.forEach(child -> {
                        try {
                            Files.deleteIfExists(child);
                        } catch (IOException ignored) {
                        }
                    });
                }
            }
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    static String lockName(Kind kind, UUID id) {
        return kind.dir + "-" + id;
    }

    // ---------- writes (spine rules 2 + 3) ----------

    /** Create a record that must not exist yet (founding / migration install). */
    public boolean create(Kind kind, UUID id, Map<String, String> fields) {
        if (!available() || readFresh(kind, id) != null) {
            return false;
        }
        try (Lock lock = acquireLock(lockName(kind, id))) {
            if (lock == null || readFresh(kind, id) != null) {
                return false;
            }
            Map<String, String> out = new TreeMap<>(fields);
            out.put("revision", Long.toString(RecordCodec.revisionOf(out)));
            out.put("writer", serverId);
            writeAtomic(recordFile(kind, id), serialize(out));
            return true;
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: create " + id + " failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * The revision gate primitive (pin 2): write {@code fields} only
     * if the on-disk revision still equals {@code expectedRevision};
     * on success the record is stamped revision+1 and this server as
     * writer. A mismatch writes NOTHING and returns false. Caller
     * must hold the record lock.
     */
    public boolean tryWrite(Kind kind, UUID id, long expectedRevision, Map<String, String> fields) {
        Snapshot current = readFresh(kind, id);
        if (current == null || !CrossServerMath.revisionMatches(expectedRevision, current.revision())) {
            return false;
        }
        Map<String, String> out = new TreeMap<>(fields);
        out.put("revision", Long.toString(CrossServerMath.nextRevision(expectedRevision)));
        out.put("writer", serverId);
        try {
            writeAtomic(recordFile(kind, id), serialize(out));
            return true;
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: write " + id + " failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Read-fresh -> modify -> revision-checked write under the
     * per-record lock, retrying exactly once on a revision mismatch
     * (re-reading and re-applying the mutator), then refusing
     * honestly (spine rule 3). The mutator receives a mutable copy
     * of the fresh record and returns the new field map.
     */
    public MutateResult mutate(Kind kind, UUID id, Function<Map<String, String>, Map<String, String>> mutator) {
        if (!available()) {
            return MutateResult.UNAVAILABLE;
        }
        try (Lock lock = acquireLock(lockName(kind, id))) {
            if (lock == null) {
                return MutateResult.CONFLICT_REFUSED;
            }
            for (int attempt = 0; attempt <= CrossServerMath.REVISION_RETRIES; attempt++) {
                Snapshot fresh = readFresh(kind, id);
                if (fresh == null) {
                    return MutateResult.MISSING;
                }
                Map<String, String> next = mutator.apply(new TreeMap<>(fresh.fields()));
                if (next == null) {
                    return MutateResult.CONFLICT_REFUSED; // mutator refused (e.g. insufficient funds)
                }
                if (tryWrite(kind, id, fresh.revision(), next)) {
                    return MutateResult.OK;
                }
            }
            return MutateResult.CONFLICT_REFUSED;
        }
    }

    /** Delete a record outright (dissolution cleanup by the owner). */
    public boolean delete(Kind kind, UUID id) {
        try (Lock lock = acquireLock(lockName(kind, id))) {
            if (lock == null) {
                return false;
            }
            return Files.deleteIfExists(recordFile(kind, id));
        } catch (IOException e) {
            return false;
        }
    }

    // ---------- two-record trades + the journal (20.6.2 / 20.6.3, J11) ----------

    /**
     * The unified trade write protocol: lock company then listing
     * (the canonical order), re-read both fresh, write the journal,
     * write both records, mark the journal committed by deleting it.
     * Either mutator returning null aborts before anything is
     * written. {@code treasuryDelta} is recorded in the journal so a
     * crash between the two writes can be rolled forward exactly
     * once (the journal keys on target revisions, never on blind
     * re-application).
     */
    public MutateResult transactPair(UUID companyId,
                                     Function<Map<String, String>, Map<String, String>> companyMutator,
                                     Function<Map<String, String>, Map<String, String>> listingMutator,
                                     double treasuryDelta) {
        if (!available()) {
            return MutateResult.UNAVAILABLE;
        }
        List<String> order = CrossServerMath.tradeLockOrder(companyId);
        try (Lock companyLock = acquireLock(order.get(0));
             Lock listingLock = acquireLock(order.get(1))) {
            if (companyLock == null || listingLock == null) {
                return MutateResult.CONFLICT_REFUSED;
            }
            Snapshot co = readFresh(Kind.COMPANY, companyId);
            Snapshot li = readFresh(Kind.LISTING, companyId);
            if (co == null || li == null) {
                return MutateResult.MISSING;
            }
            Map<String, String> nextCo = companyMutator.apply(new TreeMap<>(co.fields()));
            Map<String, String> nextLi = listingMutator.apply(new TreeMap<>(li.fields()));
            if (nextCo == null || nextLi == null) {
                return MutateResult.CONFLICT_REFUSED;
            }
            UUID tx = UUID.randomUUID();
            Map<String, String> journal = new TreeMap<>();
            journal.put("company", companyId.toString());
            journal.put("company-revision-after", Long.toString(co.revision() + 1));
            journal.put("listing-revision-after", Long.toString(li.revision() + 1));
            journal.put("treasury-delta", Double.toString(treasuryDelta));
            journal.put("writer", serverId);
            try {
                writeAtomic(dir("journal").resolve(tx + ".yml"), serialize(journal));
            } catch (IOException e) {
                return MutateResult.UNAVAILABLE;
            }
            // Listing first, company second (20.6.3): a crash between
            // the two leaves the listing applied and the company not,
            // which recovery rolls forward by the journaled delta.
            boolean liOk = tryWrite(Kind.LISTING, companyId, li.revision(), nextLi);
            boolean coOk = tryWrite(Kind.COMPANY, companyId, co.revision(), nextCo);
            if (coOk && liOk) {
                deleteJournal(tx);
                return MutateResult.OK;
            }
            // A partial write stays journaled: recovery rolls it forward.
            return MutateResult.CONFLICT_REFUSED;
        }
    }

    private void deleteJournal(UUID tx) {
        try {
            Files.deleteIfExists(dir("journal").resolve(tx + ".yml"));
        } catch (IOException ignored) {
        }
    }

    public List<UUID> journalIds() {
        return listYml(dir("journal"));
    }

    public Map<String, String> readJournal(UUID tx) {
        Path f = dir("journal").resolve(tx + ".yml");
        try {
            return Files.exists(f) ? parse(Files.readString(f, StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Journal recovery (20.6.3), run on enable and before any close:
     * both target revisions on disk = committed (delete); only the
     * listing applied = roll the company treasury delta forward
     * under the revision gate (idempotent - a re-run sees the
     * committed state and just deletes); neither applied = discard.
     * Returns {deleted, rolledForward, discarded}.
     */
    public int[] recoverJournals() {
        int deleted = 0, rolled = 0, discarded = 0;
        for (UUID tx : journalIds()) {
            Map<String, String> j = readJournal(tx);
            if (j == null) {
                continue;
            }
            UUID companyId = UUID.fromString(j.get("company"));
            long coAfter = Long.parseLong(j.get("company-revision-after"));
            long liAfter = Long.parseLong(j.get("listing-revision-after"));
            Snapshot co = readFresh(Kind.COMPANY, companyId);
            Snapshot li = readFresh(Kind.LISTING, companyId);
            long coNow = co == null ? -1 : co.revision();
            long liNow = li == null ? -1 : li.revision();
            switch (CrossServerMath.journalDecision(liNow, coNow, liAfter, coAfter)) {
                case DELETE_COMMITTED -> {
                    deleteJournal(tx);
                    deleted++;
                }
                case ROLL_FORWARD -> {
                    double delta = Double.parseDouble(j.getOrDefault("treasury-delta", "0"));
                    MutateResult r = mutate(Kind.COMPANY, companyId, fields -> {
                        double t = Double.parseDouble(fields.getOrDefault("treasury", "0"));
                        fields.put("treasury", Double.toString(Math.max(0, t + delta)));
                        return fields;
                    });
                    if (r == MutateResult.OK) {
                        deleteJournal(tx);
                        rolled++;
                    }
                }
                case DISCARD -> {
                    deleteJournal(tx);
                    discarded++;
                }
            }
        }
        return new int[]{deleted, rolled, discarded};
    }

    // ---------- payout + structural intents (20.6.4 / 20.4) ----------

    /** Write a payout intent into the HOME server's inbox. The intent
     *  UUID is the payment's identity: a drain pays only while the
     *  intent file still exists, and the delete is the commit. */
    public UUID writePayoutIntent(String homeServer, Map<String, String> intent) {
        UUID id = UUID.randomUUID();
        Map<String, String> out = new TreeMap<>(intent);
        out.put("intent", id.toString());
        try {
            writeAtomic(dir("payouts").resolve(homeServer).resolve(id + ".yml"), serialize(out));
            return id;
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: payout intent failed: " + e.getMessage());
            return null;
        }
    }

    public List<UUID> payoutIntentIds(String homeServer) {
        return listYml(dir("payouts").resolve(homeServer));
    }

    public Map<String, String> readPayoutIntent(String homeServer, UUID id) {
        Path f = dir("payouts").resolve(homeServer).resolve(id + ".yml");
        try {
            return Files.exists(f) ? parse(Files.readString(f, StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean deletePayoutIntent(String homeServer, UUID id) {
        try {
            return Files.deleteIfExists(dir("payouts").resolve(homeServer).resolve(id + ".yml"));
        } catch (IOException e) {
            return false;
        }
    }

    /** Write an intent under a KNOWN uuid (claim release, 20.6.4
     *  S2): the uuid is the payment's identity (20.10), so a
     *  restored intent keeps the id it was claimed under. */
    public boolean writePayoutIntent(String homeServer, UUID id, Map<String, String> intent) {
        Map<String, String> out = new TreeMap<>(intent);
        out.put("intent", id.toString());
        try {
            writeAtomic(dir("payouts").resolve(homeServer).resolve(id + ".yml"), serialize(out));
            return true;
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: payout intent restore failed: " + e.getMessage());
            return false;
        }
    }

    // ---------- payout claims (20.6.4 crash safety, S2) ----------

    private Path claimFile(String homeServer, UUID id) {
        return dir("payout-claims").resolve(homeServer).resolve(id + ".yml");
    }

    /**
     * Claim one inbox intent for payment (S2): the obligation is
     * JOURNALED first - the claim file carries the full intent
     * payload plus the payer-side fields the drainer read at claim
     * time (balance-before) - and only then is the intent deleted:
     * the delete is the commit (20.6.4). From the commit on, the
     * payment lives ONLY in the claim until it settles, so a crash
     * anywhere in the drain leaves exactly one recoverable
     * obligation. Returns false - intent untouched - when the
     * intent is gone, a claim already exists (a crashed drain owns
     * it; recovery settles it), or the journal write fails; when
     * the intent delete fails the claim is rolled back.
     */
    public boolean claimPayoutIntent(String homeServer, UUID id, Map<String, String> claim) {
        Path claimPath = claimFile(homeServer, id);
        if (Files.exists(claimPath) || readPayoutIntent(homeServer, id) == null) {
            return false;
        }
        Map<String, String> out = new TreeMap<>(claim);
        out.put("intent", id.toString());
        out.put("claimed-by", serverId);
        out.put("claimed-at", Long.toString(System.currentTimeMillis()));
        try {
            writeAtomic(claimPath, serialize(out));
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: payout claim failed: " + e.getMessage());
            return false;
        }
        if (!deletePayoutIntent(homeServer, id)) {
            deletePayoutClaim(homeServer, id);
            return false;
        }
        return true;
    }

    public List<UUID> payoutClaimIds(String homeServer) {
        return listYml(dir("payout-claims").resolve(homeServer));
    }

    public Map<String, String> readPayoutClaim(String homeServer, UUID id) {
        Path f = claimFile(homeServer, id);
        try {
            return Files.exists(f) ? parse(Files.readString(f, StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Settle a claim WITHOUT (re)paying: the payment is proven to
     *  have landed, or the claim was stale. Removes the claim file. */
    public boolean deletePayoutClaim(String homeServer, UUID id) {
        try {
            return Files.deleteIfExists(claimFile(homeServer, id));
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Release a claim after a FAILED payment (20.6.4: money waits,
     * it never evaporates): the intent is restored into the inbox
     * under its ORIGINAL uuid - the payment's identity (20.10) -
     * rebuilt from the claim payload minus the claim-only fields,
     * and only then is the claim deleted. If the restore write
     * fails the claim stays: the obligation is never dropped.
     */
    public boolean releasePayoutClaim(String homeServer, UUID id) {
        Map<String, String> claim = readPayoutClaim(homeServer, id);
        if (claim == null) {
            return false;
        }
        Map<String, String> intent = new TreeMap<>(claim);
        intent.remove("claimed-by");
        intent.remove("claimed-at");
        intent.remove("balance-before");
        if (!writePayoutIntent(homeServer, id, intent)) {
            return false;
        }
        deletePayoutClaim(homeServer, id);
        return true;
    }

    /** File a structural intent for the owner server to execute (20.4). */
    public UUID writeStructuralIntent(Map<String, String> intent) {
        UUID id = UUID.randomUUID();
        Map<String, String> out = new TreeMap<>(intent);
        out.put("intent", id.toString());
        out.put("filed-by", serverId);
        out.put("filed-at", Long.toString(System.currentTimeMillis()));
        try {
            writeAtomic(dir("structural").resolve(id + ".yml"), serialize(out));
            return id;
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: structural intent failed: " + e.getMessage());
            return null;
        }
    }

    public List<UUID> structuralIntentIds() {
        return listYml(dir("structural"));
    }

    public Map<String, String> readStructuralIntent(UUID id) {
        Path f = dir("structural").resolve(id + ".yml");
        try {
            return Files.exists(f) ? parse(Files.readString(f, StandardCharsets.UTF_8)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    public boolean deleteStructuralIntent(UUID id) {
        try {
            return Files.deleteIfExists(dir("structural").resolve(id + ".yml"));
        } catch (IOException e) {
            return false;
        }
    }

    private List<UUID> listYml(Path d) {
        List<UUID> out = new ArrayList<>();
        if (!Files.isDirectory(d)) {
            return out;
        }
        try (var stream = Files.list(d)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".yml")).forEach(p -> {
                String name = p.getFileName().toString();
                try {
                    out.add(UUID.fromString(name.substring(0, name.length() - 4)));
                } catch (IllegalArgumentException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
        out.sort(UUID::compareTo);
        return out;
    }

    // ---------- the one close: claim file (20.7, J5) ----------

    public enum ClaimResult {
        CLAIMED, ALREADY_MINE, CLAIMED_BY_OTHER, DONE, STOLEN
    }

    /**
     * Claim today's close by atomic create-if-absent - the filesystem
     * is the arbiter, so two runners can never both win. A CLAIMED
     * file older than the grace is stolen (and logged); DONE is
     * terminal.
     */
    public ClaimResult claimClose(String date, long nowMs, long graceMinutes) {
        if (!available()) {
            return ClaimResult.CLAIMED_BY_OTHER;
        }
        Path file = dir("close").resolve(date + ".yml");
        try {
            Files.createDirectories(file.getParent());
            Map<String, String> claim = new TreeMap<>();
            claim.put("state", "CLAIMED");
            claim.put("owner", serverId);
            claim.put("claimed-at", Long.toString(nowMs));
            try {
                Files.writeString(file, serialize(claim), StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE_NEW);
                return ClaimResult.CLAIMED;
            } catch (java.nio.file.FileAlreadyExistsException exists) {
                Map<String, String> current = parse(Files.readString(file, StandardCharsets.UTF_8));
                if ("DONE".equals(current.get("state"))) {
                    return ClaimResult.DONE;
                }
                if (serverId.equals(current.get("owner"))) {
                    return ClaimResult.ALREADY_MINE;
                }
                long claimedAt = Long.parseLong(current.getOrDefault("claimed-at", "0"));
                long ageMinutes = (nowMs - claimedAt) / 60000L;
                if (CrossServerMath.closeAction(false, "CLAIMED", ageMinutes, graceMinutes)
                        == CrossServerMath.CloseAction.STEAL_AND_RUN) {
                    logger.warning("ArgutusCompanies cross-server: stealing stale close claim for "
                            + date + " from " + current.get("owner") + " (age " + ageMinutes + "m)");
                    writeAtomic(file, serialize(claim));
                    return ClaimResult.STOLEN;
                }
                return ClaimResult.CLAIMED_BY_OTHER;
            }
        } catch (IOException e) {
            logger.warning("ArgutusCompanies cross-server: close claim failed: " + e.getMessage());
            return ClaimResult.CLAIMED_BY_OTHER;
        }
    }

    /** Stamp the close DONE with its summary; only the claim owner may. */
    public boolean completeClose(String date, String summary) {
        Path file = dir("close").resolve(date + ".yml");
        try {
            Map<String, String> current = parse(Files.readString(file, StandardCharsets.UTF_8));
            if (!serverId.equals(current.get("owner")) || "DONE".equals(current.get("state"))) {
                return false;
            }
            current.put("state", "DONE");
            current.put("summary", summary == null ? "" : summary);
            current.put("completed-at", Long.toString(System.currentTimeMillis()));
            writeAtomic(file, serialize(current));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String closeState(String date) {
        Path file = dir("close").resolve(date + ".yml");
        try {
            if (!Files.exists(file)) {
                return "NONE";
            }
            return parse(Files.readString(file, StandardCharsets.UTF_8)).getOrDefault("state", "CLAIMED");
        } catch (Exception e) {
            return "NONE";
        }
    }
}
