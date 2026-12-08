package net.milkbowl.vault.economy;

import net.milkbowl.vault.persistence.repository.ExchangeRateRepository;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class ExchangeRateManager implements CurrencyExchangeAPI {

    private final Plugin plugin;
    private final Map<String, Double> rates = new ConcurrentHashMap<>();
    private final Map<String, Double> initialRates = new HashMap<>();
    private final Object rateLock = new Object();
    private final ExchangeRateRepository repository;
    private final ForexPriceEngine priceEngine;

    private boolean enabled = false;
    private int updateInterval = 15;
    private double maxFluctuation = 3.5;
    private double demandFactor = 0.001;
    private boolean marketEventsEnabled = true;
    private double marketEventsChance = 10.0;
    private org.bukkit.scheduler.BukkitTask fluctuationTask;

    public ExchangeRateManager(Plugin plugin) {
        this.plugin = plugin;
        this.repository = new ExchangeRateRepository(plugin);
        this.priceEngine = new ForexPriceEngine(plugin, repository);
        loadConfig();
        if (enabled) {
            loadRates();
            startFluctuationScheduler();
        }
    }

    public void close() {
        if (fluctuationTask != null) {
            fluctuationTask.cancel();
            fluctuationTask = null;
        }
    }

    private void loadConfig() {
        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("currency-exchange");
        if (sec != null) {
            this.enabled = sec.getBoolean("dynamic-rates.enabled", false);
            this.updateInterval = sec.getInt("dynamic-rates.update-interval-minutes", 15);
            this.maxFluctuation = sec.getDouble("dynamic-rates.max-fluctuation-percent", 3.5);
            this.demandFactor = sec.getDouble("dynamic-rates.demand-factor", 0.001);
            this.marketEventsEnabled = sec.getBoolean("dynamic-rates.market-events.enabled", true);
            this.marketEventsChance = sec.getDouble("dynamic-rates.market-events.chance-percent", 10.0);

            ConfigurationSection rateSec = sec.getConfigurationSection("rates");
            if (rateSec != null) {
                for (String key : rateSec.getKeys(false)) {
                    double rate = rateSec.getDouble(key, 1.0);
                    initialRates.put(key.toLowerCase(), rate);
                    rates.put(key.toLowerCase(), rate);
                }
            }
        }
        initialRates.put("default", 1.0);
        rates.put("default", 1.0);
    }

    private void loadRates() {
        Map<String, Double> loaded = repository.loadRates();
        if (loaded != null && !loaded.isEmpty()) {
            rates.putAll(loaded);
        }
    }

    private void saveRate(String currency, double rate) {
        String key = currency.toLowerCase();
        rates.put(key, rate);
        Runnable persistAndBroadcast = () -> {
            repository.saveRate(currency, rate);
            var redis = net.milkbowl.vault.redis.VaultRedisManager.getInstance();
            if (redis != null) {
                redis.publishExchangeRateUpdate(currency, rate);
            }
            var postgres = net.milkbowl.vault.redis.VaultPostgresManager.getInstance();
            if (postgres != null) {
                postgres.publishExchangeRateUpdate(currency, rate);
            }
        };
        if (plugin != null && Bukkit.getServer() != null && Bukkit.getScheduler() != null) {
            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, persistAndBroadcast);
        } else {
            persistAndBroadcast.run();
        }
    }

    public void updateRateFromNetwork(String currency, double rate) {
        rates.put(currency.toLowerCase(), rate);
    }

    public double getRate(String currency) {
        if (currency == null)
            return 1.0;
        String cur = currency.toLowerCase();
        if (cur.equals("default"))
            return 1.0;
        return rates.getOrDefault(cur, initialRates.getOrDefault(cur, 1.0));
    }

    public Map<String, Double> getRates() {
        return Collections.unmodifiableMap(rates);
    }

    private void startFluctuationScheduler() {
        long safeInterval = Math.max(1L, updateInterval);
        long ticks = safeInterval * 60L * 20L;
        fluctuationTask = net.milkbowl.vault.util.FoliaScheduler.runTimerAsync(plugin, () -> {
            net.milkbowl.vault.redis.VaultRedisManager redis = net.milkbowl.vault.redis.VaultRedisManager.getInstance();
            String lockVal = UUID.randomUUID().toString();
            boolean redisLocked = false;
            if (redis != null && redis.isOnline()) {
                int lockMs = (int) Math.min(Integer.MAX_VALUE, Math.max(30_000L, safeInterval * 60_000L - 5_000L));
                redisLocked = redis.acquireLock("forex_fluctuation", lockVal, lockMs);
                if (!redisLocked) {
                    return; // Another server in the network is handling this interval
                }
            }
            try {
                synchronized (rateLock) {
                    priceEngine.fluctuateRates(rates, initialRates, maxFluctuation, marketEventsEnabled, marketEventsChance);
                }
            } finally {
                if (redis != null && redisLocked) {
                    redis.releaseLock("forex_fluctuation", lockVal);
                }
            }
        }, ticks, ticks);
    }

    public static class ConversionResult {
        public final boolean success;
        public final String message;
        public final double receivedAmount;
        public final double newFromBalance;
        public final double newToBalance;

        public ConversionResult(boolean success, String message, double receivedAmount, double newFromBalance,
                double newToBalance) {
            this.success = success;
            this.message = message;
            this.receivedAmount = receivedAmount;
            this.newFromBalance = newFromBalance;
            this.newToBalance = newToBalance;
        }
    }

    public boolean isKnownCurrency(Economy econ, String currency) {
        if (currency == null || currency.trim().isEmpty()) return false;
        String key = currency.trim().toLowerCase();
        if (key.equals("default") || rates.containsKey(key) || initialRates.containsKey(key)) {
            return true;
        }
        if (econ instanceof MultiCurrencyEconomy mc) {
            List<String> supported = mc.getSupportedCurrencies();
            if (supported != null) {
                for (String c : supported) {
                    if (c != null && c.equalsIgnoreCase(key)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public record SlippageQuote(double outputAmount, double newRate) {}

    /**
     * Exact exponential bonding-curve integral for selling {@code amount} units of a custom currency
     * into default currency: R(q) = max(minRate, R0 * exp(-k * q)).
     */
    public static SlippageQuote quoteSellToDefault(double startRate, double amount, double minRate, double k) {
        if (k <= 0.0 || amount <= 0.0 || startRate <= 0.0) {
            return new SlippageQuote(amount * startRate, startRate);
        }
        double floor = Math.max(1e-6, minRate);
        if (startRate <= floor) {
            return new SlippageQuote(amount * floor, floor);
        }
        double maxDropQty = Math.log(startRate / floor) / k;
        if (amount <= maxDropQty) {
            double expArg = k * amount;
            double defaultOut = expArg < 1e-9
                    ? startRate * amount
                    : startRate * (-Math.expm1(-expArg)) / k;
            double newRate = Math.max(floor, startRate * Math.exp(-expArg));
            return new SlippageQuote(defaultOut, newRate);
        }
        double defaultBeforeFloor = (startRate - floor) / k;
        double remaining = amount - maxDropQty;
        return new SlippageQuote(defaultBeforeFloor + (remaining * floor), floor);
    }

    /**
     * Exact inverse exponential bonding-curve integral for buying a custom currency
     * with {@code defaultAmount} default currency: R(q) = min(maxRate, R0 * exp(k * q)).
     * Path-independent: buying then selling immediately can never yield a profit even at 0% tax.
     */
    public static SlippageQuote quoteBuyFromDefault(double startRate, double defaultAmount, double maxRate, double k) {
        if (k <= 0.0 || defaultAmount <= 0.0 || startRate <= 0.0) {
            return new SlippageQuote(defaultAmount / startRate, startRate);
        }
        double ceiling = Math.max(startRate, maxRate);
        if (startRate >= ceiling) {
            return new SlippageQuote(defaultAmount / ceiling, ceiling);
        }
        double maxCostBeforeCap = (ceiling - startRate) / k;
        if (defaultAmount <= maxCostBeforeCap) {
            double ratio = (k * defaultAmount) / startRate;
            double unitsOut = ratio < 1e-9
                    ? defaultAmount / startRate
                    : Math.log1p(ratio) / k;
            double newRate = Math.min(ceiling, startRate + (k * defaultAmount));
            return new SlippageQuote(unitsOut, newRate);
        }
        double qtyBeforeCap = Math.log(ceiling / startRate) / k;
        double excessDefault = defaultAmount - maxCostBeforeCap;
        return new SlippageQuote(qtyBeforeCap + (excessDefault / ceiling), ceiling);
    }

    @Override
    public ExchangeResult exchange(OfflinePlayer player, String fromCurrency, String toCurrency, double amount) {
        ConversionResult res = convert((OfflinePlayer) player, fromCurrency, toCurrency, amount);
        return new ExchangeResult(res.success, res.message, res.receivedAmount, res.newFromBalance, res.newToBalance);
    }

    @Override
    public java.util.concurrent.CompletableFuture<ExchangeResult> exchangeAsync(OfflinePlayer player, String fromCurrency, String toCurrency, double amount) {
        OptimizedEconomy primary = net.milkbowl.vault.Vault.getPrimaryEconomy();
        if (primary != null && primary.getAsyncExecutor() != null) {
            return java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> exchange(player, fromCurrency, toCurrency, amount),
                    primary.getAsyncExecutor());
        }
        return java.util.concurrent.CompletableFuture.supplyAsync(() -> exchange(player, fromCurrency, toCurrency, amount));
    }

    public ConversionResult convert(Player player, String fromCurrency, String toCurrency, double amount) {
        return convert((OfflinePlayer) player, fromCurrency, toCurrency, amount);
    }

    public ConversionResult convert(OfflinePlayer player, String fromCurrency, String toCurrency, double amount) {
        if (player == null || fromCurrency == null || toCurrency == null
                || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount)) {
            return new ConversionResult(false, "Invalid parameters.", 0, 0, 0);
        }

        String from = fromCurrency.trim().toLowerCase();
        String to = toCurrency.trim().toLowerCase();

        if (from.equals(to)) {
            return new ConversionResult(false, "Cannot convert to the same currency.", 0, 0, 0);
        }

        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            return new ConversionResult(false, "Economy provider not found.", 0, 0, 0);
        }
        Economy econ = rsp.getProvider();

        if (!isKnownCurrency(econ, from) || !isKnownCurrency(econ, to)) {
            return new ConversionResult(false, "Unknown or unsupported currency.", 0, 0, 0);
        }

        synchronized (rateLock) {
            double fromRate = getRate(from);
            double toRate = getRate(to);
            if (fromRate <= 0.0 || toRate <= 0.0) {
                return new ConversionResult(false, "Invalid exchange rate.", 0, 0, 0);
            }

            double playerFromBal = 0;
            if (from.equals("default")) {
                playerFromBal = econ.getBalance(player);
            } else if (econ instanceof MultiCurrencyEconomy) {
                playerFromBal = ((MultiCurrencyEconomy) econ).getCurrencyBalance(player, from);
            } else {
                return new ConversionResult(false, "Multi-currency transactions are not supported.", 0, 0, 0);
            }

            if (playerFromBal < amount) {
                return new ConversionResult(false, "Insufficient funds in " + fromCurrency.toUpperCase() + ".", 0,
                        playerFromBal, 0);
            }

            double k = (enabled && demandFactor > 0.0) ? (demandFactor / 100.0) : 0.0;

            // Step 1: Sell `from` into default currency with exact path-independent slippage
            double defaultVal;
            double newFromRate = fromRate;
            if (from.equals("default")) {
                defaultVal = amount;
            } else {
                double minFromRate = initialRates.getOrDefault(from, fromRate) * 0.05;
                SlippageQuote sellQuote = quoteSellToDefault(fromRate, amount, minFromRate, k);
                defaultVal = sellQuote.outputAmount();
                newFromRate = sellQuote.newRate();
            }

            // Step 2: Apply dynamic exchange tax (honors /vx admin tax set exchange <pct>)
            double tax = 0.0;
            net.milkbowl.vault.economy.CentralBankManager cb = net.milkbowl.vault.Vault.getCentralBankManager();
            double taxPct;
            if (cb != null) {
                taxPct = cb.getExchangeTaxPercent();
            } else {
                boolean taxesEnabled = plugin.getConfig().getBoolean("central-bank.taxes.enabled", false);
                taxPct = taxesEnabled
                        ? net.milkbowl.vault.Vault.getDynamicTaxPercent("exchange",
                                plugin.getConfig().getDouble("central-bank.taxes.exchange-tax-percent", 1.0))
                        : 0.0;
            }
            if (taxPct > 0.0) {
                tax = net.milkbowl.vault.util.MoneyMath.percent(defaultVal, taxPct);
                defaultVal = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(defaultVal, tax);
            }

            // Step 3: Buy `to` from default currency with exact path-independent slippage
            double targetVal;
            double newToRate = toRate;
            if (to.equals("default")) {
                targetVal = defaultVal;
            } else {
                double maxToRate = initialRates.getOrDefault(to, toRate) * 20.0;
                SlippageQuote buyQuote = quoteBuyFromDefault(toRate, defaultVal, maxToRate, k);
                targetVal = buyQuote.outputAmount();
                newToRate = buyQuote.newRate();
            }

            if (!net.milkbowl.vault.util.MoneyMath.isValidPositive(targetVal)) {
                return new ConversionResult(false, "Conversion amount is too small after tax/slippage.", 0, playerFromBal, 0);
            }

            EconomyResponse wRes;
            if (from.equals("default")) {
                wRes = econ.withdrawPlayer(player, amount);
            } else {
                wRes = ((MultiCurrencyEconomy) econ).withdrawCurrencyPlayer(player, from, amount);
            }

            if (!wRes.transactionSuccess()) {
                return new ConversionResult(false, "Withdrawal failed: " + wRes.errorMessage, 0, playerFromBal, 0);
            }

            EconomyResponse dRes;
            if (to.equals("default")) {
                dRes = econ.depositPlayer(player, targetVal);
            } else if (econ instanceof MultiCurrencyEconomy) {
                dRes = ((MultiCurrencyEconomy) econ).depositCurrencyPlayer(player, to, targetVal);
            } else {
                if (from.equals("default")) {
                    econ.depositPlayer(player, amount);
                } else {
                    ((MultiCurrencyEconomy) econ).depositCurrencyPlayer(player, from, amount);
                }
                return new ConversionResult(false, "Deposit failed: target currency unsupported.", 0, 0, 0);
            }

            if (!dRes.transactionSuccess()) {
                if (from.equals("default")) {
                    econ.depositPlayer(player, amount);
                } else {
                    ((MultiCurrencyEconomy) econ).depositCurrencyPlayer(player, from, amount);
                }
                return new ConversionResult(false, "Deposit failed: " + dRes.errorMessage, 0, playerFromBal, 0);
            }

            if (tax > 0 && econ.hasBankSupport()) {
                String treasury = (cb != null ? cb.getTreasuryAccount()
                        : plugin.getConfig().getString("central-bank.taxes.treasury-account", "public_treasury")).toLowerCase();
                if (!econ.getBanks().contains(treasury)) {
                    econ.createBank(treasury, (org.bukkit.OfflinePlayer) null);
                }
                econ.bankDeposit(treasury, tax);
            }

            if (enabled) {
                if (!from.equals("default") && newFromRate != fromRate) {
                    saveRate(from, newFromRate);
                }
                if (!to.equals("default") && newToRate != toRate) {
                    saveRate(to, newToRate);
                }
            }

            double finalFromBal = from.equals("default") ? econ.getBalance(player)
                    : ((MultiCurrencyEconomy) econ).getCurrencyBalance(player, from);
            double finalToBal = to.equals("default") ? econ.getBalance(player)
                    : ((MultiCurrencyEconomy) econ).getCurrencyBalance(player, to);

            return new ConversionResult(true,
                    "Successfully exchanged " + amount + " " + fromCurrency.toUpperCase() + " to "
                            + String.format("%.4f", targetVal) + " " + toCurrency.toUpperCase(),
                    targetVal, finalFromBal, finalToBal);
        }
    }

    @Override
    public double getExchangeRate(String fromCurrency, String toCurrency) {
        if (fromCurrency == null || toCurrency == null) return 1.0;
        String from = fromCurrency.trim().toLowerCase();
        String to = toCurrency.trim().toLowerCase();
        if (from.equals(to)) return 1.0;
        double fromRate = getRate(from);
        double toRate = getRate(to);
        if (toRate <= 0.0) return 1.0;
        return fromRate / toRate;
    }

    @Override
    public double convert(String fromCurrency, String toCurrency, double amount) {
        if (!net.milkbowl.vault.util.MoneyMath.isValidNonNegative(amount)) {
            return 0.0;
        }
        return amount * getExchangeRate(fromCurrency, toCurrency);
    }

    @Override
    public Map<String, Double> getAllExchangeRates() {
        return Collections.unmodifiableMap(new HashMap<>(rates));
    }
}
