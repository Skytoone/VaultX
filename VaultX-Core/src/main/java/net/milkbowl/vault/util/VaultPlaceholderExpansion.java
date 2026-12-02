package net.milkbowl.vault.util;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.Bukkit;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;

public class VaultPlaceholderExpansion extends PlaceholderExpansion implements Listener {

    private final Plugin plugin;
    private volatile Economy cachedEconomy;
    private volatile java.util.Set<String> cachedCurrencies;
    private volatile long lastCurrenciesFetch;
    private final java.util.Map<String, java.util.List<net.milkbowl.vault.redis.VaultRedisManager.LeaderboardEntry>> cachedLeaderboards = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Map<String, Long> leaderboardLastRefresh = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> leaderboardRefreshing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static final ThreadLocal<java.text.DecimalFormat> FMT_2 = ThreadLocal.withInitial(() -> {
        java.text.DecimalFormatSymbols syms = new java.text.DecimalFormatSymbols(java.util.Locale.US);
        java.text.DecimalFormat df = new java.text.DecimalFormat("0.00", syms);
        df.setGroupingUsed(false);
        return df;
    });
    private static final ThreadLocal<java.text.DecimalFormat> FMT_4 = ThreadLocal.withInitial(() -> {
        java.text.DecimalFormatSymbols syms = new java.text.DecimalFormatSymbols(java.util.Locale.US);
        java.text.DecimalFormat df = new java.text.DecimalFormat("0.0000", syms);
        df.setGroupingUsed(false);
        return df;
    });

    private static String format2(double value) {
        return FMT_2.get().format(value);
    }

    private static String format4(double value) {
        return FMT_4.get().format(value);
    }

    public VaultPlaceholderExpansion(Plugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onServiceRegister(ServiceRegisterEvent event) {
        if (event.getProvider().getService().equals(Economy.class)) {
            cachedEconomy = null;
            cachedCurrencies = null;
        }
    }

    private Economy getEconomy() {
        if (cachedEconomy == null) {
            RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
            if (rsp != null) {
                cachedEconomy = rsp.getProvider();
            }
        }
        return cachedEconomy;
    }

    @Override
    public String getIdentifier() {
        return "vaultx";
    }

    @Override
    public String getAuthor() {
        return "SkyNex";
    }

    @Override
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        if (params == null) {
            return null;
        }

        Economy econ = getEconomy();
        if (econ == null) {
            return null;
        }

        String cleanParams = params;
        String lowerParams = params.toLowerCase(java.util.Locale.ROOT);
        if (lowerParams.startsWith("eco_")) {
            cleanParams = cleanParams.substring(4);
            lowerParams = lowerParams.substring(4);
        }

        // Fast path: balance / balance_formatted / balance_<currency> (most frequent placeholders)
        if (lowerParams.equals("balance")) {
            if (player == null) return "0.00";
            return format2(getBalanceFor(econ, player, "default"));
        }
        if (lowerParams.equals("balance_formatted")) {
            if (player == null) return econ.format(0.0);
            return econ.format(getBalanceFor(econ, player, "default"));
        }
        if (lowerParams.startsWith("balance_")) {
            String sub = cleanParams.substring(8);
            String lowerSub = lowerParams.substring(8);
            boolean isFormatted = lowerSub.startsWith("formatted_");
            String currency = isFormatted ? sub.substring(10) : sub;
            if (!isSupportedCurrency(econ, currency)) {
                return null;
            }
            if (player == null) {
                return isFormatted ? econ.format(0.0) : "0.00";
            }
            double balance = getBalanceFor(econ, player, currency);
            return isFormatted ? econ.format(balance) : format2(balance);
        }

        if (lowerParams.equals("version")) {
            return getVersion();
        }

        // %vaultx_symbol_<currency>%
        if (lowerParams.startsWith("symbol_")) {
            String currency = cleanParams.substring(7);
            net.milkbowl.vault.economy.OptimizedEconomy primary = net.milkbowl.vault.Vault.getPrimaryEconomy();
            if (primary != null && primary.getCurrencyService() != null) {
                return primary.getCurrencyService().getCurrencySymbol(currency);
            }
            return "$";
        }

        // %vaultx_multiplier_<currency>%
        if (lowerParams.startsWith("multiplier_")) {
            String currency = cleanParams.substring(11);
            net.milkbowl.vault.economy.OptimizedEconomy primary = net.milkbowl.vault.Vault.getPrimaryEconomy();
            if (primary != null && primary.getBoosterService() != null) {
                return format2(primary.getBoosterService().getGlobalMultiplier(currency));
            }
            return "1.00";
        }

        // %vaultx_dirty_money% / %vaultx_dirty_balance%
        if (lowerParams.equals("dirty_money") || lowerParams.equals("dirty_balance")) {
            if (player == null) return "0.00";
            if (net.milkbowl.vault.Vault.getBlackMarketAPI() != null) {
                return format2(net.milkbowl.vault.Vault.getBlackMarketAPI().getDirtyBalance(player));
            }
            return "0.00";
        }

        // %vaultx_stock_price_<commodity>%
        if (lowerParams.startsWith("stock_price_")) {
            String commodity = cleanParams.substring(12);
            if (net.milkbowl.vault.Vault.getStockAPI() != null) {
                return format2(net.milkbowl.vault.Vault.getStockAPI().getCommodityPrice(commodity));
            }
            return "0.00";
        }

        // %vaultx_credit_score%
        if (lowerParams.equals("credit_score")) {
            if (player == null) return "650";
            double bal = econ.getBalance(player);
            int score = Math.min(850, Math.max(300, 650 + (int) Math.min(200, bal / 1000.0)));
            return String.valueOf(score);
        }

        // %vaultx_crypto_balance_<crypto>%
        if (lowerParams.startsWith("crypto_balance_")) {
            if (player == null) return "0.0000";
            String cryptoName = cleanParams.substring(15);
            if (net.milkbowl.vault.Vault.getCryptoManager() != null) {
                double bal = net.milkbowl.vault.Vault.getCryptoManager().getCachedBalance(player.getUniqueId(), cryptoName);
                return format4(bal);
            }
            return "0.0000";
        }

        // format: top_name_<position>_<currency>
        // format: top_balance_<position>_<currency>
        // format: top_balance_formatted_<position>_<currency>
        if (cleanParams.startsWith("top_")) {
            return handleTopPlaceholder(econ, cleanParams);
        }

        if (cleanParams.startsWith("inflation_") || cleanParams.startsWith("dynamic_") || cleanParams.startsWith("money_supply") || cleanParams.startsWith("baseline_supply")) {
            String dpResult = handleDynamicPricingPlaceholder(econ, cleanParams);
            if (dpResult != null) {
                return dpResult;
            }
        }

        return null;
    }

    private boolean isSupportedCurrency(Economy econ, String currency) {
        if (currency == null) {
            return false;
        }
        if (currency.equalsIgnoreCase("default") || currency.isEmpty()) {
            return true;
        }
        if (econ instanceof MultiCurrencyEconomy) {
            long now = System.currentTimeMillis();
            if (cachedCurrencies == null || (now - lastCurrenciesFetch > 5000)) {
                java.util.List<String> list = ((MultiCurrencyEconomy) econ).getSupportedCurrencies();
                java.util.Set<String> set = new java.util.HashSet<>();
                if (list != null) {
                    for (String c : list) {
                        if (c != null) set.add(c.toLowerCase());
                    }
                }
                cachedCurrencies = set;
                lastCurrenciesFetch = now;
            }
            return cachedCurrencies != null && cachedCurrencies.contains(currency.toLowerCase());
        }
        return false;
    }

    private String handleTopPlaceholder(Economy econ, String params) {
        String[] parts = params.split("_");
        if (parts.length < 3) {
            return null;
        }
        String type = parts[1]; // "name" or "balance"
        if (!type.equals("name") && !type.equals("balance")) {
            return null;
        }

        boolean formatted = false;
        int positionIndex = 2;

        if (type.equals("balance") && parts.length > 3 && parts[2].equals("formatted")) {
            formatted = true;
            positionIndex = 3;
        }

        int position;
        try {
            position = Integer.parseInt(parts[positionIndex]);
        } catch (NumberFormatException e) {
            return null;
        }

        StringBuilder currencyBuilder = new StringBuilder();
        for (int i = positionIndex + 1; i < parts.length; i++) {
            if (currencyBuilder.length() > 0) {
                currencyBuilder.append("_");
            }
            currencyBuilder.append(parts[i]);
        }
        String currency = currencyBuilder.toString().toLowerCase();
        if (currency.isEmpty()) {
            currency = "default";
        }

        if (!isSupportedCurrency(econ, currency)) {
            return null;
        }

        net.milkbowl.vault.redis.VaultRedisManager redis = net.milkbowl.vault.redis.VaultRedisManager.getInstance();
        java.util.List<net.milkbowl.vault.redis.VaultRedisManager.LeaderboardEntry> leaderboard = null;
        if (redis != null && redis.isOnline()) {
            leaderboard = redis.getLeaderboard(currency);
            if (leaderboard != null && !leaderboard.isEmpty()) {
                if (cachedLeaderboards.size() > 64 && !cachedLeaderboards.containsKey(currency)) {
                    cachedLeaderboards.clear();
                    leaderboardLastRefresh.clear();
                }
                cachedLeaderboards.put(currency, leaderboard);
            }
        }
        if (leaderboard == null || leaderboard.isEmpty()) {
            leaderboard = cachedLeaderboards.get(currency);
            long now = System.currentTimeMillis();
            long last = leaderboardLastRefresh.getOrDefault(currency, 0L);
            if ((leaderboard == null || position > leaderboard.size() || (now - last) > 15000L) && leaderboardRefreshing.add(currency)) {
                final String targetCurrency = currency;
                final int fetchLimit = Math.max(position, 10);
                net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                    try {
                        var fm = net.milkbowl.vault.Vault.getFailoverManager();
                        if (fm != null) {
                            var localTop = fm.getLocalLeaderboard(targetCurrency, fetchLimit);
                            if (localTop != null) {
                                if (cachedLeaderboards.size() > 64 && !cachedLeaderboards.containsKey(targetCurrency)) {
                                    cachedLeaderboards.clear();
                                    leaderboardLastRefresh.clear();
                                }
                                cachedLeaderboards.put(targetCurrency, localTop);
                            }
                        }
                        leaderboardLastRefresh.put(targetCurrency, System.currentTimeMillis());
                    } finally {
                        leaderboardRefreshing.remove(targetCurrency);
                    }
                });
            }
        }

        if (leaderboard == null || position < 1 || position > leaderboard.size()) {
            if (type.equals("name")) {
                return "---";
            } else {
                return formatted ? econ.format(0.0) : "0.00";
            }
        }

        net.milkbowl.vault.redis.VaultRedisManager.LeaderboardEntry entry = leaderboard.get(position - 1);
        if (entry == null) {
            if (type.equals("name")) {
                return "---";
            } else {
                return formatted ? econ.format(0.0) : "0.00";
            }
        }

        if (type.equals("name")) {
            return entry.name != null ? entry.name : "---";
        } else {
            if (formatted) {
                return econ.format(entry.balance);
            } else {
                return String.format(java.util.Locale.US, "%.2f", entry.balance);
            }
        }
    }

    private double getBalanceFor(Economy econ, OfflinePlayer player, String currency) {
        if (currency == null || currency.equalsIgnoreCase("default") || currency.isEmpty()) {
            return econ.getBalance(player);
        }
        if (econ instanceof MultiCurrencyEconomy) {
            return ((MultiCurrencyEconomy) econ).getCurrencyBalance(player, currency);
        }
        return econ.getBalance(player);
    }

    private String handleDynamicPricingPlaceholder(Economy econ, String params) {
        net.milkbowl.vault.economy.DynamicPricingManager dpManager = net.milkbowl.vault.Vault.getDynamicPricingManager();
        if (dpManager == null || !dpManager.isEnabled()) {
            return null;
        }

        String lower = params.toLowerCase();

        if (lower.equals("inflation_multiplier") || lower.startsWith("inflation_multiplier_")) {
            String currency = lower.equals("inflation_multiplier") ? "default" : lower.substring("inflation_multiplier_".length());
            double mult = dpManager.getInflationMultiplier(currency);
            return String.format(java.util.Locale.US, "%.2f", mult);
        }

        if (lower.equals("inflation_percent") || lower.startsWith("inflation_percent_")) {
            String currency = lower.equals("inflation_percent") ? "default" : lower.substring("inflation_percent_".length());
            double mult = dpManager.getInflationMultiplier(currency);
            double pct = (mult - 1.0) * 100.0;
            return String.format(java.util.Locale.US, "%+.1f%%", pct);
        }

        if (lower.equals("money_supply") || lower.startsWith("money_supply_")) {
            String currency = lower.equals("money_supply") ? "default" : lower.substring("money_supply_".length());
            double supply = dpManager.getCurrentMoneySupply(currency);
            return String.format(java.util.Locale.US, "%.2f", supply);
        }

        if (lower.equals("baseline_supply") || lower.startsWith("baseline_supply_")) {
            String currency = lower.equals("baseline_supply") ? "default" : lower.substring("baseline_supply_".length());
            double base = dpManager.getBaselineMoneySupply(currency);
            return String.format(java.util.Locale.US, "%.2f", base);
        }

        if (lower.startsWith("dynamic_price_")) {
            String sub = lower.substring("dynamic_price_".length());
            boolean formatted = false;
            if (sub.startsWith("formatted_")) {
                formatted = true;
                sub = sub.substring("formatted_".length());
            }

            String[] parts = sub.split("_");
            if (parts.length >= 1) {
                try {
                    double basePrice = Double.parseDouble(parts[0]);
                    String currency = parts.length > 1 ? parts[1] : "default";
                    double adjusted = dpManager.getAdjustedBuyPrice(currency, basePrice);
                    if (formatted) {
                        return econ.format(adjusted);
                    } else {
                        return String.format(java.util.Locale.US, "%.2f", adjusted);
                    }
                } catch (NumberFormatException ignored) {}
            }
        }

        if (lower.startsWith("dynamic_sell_price_")) {
            String sub = lower.substring("dynamic_sell_price_".length());
            boolean formatted = false;
            if (sub.startsWith("formatted_")) {
                formatted = true;
                sub = sub.substring("formatted_".length());
            }

            String[] parts = sub.split("_");
            if (parts.length >= 1) {
                try {
                    double basePrice = Double.parseDouble(parts[0]);
                    String currency = parts.length > 1 ? parts[1] : "default";
                    double adjusted = dpManager.getAdjustedSellPrice(currency, basePrice);
                    if (formatted) {
                        return econ.format(adjusted);
                    } else {
                        return String.format(java.util.Locale.US, "%.2f", adjusted);
                    }
                } catch (NumberFormatException ignored) {}
            }
        }

        if (lower.startsWith("dynamic_tax_")) {
            String sub = lower.substring("dynamic_tax_".length());
            String[] parts = sub.split("_");
            if (parts.length >= 1) {
                try {
                    double baseTax = Double.parseDouble(parts[0]);
                    String currency = parts.length > 1 ? parts[1] : "default";
                    double adjusted = dpManager.getAdjustedTaxPercent(currency, baseTax);
                    return String.format(java.util.Locale.US, "%.2f", adjusted);
                } catch (NumberFormatException ignored) {}
            }
        }

        return null;
    }
}
