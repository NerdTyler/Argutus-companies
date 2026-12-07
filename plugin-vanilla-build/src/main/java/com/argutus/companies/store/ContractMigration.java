package com.argutus.companies.store;

import com.argutus.companies.logic.RecordCodec;
import com.argutus.companies.model.Contract;

import java.util.List;
import java.util.logging.Logger;

/**
 * SPEC section 22.1 (1.3.19): the one-time contracts.yml -> shard
 * migration, run on the first 1.3.19 boot with the shared book
 * available. Each server migrates ITS OWN local board: a local
 * contract whose id has no shard yet is created in the shared book
 * (stamped with this server as its origin when it carries none -
 * a local board only ever held this server's postings and the
 * hook-posted contracts this server's Director inserted); a local
 * contract whose id is ALREADY sharded is dropped - the shard wins,
 * and the collision is logged. Contract ids are random UUIDs, so a
 * collision means the same contract reached both boards (a
 * hook-posted record carried across), never two different jobs.
 *
 * The caller empties the local file only when nothing failed
 * (CompanyStore.clearContracts): a failed install keeps its local
 * copy and the migration retries on the next boot.
 */
public final class ContractMigration {

    private ContractMigration() {
    }

    public record Result(int created, int collisions, int failed) {
    }

    public static Result migrate(SharedRecordStore shared, List<Contract> local, Logger logger) {
        int created = 0, collisions = 0, failed = 0;
        for (Contract ct : local) {
            if (ct.originServer() == null || ct.originServer().isBlank()) {
                ct.setOriginServer(shared.serverId());
            }
            if (shared.readFresh(SharedRecordStore.Kind.CONTRACT, ct.id()) != null) {
                collisions++;
                logger.info("ArgutusCompanies cross-server: contract " + ct.id()
                        + " is already in the shared book - the shared record wins,"
                        + " the local copy is dropped (section 22 migration).");
                continue;
            }
            if (shared.create(SharedRecordStore.Kind.CONTRACT, ct.id(),
                    RecordCodec.encodeContract(ct))) {
                created++;
            } else if (shared.readFresh(SharedRecordStore.Kind.CONTRACT, ct.id()) != null) {
                // The peer installed it between the check and the create.
                collisions++;
                logger.info("ArgutusCompanies cross-server: contract " + ct.id()
                        + " was installed by the peer during migration - the shared record wins.");
            } else {
                failed++;
                logger.warning("ArgutusCompanies cross-server: contract " + ct.id()
                        + " could not be installed into the shared book; it stays local"
                        + " and migration retries on the next boot.");
            }
        }
        return new Result(created, collisions, failed);
    }
}
