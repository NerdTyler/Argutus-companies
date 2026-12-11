package com.argutus.companies;

import com.argutus.companies.command.CompanyCommand;
import com.argutus.companies.gui.Menus;
import com.argutus.companies.gui.Prompts;
import com.argutus.companies.hook.BlueMapHook;
import com.argutus.companies.hook.CoreHook;
import com.argutus.companies.hook.FactionsHook;
import com.argutus.companies.hook.NpcsHook;
import com.argutus.companies.listener.DeliveryChestListener;
import com.argutus.companies.listener.PerksListener;
import com.argutus.companies.listener.ProtectionListener;
import com.argutus.companies.listener.WorkListener;
import com.argutus.companies.model.Company;
import com.argutus.companies.store.BankStore;
import com.argutus.companies.store.CompanyStore;
import com.argutus.companies.store.MarketStore;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ArgutusCompanies: companies as a parallel layer to ArgutusFactions -
 * CEO/board/employees, chunk claims with tenancy inside faction land,
 * Vault treasuries, payday wages, board pushouts, contracts with escrow,
 * the 11-government climate layer, strikes, debt takeovers and corporate
 * espionage (SPEC.md, all phases).
 */
public final class ArgutusCompanies extends JavaPlugin {

    private CompanyManager manager;
    private BankManager bankManager;
    private MarketManager marketManager;
    private BlueMapHook blueMapHook;
    private Menus menus;
    private Prompts prompts;

    @Override
    public void onEnable() {
        saveDefaultConfig();

        Economy economy = null;
        RegisteredServiceProvider<Economy> rsp = getServer().getServicesManager().getRegistration(Economy.class);
        if (rsp != null) {
            economy = rsp.getProvider();
        }
        if (economy == null) {
            getLogger().severe("Vault economy provider not found - ArgutusCompanies cannot run money systems. Disabling.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getLogger().info("Vault economy hooked: " + economy.getName());

        CompanyStore store = new CompanyStore(getDataFolder(), getLogger());
        manager = new CompanyManager(this, store);
        manager.setEconomy(economy);
        manager.setFactionsHook(new FactionsHook(getLogger()));
        manager.setCoreHook(new CoreHook(getLogger()));
        // Cross-server spine (SPEC section 20): set BEFORE load so the
        // shared records are the book the managers boot from.
        if (!setupCrossServer()) {
            return;
        }
        manager.load();
        bankManager = new BankManager(this, manager, new BankStore(getDataFolder(), getLogger()));
        bankManager.load();
        manager.setBank(bankManager);
        getLogger().info("Banking ledger loaded: " + bankManager.loans().size() + " loan(s), "
                + bankManager.applications().size() + " open application(s).");
        marketManager = new MarketManager(this, manager, new MarketStore(getDataFolder(), getLogger()));
        // One shared NPCs hook: the market's citizen rail (§19.15) and
        // the §71 company-gift record seam (1.3.14) resolve through it.
        NpcsHook npcsHook = new NpcsHook(getLogger());
        marketManager.setNpcsHook(npcsHook);
        bankManager.setNpcsHook(npcsHook); // SPEC 33: citizen deposit/panic legs ride the purse rail
        manager.setNpcsHook(npcsHook);
        marketManager.load();
        getLogger().info("Stock market registry loaded: " + marketManager.listings().size() + " listing record(s).");
        blueMapHook = new BlueMapHook(getLogger());
        getLogger().info("Loaded " + manager.companies().size() + " compan(ies), "
                + manager.contracts().size() + " open contract(s).");

        getServer().getPluginManager().registerEvents(new ProtectionListener(this), this);
        getServer().getPluginManager().registerEvents(new DeliveryChestListener(this), this);
        getServer().getPluginManager().registerEvents(new WorkListener(this), this);
        getServer().getPluginManager().registerEvents(new PerksListener(this), this);

        // GUI layer (SPEC section 13A): /company opens the hub; all
        // management flows run through menus over the same service layer.
        prompts = new Prompts(this);
        menus = new Menus(this, prompts);
        getServer().getPluginManager().registerEvents(prompts, this);
        getServer().getPluginManager().registerEvents(menus, this);

        CompanyCommand command = new CompanyCommand(this);
        if (getCommand("company") != null) {
            getCommand("company").setExecutor(command);
            getCommand("company").setTabCompleter(command);
        }
        if (getCommand("co") != null) {
            getCommand("co").setExecutor(command);
            getCommand("co").setTabCompleter(command);
        }

        // Minute tick: daily upkeep/payday, land maintenance, votes, contracts, audits.
        Bukkit.getScheduler().runTaskTimer(this, this::minuteTick, 1200L, 1200L);
        // Safety save every 10 minutes.
        Bukkit.getScheduler().runTaskTimer(this, () -> manager.save(), 12000L, 12000L);
        // BlueMap HQ markers refresh every 5 minutes.
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (blueMapHook != null && blueMapHook.available()) {
                blueMapHook.refresh(manager.companies().values());
            }
        }, 6000L, 6000L);

        getLogger().info("ArgutusCompanies enabled: companies, tenancy, contracts, government climate, strikes, takeovers, espionage.");
    }

    @Override
    public void onDisable() {
        if (manager != null) {
            for (Company co : manager.companies().values()) {
                manager.persistStorage(co);
            }
            manager.save();
        }
        if (bankManager != null) {
            bankManager.save();
        }
        if (marketManager != null) {
            marketManager.save();
        }
    }

    public CompanyManager manager() {
        return manager;
    }

    public BankManager bank() {
        return bankManager;
    }

    public MarketManager market() {
        return marketManager;
    }

    public Menus menus() {
        return menus;
    }

    public Prompts prompts() {
        return prompts;
    }

    /**
     * Section 20.12 setup. Disabled (the default, and the rollback
     * posture) = today's per-server books, bit-for-bit. Enabled
     * without a server-id or shared-dir REFUSES enable - a half-
     * configured unified book is worse than none. An enabled config
     * whose shared directory is not mounted starts DEGRADED (J12):
     * shared actions refuse, nothing falls back to a local book,
     * and the minute tick retries the mount without a restart.
     */
    private boolean setupCrossServer() {
        if (!getConfig().getBoolean("cross-server.enabled", false)) {
            return true;
        }
        String serverId = getConfig().getString("cross-server.server-id", "");
        String sharedDir = getConfig().getString("cross-server.shared-dir", "");
        if (serverId == null || serverId.isBlank() || sharedDir == null || sharedDir.isBlank()) {
            getLogger().severe("cross-server.enabled is true but cross-server.server-id / "
                    + "cross-server.shared-dir are not both set - refusing to enable (SPEC 20.12).");
            getServer().getPluginManager().disablePlugin(this);
            return false;
        }
        int stale = getConfig().getInt("cross-server.lock-stale-seconds", 30);
        com.argutus.companies.store.SharedRecordStore shared =
                new com.argutus.companies.store.SharedRecordStore(
                        java.nio.file.Path.of(sharedDir), serverId, stale, getLogger());
        boolean degraded = !shared.available();
        manager.setSharedStore(shared, degraded);
        if (degraded) {
            getLogger().severe("ArgutusCompanies cross-server: shared directory " + sharedDir
                    + " is NOT available - starting in local-only DEGRADED mode (shared actions refuse; "
                    + "no local fallback book is written). The mount is retried every minute.");
        } else {
            int[] recovered = shared.recoverJournals();
            getLogger().info("ArgutusCompanies cross-server: server-id=" + serverId
                    + ", shared book at " + sharedDir + " (journal recovery: "
                    + recovered[0] + " committed, " + recovered[1] + " rolled forward, "
                    + recovered[2] + " discarded).");
        }
        return true;
    }

    private void minuteTick() {
        // Cross-server degraded recovery (20.10): the mount may appear
        // without a restart; journal recovery runs before trading.
        if (manager.shared() != null && manager.crossServerDegraded() && manager.shared().available()) {
            manager.setSharedStore(manager.shared(), false);
            int[] recovered = manager.shared().recoverJournals();
            // The local copies are a stale read view (every shared
            // act refused while degraded): converge them on the book
            // before anything else runs.
            manager.resyncAfterRecovery();
            if (marketManager != null) {
                marketManager.resyncListingsAfterRecovery();
            }
            getLogger().info("ArgutusCompanies cross-server: shared directory recovered - degraded mode lifted "
                    + "(journal recovery: " + recovered[0] + " committed, " + recovered[1]
                    + " rolled forward, " + recovered[2] + " discarded).");
        }
        boolean degraded = manager.crossServerDegraded();
        if (manager.shared() != null && !degraded) {
            // Reconciliation (20.10, L7) FIRST: the local registries
            // converge on the shared book before any drain or cycle
            // judges them.
            manager.refreshSharedBooks();
            if (marketManager != null) {
                marketManager.refreshSharedListings();
            }
            manager.drainStructuralIntents();
        }
        if (marketManager != null) {
            marketManager.drainPayoutIntents();
        }
        manager.dailyTick();
        // Banking servicing rides the same 04:00 cycle, AFTER wages/upkeep
        // (SPEC 18.5: a loan never starves a payroll into a strike).
        // In degraded mode servicing waits: its legs move shared
        // treasuries and escrows (20.10).
        if (bankManager != null && !degraded) {
            bankManager.dailyTick();
        }
        // The market close rides last (SPEC 19.10): sample, dividends,
        // reprice, machine step - after wages and loan servicing.
        if (marketManager != null) {
            marketManager.dailyTick();
        }
        manager.landTick();
        manager.strikeTick();
        manager.contractTick();
        manager.govTick();
        for (Company co : manager.companies().values()) {
            if (co.pushoutActive() && manager.ownsCycle(co)) {
                // Pushout tallies are owner-run (20.7, J15); vote-time
                // calls from either server still resolve in the act.
                manager.checkPushout(co);
            }
        }
    }
}
