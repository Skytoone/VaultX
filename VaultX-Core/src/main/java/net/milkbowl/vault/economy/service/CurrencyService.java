package net.milkbowl.vault.economy.service;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.economy.VaultCurrencyRegistry;
import net.milkbowl.vault.economy.VaultFormatAPI;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.events.VaultCurrencyRegisterEvent;

/**
 * Manages currency registrations, multi-currency providers, currency symbols, and formatting.
 */
public class CurrencyService implements VaultCurrencyRegistry, VaultFormatAPI {

    private final Plugin plugin;
    private final Map<String, CustomCurrencyProvider> customProviders = new ConcurrentHashMap<>();
    private final Map<String, NativeCurrencyConfig> nativeRegisteredCurrencies = new ConcurrentHashMap<>();
    private final ConfigurationSection exchangeRates;
    private final String formatSymbol;
    private final String formatPosition;
    private final boolean formatUseShort;
    private final char formatDecSep;
    private final char formatThousandSep;
    private final int formatDecimals;
    private final String formatCacheKey;

    private record FormatPair(String key, DecimalFormat main, DecimalFormat shortFmt) {}

    private static final ThreadLocal<FormatPair> CACHED_FORMAT_PAIR = new ThreadLocal<>();

    private static final ClassValue<DelegateMethods> DELEGATE_METHODS = new ClassValue<>() {
        @Override
        protected DelegateMethods computeValue(Class<?> type) {
            return new DelegateMethods(type);
        }
    };

    private static final class DelegateMethods {
        final java.lang.reflect.Method getBalOffline;
        final java.lang.reflect.Method getBalName;
        final java.lang.reflect.Method withdrawOffline;
        final java.lang.reflect.Method depositOffline;
        final java.lang.reflect.Method hasAccountOffline;

        DelegateMethods(Class<?> cls) {
            java.lang.reflect.Method gbo = findMethod(cls, "getCurrencyBalance", OfflinePlayer.class, String.class);
            if (gbo == null) {
                gbo = findMethod(cls, "getBalance", OfflinePlayer.class, String.class);
            }
            java.lang.reflect.Method gbn = findMethod(cls, "getCurrencyBalance", String.class, String.class);
            if (gbn == null) {
                gbn = findMethod(cls, "getBalance", String.class, String.class);
            }
            java.lang.reflect.Method wo = findMethod(cls, "withdrawCurrencyPlayer", OfflinePlayer.class, String.class, double.class);
            if (wo == null) {
                wo = findMethod(cls, "withdrawPlayer", OfflinePlayer.class, String.class, double.class);
            }
            java.lang.reflect.Method dep = findMethod(cls, "depositCurrencyPlayer", OfflinePlayer.class, String.class, double.class);
            if (dep == null) {
                dep = findMethod(cls, "depositPlayer", OfflinePlayer.class, String.class, double.class);
            }
            java.lang.reflect.Method ha = findMethod(cls, "hasCurrencyAccount", OfflinePlayer.class, String.class);
            if (ha == null) {
                ha = findMethod(cls, "hasAccount", OfflinePlayer.class, String.class);
            }
            this.getBalOffline = gbo;
            this.getBalName = gbn;
            this.withdrawOffline = wo;
            this.depositOffline = dep;
            this.hasAccountOffline = ha;
        }

        private static java.lang.reflect.Method findMethod(Class<?> cls, String name, Class<?>... params) {
            try {
                return cls.getMethod(name, params);
            } catch (NoSuchMethodException e) {
                return null;
            }
        }
    }

    public CurrencyService(Plugin plugin) {
        this.plugin = plugin;
        this.exchangeRates = plugin != null ? plugin.getConfig().getConfigurationSection("currency-exchange.rates") : null;
        this.formatSymbol = plugin != null ? plugin.getConfig().getString("formatting.symbol", "$") : "$";
        this.formatPosition = plugin != null ? plugin.getConfig().getString("formatting.symbol-position", "AFTER") : "AFTER";
        this.formatUseShort = plugin != null && plugin.getConfig().getBoolean("formatting.use-short-format", false);
        String decSepStr = plugin != null ? plugin.getConfig().getString("formatting.decimal-separator", ".") : ".";
        String thousandSepStr = plugin != null ? plugin.getConfig().getString("formatting.thousands-separator", ",") : ",";
        this.formatDecSep = (decSepStr != null && !decSepStr.isEmpty()) ? decSepStr.charAt(0) : '.';
        this.formatThousandSep = (thousandSepStr != null && !thousandSepStr.isEmpty()) ? thousandSepStr.charAt(0) : ',';
        this.formatDecimals = plugin != null ? Math.max(0, plugin.getConfig().getInt("formatting.decimal-places", 2)) : 2;
        this.formatCacheKey = this.formatDecSep + "|" + this.formatThousandSep + "|" + this.formatDecimals;
    }

    private FormatPair getFormatPair() {
        FormatPair pair = CACHED_FORMAT_PAIR.get();
        if (pair != null && formatCacheKey.equals(pair.key())) {
            return pair;
        }
        DecimalFormatSymbols symbols = new DecimalFormatSymbols(Locale.US);
        symbols.setDecimalSeparator(formatDecSep);
        symbols.setGroupingSeparator(formatThousandSep);

        DecimalFormat main = new DecimalFormat("#,##0" + (formatDecimals > 0 ? "." + "0".repeat(formatDecimals) : ""), symbols);
        DecimalFormat shortFmt = new DecimalFormat("0.00", symbols);
        shortFmt.setGroupingUsed(false);

        pair = new FormatPair(formatCacheKey, main, shortFmt);
        CACHED_FORMAT_PAIR.set(pair);
        return pair;
    }

    private DecimalFormat getDecimalFormat() {
        return getFormatPair().main();
    }

    public boolean registerCurrency(String currency, CustomCurrencyProvider provider) {
        if (currency == null || provider == null)
            return false;
        String key = currency.toLowerCase();
        customProviders.put(key, provider);
        fireCurrencyEvent(key, provider.getSymbol(), VaultCurrencyRegisterEvent.Action.REGISTERED, true);
        return true;
    }

    public boolean registerCurrency(String currency, String symbol, double startingBalance, double exchangeRate) {
        if (currency == null || currency.trim().isEmpty())
            return false;
        String key = currency.toLowerCase().trim();
        String sym = symbol == null ? "$" : symbol;
        nativeRegisteredCurrencies.put(key,
                new NativeCurrencyConfig(key, sym, startingBalance, exchangeRate));
        fireCurrencyEvent(key, sym, VaultCurrencyRegisterEvent.Action.REGISTERED, false);
        return true;
    }

    public boolean unregisterCurrency(String currency) {
        if (currency == null)
            return false;
        String key = currency.toLowerCase().trim();
        CustomCurrencyProvider removedCustom = customProviders.remove(key);
        NativeCurrencyConfig removedNative = nativeRegisteredCurrencies.remove(key);
        if (removedCustom != null) {
            fireCurrencyEvent(key, removedCustom.getSymbol(), VaultCurrencyRegisterEvent.Action.UNREGISTERED, true);
            return true;
        }
        if (removedNative != null) {
            fireCurrencyEvent(key, removedNative.symbol, VaultCurrencyRegisterEvent.Action.UNREGISTERED, false);
            return true;
        }
        return false;
    }

    @Override
    public Optional<CurrencyInfo> getCurrencyInfo(String currency) {
        if (currency == null || currency.trim().isEmpty()) {
            return Optional.empty();
        }
        String key = currency.toLowerCase().trim();
        CustomCurrencyProvider custom = customProviders.get(key);
        if (custom != null) {
            return Optional.of(new CurrencyInfo(key, custom.getSymbol(), 0.0, 1.0, true));
        }
        NativeCurrencyConfig nativeCfg = nativeRegisteredCurrencies.get(key);
        if (nativeCfg != null) {
            return Optional.of(new CurrencyInfo(key, nativeCfg.symbol, nativeCfg.startingBalance, nativeCfg.exchangeRate, false));
        }
        if ("default".equals(key)) {
            return Optional.of(new CurrencyInfo("default", formatSymbol, 0.0, 1.0, false));
        }
        if (exchangeRates != null && exchangeRates.contains(key)) {
            return Optional.of(new CurrencyInfo(key, getCurrencySymbol(key), 0.0, exchangeRates.getDouble(key, 1.0), false));
        }
        return Optional.empty();
    }

    private void fireCurrencyEvent(String currency, String symbol, VaultCurrencyRegisterEvent.Action action, boolean customProvider) {
        try {
            if (Bukkit.getServer() != null && Bukkit.getPluginManager() != null) {
                Bukkit.getPluginManager().callEvent(new VaultCurrencyRegisterEvent(currency, symbol, action, customProvider));
            }
        } catch (Throwable ignored) {
        }
    }

    public List<String> getRegisteredCustomCurrencies() {
        Set<String> all = new HashSet<>(customProviders.keySet());
        all.addAll(nativeRegisteredCurrencies.keySet());
        return new ArrayList<>(all);
    }

    @SuppressWarnings("unchecked")
    public List<String> getSupportedCurrencies(Economy delegate) {
        if (delegate instanceof MultiCurrencyEconomy) {
            return ((MultiCurrencyEconomy) delegate).getSupportedCurrencies();
        }
        if (delegate != null) {
            try {
                java.lang.reflect.Method m = delegate.getClass().getMethod("getSupportedCurrencies");
                Object res = m.invoke(delegate);
                if (res instanceof List)
                    return (List<String>) res;
            } catch (Throwable ignored) {
            }
            try {
                java.lang.reflect.Method m = delegate.getClass().getMethod("getCurrencies");
                Object res = m.invoke(delegate);
                if (res instanceof List)
                    return (List<String>) res;
            } catch (Throwable ignored) {
            }
        }
        List<String> currencies = new ArrayList<>();
        currencies.add("default");
        if (exchangeRates != null) {
            for (String key : exchangeRates.getKeys(false)) {
                String normalized = key.toLowerCase();
                if (!normalized.equals("default") && !currencies.contains(normalized)) {
                    currencies.add(normalized);
                }
            }
        }
        for (String c : customProviders.keySet()) {
            if (!currencies.contains(c)) {
                currencies.add(c);
            }
        }
        for (String c : nativeRegisteredCurrencies.keySet()) {
            if (!currencies.contains(c)) {
                currencies.add(c);
            }
        }
        return currencies;
    }

    @Override
    public String getCurrencySymbol(String currency) {
        if (currency == null || currency.equalsIgnoreCase("default"))
            return "$";
        String key = currency.toLowerCase();
        NativeCurrencyConfig cfg = nativeRegisteredCurrencies.get(key);
        if (cfg != null)
            return cfg.symbol;
        if (currency.equalsIgnoreCase("gems"))
            return "💎";
        if (currency.equalsIgnoreCase("tokens"))
            return "🪙";
        if (currency.equalsIgnoreCase("coins"))
            return "🪙";
        return currency.toUpperCase();
    }

    @Override
    public String formatCurrency(String currency, double amount) {
        return formatCurrency(currency, amount, Locale.getDefault());
    }

    @Override
    public String formatCurrency(String currency, double amount, Locale locale) {
        String sym = getCurrencySymbol(currency);
        NumberFormat nf = NumberFormat.getNumberInstance(locale != null ? locale : Locale.getDefault());
        nf.setMinimumFractionDigits(2);
        nf.setMaximumFractionDigits(2);
        return nf.format(amount) + " " + sym;
    }

    public String format(double amount, Economy delegate) {
        if (delegate != null)
            return delegate.format(amount);

        if (formatUseShort) {
            double abs = Math.abs(amount);
            FormatPair pair = getFormatPair();
            String formatted;
            if (abs >= 1_000_000_000.0) {
                formatted = pair.shortFmt().format(amount / 1_000_000_000.0) + "B";
            } else if (abs >= 1_000_000.0) {
                formatted = pair.shortFmt().format(amount / 1_000_000.0) + "M";
            } else if (abs >= 1_000.0) {
                formatted = pair.shortFmt().format(amount / 1_000.0) + "k";
            } else {
                formatted = pair.main().format(amount);
            }
            return "BEFORE".equalsIgnoreCase(formatPosition) ? formatSymbol + formatted : formatted + formatSymbol;
        }

        String val = getDecimalFormat().format(amount);
        return "BEFORE".equalsIgnoreCase(formatPosition) ? formatSymbol + val : val + formatSymbol;
    }

    public Double invokeDelegateGetCurrencyBalance(Economy delegate, OfflinePlayer player, String currency) {
        if (delegate == null)
            return null;
        if (delegate instanceof MultiCurrencyEconomy multi) {
            return multi.getCurrencyBalance(player, currency);
        }
        java.lang.reflect.Method m = DELEGATE_METHODS.get(delegate.getClass()).getBalOffline;
        if (m != null) {
            try {
                return (Double) m.invoke(delegate, player, currency);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public Double invokeDelegateGetCurrencyBalance(Economy delegate, String playerName, String currency) {
        if (delegate == null)
            return null;
        if (delegate instanceof MultiCurrencyEconomy multi) {
            return multi.getCurrencyBalance(playerName, currency);
        }
        java.lang.reflect.Method m = DELEGATE_METHODS.get(delegate.getClass()).getBalName;
        if (m != null) {
            try {
                return (Double) m.invoke(delegate, playerName, currency);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public EconomyResponse invokeDelegateWithdrawCurrency(Economy delegate, OfflinePlayer player, String currency, double amount) {
        if (delegate == null)
            return null;
        if (delegate instanceof MultiCurrencyEconomy multi) {
            return multi.withdrawCurrencyPlayer(player, currency, amount);
        }
        java.lang.reflect.Method m = DELEGATE_METHODS.get(delegate.getClass()).withdrawOffline;
        if (m != null) {
            try {
                return (EconomyResponse) m.invoke(delegate, player, currency, amount);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public EconomyResponse invokeDelegateDepositCurrency(Economy delegate, OfflinePlayer player, String currency, double amount) {
        if (delegate == null)
            return null;
        if (delegate instanceof MultiCurrencyEconomy multi) {
            return multi.depositCurrencyPlayer(player, currency, amount);
        }
        java.lang.reflect.Method m = DELEGATE_METHODS.get(delegate.getClass()).depositOffline;
        if (m != null) {
            try {
                return (EconomyResponse) m.invoke(delegate, player, currency, amount);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public boolean hasCurrencyAccount(Economy delegate, OfflinePlayer player, String currency) {
        if (delegate != null) {
            if (delegate instanceof MultiCurrencyEconomy multi) {
                return multi.hasCurrencyAccount(player, currency);
            }
            java.lang.reflect.Method m = DELEGATE_METHODS.get(delegate.getClass()).hasAccountOffline;
            if (m != null) {
                try {
                    return (Boolean) m.invoke(delegate, player, currency);
                } catch (Throwable ignored) {
                }
            }
        }
        return delegate != null ? delegate.hasAccount(player) : true;
    }

    public void clear() {
        customProviders.clear();
        nativeRegisteredCurrencies.clear();
    }

    public static class NativeCurrencyConfig {
        public final String currencyId;
        public final String symbol;
        public final double startingBalance;
        public final double exchangeRate;

        public NativeCurrencyConfig(String currencyId, String symbol, double startingBalance, double exchangeRate) {
            this.currencyId = currencyId;
            this.symbol = symbol;
            this.startingBalance = startingBalance;
            this.exchangeRate = exchangeRate;
        }
    }
}
