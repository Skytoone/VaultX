package net.milkbowl.vault.economy.service;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Reads and caches per-currency economic boundaries from {@code config.yml}:
 * {@code economy.starting-balance}, {@code economy.max-balance}, and {@code economy.min-balance}.
 */
public class EconomyLimitsConfig {

    private final Plugin plugin;
    private volatile Map<String, Double> startingBalances = Collections.emptyMap();
    private volatile Map<String, Double> maxBalances = Collections.emptyMap();
    private volatile Map<String, Double> minBalances = Collections.emptyMap();

    public EconomyLimitsConfig(Plugin plugin) {
        this.plugin = plugin;
        reload();
    }

    public final void reload() {
        FileConfiguration cfg = (plugin != null) ? plugin.getConfig() : null;
        if (cfg == null) {
            this.startingBalances = Collections.emptyMap();
            this.maxBalances = Collections.emptyMap();
            this.minBalances = Collections.emptyMap();
            return;
        }
        this.startingBalances = parseLimitMap(cfg, "economy.starting-balance", true);
        this.maxBalances = parseLimitMap(cfg, "economy.max-balance", false);
        this.minBalances = parseMinLimitMap(cfg, "economy.min-balance");
    }

    private static Map<String, Double> parseLimitMap(FileConfiguration cfg, String path, boolean positiveOnly) {
        Object raw = cfg.get(path);
        if (raw == null) {
            return Collections.emptyMap();
        }
        Map<String, Double> result = new LinkedHashMap<>();
        if (raw instanceof ConfigurationSection section) {
            for (String key : section.getKeys(false)) {
                double val = section.getDouble(key, 0.0);
                if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                    double clamped = Math.max(0.0, val);
                    if (!positiveOnly || clamped > 0.0) {
                        result.put(key.toLowerCase(Locale.ROOT), clamped);
                    }
                }
            }
        } else if (raw instanceof Number num) {
            double val = num.doubleValue();
            if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                double clamped = Math.max(0.0, val);
                if (!positiveOnly || clamped > 0.0) {
                    result.put("default", clamped);
                }
            }
        }
        return result.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(result);
    }

    private static Map<String, Double> parseMinLimitMap(FileConfiguration cfg, String path) {
        Object raw = cfg.get(path);
        if (raw == null) {
            return Collections.emptyMap();
        }
        Map<String, Double> result = new LinkedHashMap<>();
        if (raw instanceof ConfigurationSection section) {
            for (String key : section.getKeys(false)) {
                double val = section.getDouble(key, 0.0);
                if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                    result.put(key.toLowerCase(Locale.ROOT), Math.min(0.0, val));
                }
            }
        } else if (raw instanceof Number num) {
            double val = num.doubleValue();
            if (!Double.isNaN(val) && !Double.isInfinite(val)) {
                result.put("default", Math.min(0.0, val));
            }
        }
        return result.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(result);
    }

    private static String normalizeCurrency(String currency) {
        return (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase(Locale.ROOT);
    }

    public double getStartingBalance(String currency) {
        return Math.max(0.0, startingBalances.getOrDefault(normalizeCurrency(currency), 0.0));
    }

    public Map<String, Double> getAllStartingBalances() {
        return startingBalances;
    }

    public boolean hasAnyStartingBalance() {
        return !startingBalances.isEmpty();
    }

    /**
     * Returns the configured max balance cap for {@code currency}, or {@code 0.0} when unlimited.
     */
    public double getMaxBalance(String currency) {
        return Math.max(0.0, maxBalances.getOrDefault(normalizeCurrency(currency), 0.0));
    }

    /**
     * Returns the minimum allowed balance (0.0 or negative overdraft limit).
     */
    public double getMinBalance(String currency) {
        return Math.min(0.0, minBalances.getOrDefault(normalizeCurrency(currency), 0.0));
    }
}
