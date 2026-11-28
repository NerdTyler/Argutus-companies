package com.argutus.companies.hook;

import com.argutus.companies.logic.BankMath;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;

import java.util.logging.Logger;

/**
 * Faith doctrine hook (SPEC section 18.10). Faith speaks FIRST on
 * usury. The doctrine itself is Faith's to populate; this chapter
 * defines only the hook and the three stances. Resolution order:
 * config override (banking.faith.* - the standing route until a Faith
 * plugin publishes its API) -> reflective ArgutusFaith plugin probe
 * (usuryStance(String governmentId) if it ever appears) -> PERMITTED.
 */
public final class FaithHook {

    private final Logger logger;
    private final FileConfiguration config;

    public FaithHook(Logger logger, FileConfiguration config) {
        this.logger = logger;
        this.config = config;
    }

    public BankMath.UsuryStance usuryStance(String governmentId) {
        String override = config.getString("banking.faith.usury-stance", "PERMITTED");
        if (override != null && !override.isBlank()) {
            try {
                return BankMath.UsuryStance.valueOf(override.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                logger.warning("Bad banking.faith.usury-stance '" + override + "' - treating as PERMITTED.");
            }
        }
        Plugin faith = Bukkit.getPluginManager().getPlugin("ArgutusFaith");
        if (faith != null) {
            try {
                Object result = faith.getClass().getMethod("usuryStance", String.class)
                        .invoke(faith, governmentId);
                if (result != null) {
                    return BankMath.UsuryStance.valueOf(result.toString().toUpperCase());
                }
            } catch (ReflectiveOperationException | IllegalArgumentException ignored) {
                // Faith plugin present without the doctrine API: PERMITTED.
            }
        }
        return BankMath.UsuryStance.PERMITTED;
    }

    public double faithCapPerDay() {
        return config.getDouble("banking.faith.cap-per-day", 0.005);
    }
}
