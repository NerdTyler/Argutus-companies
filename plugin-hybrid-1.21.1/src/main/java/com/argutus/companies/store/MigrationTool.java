package com.argutus.companies.store;

import com.argutus.companies.logic.MigrationMerger;
import com.argutus.companies.logic.RecordCodec;
import com.argutus.companies.model.Company;
import com.argutus.companies.model.MarketListing;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * SPEC section 20.8: the OFFLINE merge driver. Run with BOTH
 * servers stopped, against the two plugin data folders:
 *
 *   java -cp ArgutusCompanies.jar com.argutus.companies.store.MigrationTool \
 *       <hybridDataDir> <vanillaDataDir> <sharedDir> <reportFile> [--install]
 *
 * Without --install it ONLY prints the merge report (collisions,
 * totals before/after, zero-loss verification) and writes it to
 * the report file - nothing installs. With --install and a clean
 * (non-halted, zero-loss) report it writes the shared records and
 * each server's companies-local.yml. A CEO collision or a failed
 * zero-loss check HALTS: the report says so and nothing installs
 * even with --install (J8). The live merge runs in the deploy
 * window, never from the plugin's enable path.
 */
public final class MigrationTool {

    private MigrationTool() {
    }

    public static MigrationMerger.Result run(File hybridData, File vanillaData, Path sharedDir,
                                             Path reportFile, boolean install, Logger logger) throws IOException {
        CompanyStore hybridStore = new CompanyStore(hybridData, logger);
        CompanyStore vanillaStore = new CompanyStore(vanillaData, logger);
        MarketStore hybridMarket = new MarketStore(hybridData, logger);
        MarketStore vanillaMarket = new MarketStore(vanillaData, logger);
        List<Company> hybridCompanies = hybridStore.loadCompanies();
        List<Company> vanillaCompanies = vanillaStore.loadCompanies();
        Map<UUID, MarketListing> hybridListings = byId(hybridMarket.loadAll());
        Map<UUID, MarketListing> vanillaListings = byId(vanillaMarket.loadAll());

        // Home faction (20.5): the faction owning the HQ claim's
        // territory on the origin server = the HQ claim's landlord.
        Map<UUID, UUID> homeFaction = new HashMap<>();
        for (Company co : hybridCompanies) {
            putHome(co, homeFaction);
        }
        for (Company co : vanillaCompanies) {
            putHome(co, homeFaction);
        }

        MigrationMerger.Result result = MigrationMerger.merge(
                hybridCompanies, vanillaCompanies, hybridListings, vanillaListings, homeFaction);

        String report = result.report();
        System.out.println(report);
        if (reportFile != null) {
            Files.createDirectories(reportFile.toAbsolutePath().getParent());
            Files.writeString(reportFile, report + "\n", StandardCharsets.UTF_8);
        }
        if (!install) {
            System.out.println("Report only - nothing installed (pass --install to install a clean merge).");
            return result;
        }
        if (result.halted) {
            System.out.println("Merge HALTED - nothing installed.");
            return result;
        }
        SharedRecordStore shared = new SharedRecordStore(sharedDir, "migration", 30, logger);
        for (Company co : result.companies) {
            if (!shared.create(SharedRecordStore.Kind.COMPANY, co.id(), RecordCodec.encodeCompany(co))) {
                throw new IOException("shared company create failed for " + co.id());
            }
        }
        for (MarketListing l : result.listings.values()) {
            if (!shared.create(SharedRecordStore.Kind.LISTING, l.companyId(), RecordCodec.encodeListing(l))) {
                throw new IOException("shared listing create failed for " + l.companyId());
            }
        }
        writeLocal(new File(hybridData, "companies-local.yml"), result.localByServer.getOrDefault("hybrid", List.of()));
        writeLocal(new File(vanillaData, "companies-local.yml"), result.localByServer.getOrDefault("vanilla", List.of()));
        System.out.println("Installed: " + result.companies.size() + " company records, "
                + result.listings.size() + " listing records into " + sharedDir);
        return result;
    }

    private static void putHome(Company co, Map<UUID, UUID> homeFaction) {
        if (co.hqKey() != null) {
            UUID landlord = co.claimLandlords().get(co.hqKey());
            if (landlord != null) {
                homeFaction.put(co.id(), landlord);
            }
        }
    }

    private static Map<UUID, MarketListing> byId(List<MarketListing> listings) {
        Map<UUID, MarketListing> out = new HashMap<>();
        listings.forEach(l -> out.put(l.companyId(), l));
        return out;
    }

    private static void writeLocal(File file, List<Map<String, String>> slices) throws IOException {
        YamlConfiguration yml = new YamlConfiguration();
        for (Map<String, String> slice : slices) {
            String base = "companies." + slice.get("id") + ".";
            slice.forEach((k, v) -> {
                if (!k.equals("id")) {
                    yml.set(base + k, v);
                }
            });
        }
        CompanyStore.saveAtomic(file, yml);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: MigrationTool <hybridDataDir> <vanillaDataDir> <sharedDir> <reportFile> [--install]");
            System.exit(2);
        }
        boolean install = args.length > 4 && "--install".equals(args[4]);
        Logger logger = Logger.getLogger("ArgutusCompaniesMigration");
        MigrationMerger.Result r = run(new File(args[0]), new File(args[1]), Path.of(args[2]),
                Path.of(args[3]), install, logger);
        System.exit(r.halted ? 1 : 0);
    }
}
