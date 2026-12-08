package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.model.BankShareholderRecord;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import net.milkbowl.vault.economy.events.VaultStockPriceChangeEvent;
import java.util.concurrent.CompletableFuture;
import java.util.*;

public class StockExchangeManager implements VaultStockAPI {

    private final Plugin plugin;
    private final LocalFailoverManager failoverManager;
    private final MarketPriceEngine priceEngine;

    private org.bukkit.scheduler.BukkitTask fluctuationTask;
    private org.bukkit.scheduler.BukkitTask dividendsTask;

    public StockExchangeManager(Plugin plugin) {
        this.plugin = plugin;
        this.failoverManager = Vault.getFailoverManager();
        this.priceEngine = new MarketPriceEngine(plugin, failoverManager);
        this.priceEngine.initPrices();
        startScheduler();
    }

    public void close() {
        if (fluctuationTask != null) {
            try {
                fluctuationTask.cancel();
            } catch (Exception ignored) {}
            fluctuationTask = null;
        }
        if (dividendsTask != null) {
            try {
                dividendsTask.cancel();
            } catch (Exception ignored) {}
            dividendsTask = null;
        }
    }

    private Economy getEconomy() {
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        return rsp != null ? rsp.getProvider() : null;
    }

    private void startScheduler() {
        // Price fluctuations every 5 minutes (6000 ticks)
        long stockInterval = plugin.getConfig().getLong("stocks.fluctuation-interval-minutes", 5L) * 60L * 20L;
        fluctuationTask = net.milkbowl.vault.util.FoliaScheduler.runTimerAsync(plugin, priceEngine::fluctuatePrices, stockInterval, stockInterval);

        // Dividend payouts
        long dividendInterval = plugin.getConfig().getLong("stocks.dividends.payout-interval-minutes", 60L) * 60L * 20L;
        dividendsTask = net.milkbowl.vault.util.FoliaScheduler.runTimerAsync(plugin, this::payDividends, dividendInterval,
                dividendInterval);
    }

    public void payDividends() {
        if (failoverManager == null)
            return;
        Economy econ = getEconomy();
        if (econ == null)
            return;

        List<BankShareholderRecord> holders = failoverManager.getBankShareholders();
        if (holders.isEmpty())
            return;

        // Group by bank name to calculate totals and balance check
        Map<String, List<BankShareholderRecord>> grouped = new HashMap<>();
        for (BankShareholderRecord h : holders) {
            grouped.computeIfAbsent(h.bankName, k -> new ArrayList<>()).add(h);
        }

        // Pre-fetch bank balances from the database asynchronously (we are currently in the async timer thread)
        Map<String, Double> dbBankBalances = new HashMap<>();
        for (String bankName : grouped.keySet()) {
            dbBankBalances.put(bankName, failoverManager.getBankBalance(bankName));
        }

        net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
            for (Map.Entry<String, List<BankShareholderRecord>> entry : grouped.entrySet()) {
                String bankName = entry.getKey();
                double bankBalance = econ.bankBalance(bankName).balance;
                if (bankBalance == 0 && !econ.bankBalance(bankName).transactionSuccess()) {
                    bankBalance = dbBankBalances.getOrDefault(bankName, 0.0);
                }

                if (bankBalance <= 0)
                    continue;

                // Dividend pool % of bank balance
                double poolPercent = plugin.getConfig().getDouble("stocks.dividends.pool-percent", 1.0) / 100.0;
                double totalDividends = bankBalance * poolPercent;
                if (totalDividends <= 0.0)
                    continue;

                double exactPayout = 0.0;
                for (BankShareholderRecord record : entry.getValue()) {
                    double dividend = totalDividends * (record.shares / 100.0);
                    if (dividend > 0.0) {
                        exactPayout += dividend;
                    }
                }
                if (exactPayout <= 0.0)
                    continue;

                EconomyResponse bankWithdrawRes = econ.bankWithdraw(bankName, exactPayout);
                if (bankWithdrawRes == null || !bankWithdrawRes.transactionSuccess()) {
                    continue;
                }

                for (BankShareholderRecord record : entry.getValue()) {
                    double dividend = totalDividends * (record.shares / 100.0);
                    if (dividend <= 0.0)
                        continue;

                    // Pay to player
                    OfflinePlayer op = Bukkit.getOfflinePlayer(record.uuid);
                    Player p = Bukkit.getPlayer(record.uuid);
                    net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, p != null ? p : op.getPlayer(), () -> {
                        EconomyResponse depRes = econ.depositPlayer(op, dividend);
                        if (depRes != null && depRes.transactionSuccess()) {
                            final double finalDividend = dividend;
                            final String finalBank = bankName;
                            if (failoverManager != null) {
                                net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                    failoverManager.savePlayerTransaction(record.uuid, "DEPOSIT_DIVIDEND", "default", finalDividend,
                                            "Bank:" + finalBank);
                                });
                            }

                            if (p != null && p.isOnline()) {
                                p.sendMessage(Vault.getMessage("dividends.received",
                                        "§a§l[Dividends] §aYou received §e%amount% §aof dividends for your shares in bank §e%bank%§a.")
                                        .replace("%amount%", econ.format(dividend))
                                        .replace("%bank%", bankName));
                            }
                        } else {
                            // Refund undelivered dividend back to bank so no money vanishes
                            econ.bankDeposit(bankName, dividend);
                        }
                    });
                }
            }
        });
    }

    private final java.util.Set<String> activeShareTransactions = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String, java.util.concurrent.Semaphore> commodityLocks = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public double getCommodityPrice(String commodity) {
        if (failoverManager == null || commodity == null) return 0.0;
        return failoverManager.getCommodityPrice(commodity.toLowerCase());
    }

    @Override
    public double getPlayerShares(UUID playerUuid, String commodityOrBank) {
        if (failoverManager == null || playerUuid == null || commodityOrBank == null) return 0.0;
        return failoverManager.getPlayerStockShares(playerUuid, commodityOrBank.toLowerCase());
    }

    public static final double IMPACT_K = 0.0005;
    public static final double MAX_EXPONENT_PER_TRADE = 1.5; // Caps single-trade price movement (~4.48x max)

    /**
     * Exact exponential bonding-curve integral for buying {@code shares} at starting price {@code startPrice}:
     * P(q) = P0 * exp(k * q) -> cost = P0 * (exp(k * N) - 1) / k.
     * Path-independent: buying N shares then immediately selling N shares can never produce a profit.
     */
    public static double calculateBuyCost(double startPrice, double shares) {
        if (startPrice <= 0.0 || shares <= 0.0 || Double.isNaN(startPrice) || Double.isNaN(shares)
                || Double.isInfinite(startPrice) || Double.isInfinite(shares)) {
            return Double.NaN;
        }
        double exponent = Math.min(MAX_EXPONENT_PER_TRADE, IMPACT_K * shares);
        if (exponent < 1e-9) {
            return startPrice * shares;
        }
        // If shares exceed the exponent cap, price excess shares at the capped terminal price
        double cappedShares = exponent / IMPACT_K;
        double integralCost = startPrice * Math.expm1(exponent) / IMPACT_K;
        if (shares > cappedShares) {
            double terminalPrice = startPrice * Math.exp(exponent);
            integralCost += (shares - cappedShares) * terminalPrice;
        }
        return integralCost;
    }

    public static double calculateBuyNewPrice(double startPrice, double shares) {
        double exponent = Math.min(MAX_EXPONENT_PER_TRADE, IMPACT_K * shares);
        return startPrice * Math.exp(exponent);
    }

    /**
     * Exact inverse integral for selling {@code shares} at starting price {@code startPrice}:
     * payout = P1 * (1 - exp(-k * N)) / k, capped by {@code minPrice} floor.
     */
    public static double calculateSellPayout(double startPrice, double shares, double minPrice) {
        if (startPrice <= 0.0 || shares <= 0.0 || Double.isNaN(startPrice) || Double.isNaN(shares)
                || Double.isInfinite(startPrice) || Double.isInfinite(shares)) {
            return Double.NaN;
        }
        double safeMin = Math.max(0.01, minPrice);
        if (startPrice <= safeMin) {
            return safeMin * shares;
        }
        double maxDropExponent = Math.min(MAX_EXPONENT_PER_TRADE, Math.log(startPrice / safeMin));
        double desiredExponent = IMPACT_K * shares;
        if (desiredExponent <= maxDropExponent) {
            if (desiredExponent < 1e-9) {
                return startPrice * shares;
            }
            return startPrice * (-Math.expm1(-desiredExponent)) / IMPACT_K;
        }
        double sharesBeforeFloor = maxDropExponent / IMPACT_K;
        double payoutBeforeFloor = maxDropExponent < 1e-9
                ? startPrice * sharesBeforeFloor
                : startPrice * (-Math.expm1(-maxDropExponent)) / IMPACT_K;
        double remainingShares = Math.max(0.0, shares - sharesBeforeFloor);
        return payoutBeforeFloor + (remainingShares * safeMin);
    }

    public static double calculateSellNewPrice(double startPrice, double shares, double minPrice) {
        double exponent = Math.min(MAX_EXPONENT_PER_TRADE, IMPACT_K * shares);
        return Math.max(minPrice, startPrice * Math.exp(-exponent));
    }

    @Override
    public CompletableFuture<Boolean> buySharesAsync(Player player, String commodity, double shares) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (player == null || commodity == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(shares) || failoverManager == null) {
            future.complete(false);
            return future;
        }
        String comm = commodity.toLowerCase();
        String lockKey = player.getUniqueId() + ":" + comm;
        if (!activeShareTransactions.add(lockKey)) {
            future.complete(false);
            return future;
        }
        future.whenComplete((res, ex) -> activeShareTransactions.remove(lockKey));

        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            java.util.concurrent.Semaphore sem = commodityLocks.computeIfAbsent(comm, k -> new java.util.concurrent.Semaphore(1, true));
            boolean acquired = false;
            try {
                acquired = sem.tryAcquire(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (!acquired) {
                future.complete(false);
                return;
            }
            final boolean[] released = new boolean[1];
            Runnable releaseSem = () -> {
                if (!released[0]) {
                    released[0] = true;
                    sem.release();
                }
            };
            future.whenComplete((r, ex) -> releaseSem.run());

            try {
                double price = failoverManager.getCommodityPrice(comm);
                if (price <= 0.0) {
                    future.complete(false);
                    return;
                }
                double rawCost = calculateBuyCost(price, shares);
                double feePercent = Math.max(0.0, plugin.getConfig().getDouble("stocks.trading-fee-percent", 0.5));
                double cost = net.milkbowl.vault.util.MoneyMath.multiply(rawCost, 1.0 + (feePercent / 100.0));
                if (!net.milkbowl.vault.util.MoneyMath.isValidPositive(cost)) {
                    future.complete(false);
                    return;
                }
                double newPrice = calculateBuyNewPrice(price, shares);
                Economy econ = getEconomy();
                if (econ == null) {
                    future.complete(false);
                    return;
                }
                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                    try {
                        if (econ.getBalance(player) < cost) {
                            future.complete(false);
                            return;
                        }
                        EconomyResponse wRes = econ.withdrawPlayer(player, cost);
                        if (wRes.transactionSuccess()) {
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                try {
                                    failoverManager.addPlayerStockSharesAtomic(player.getUniqueId(), comm, shares);
                                    failoverManager.updateCommodityPrice(comm, newPrice);
                                    net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
                                        Bukkit.getPluginManager().callEvent(new VaultStockPriceChangeEvent(comm, price, newPrice));
                                    });
                                    failoverManager.savePlayerTransaction(player.getUniqueId(), "WITHDRAW_STOCK_BUY", "default", cost, comm.toUpperCase());
                                    future.complete(true);
                                } catch (Exception e) {
                                    future.completeExceptionally(e);
                                }
                            });
                        } else {
                            future.complete(false);
                        }
                    } catch (Exception e) {
                        future.completeExceptionally(e);
                    }
                });
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    @Override
    public CompletableFuture<Boolean> sellSharesAsync(Player player, String commodity, double shares) {
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        if (player == null || commodity == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(shares) || failoverManager == null) {
            future.complete(false);
            return future;
        }
        String comm = commodity.toLowerCase();
        String lockKey = player.getUniqueId() + ":" + comm;
        if (!activeShareTransactions.add(lockKey)) {
            future.complete(false);
            return future;
        }
        future.whenComplete((res, ex) -> activeShareTransactions.remove(lockKey));

        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            java.util.concurrent.Semaphore sem = commodityLocks.computeIfAbsent(comm, k -> new java.util.concurrent.Semaphore(1, true));
            boolean acquired = false;
            try {
                acquired = sem.tryAcquire(2, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (!acquired) {
                future.complete(false);
                return;
            }
            final boolean[] released = new boolean[1];
            Runnable releaseSem = () -> {
                if (!released[0]) {
                    released[0] = true;
                    sem.release();
                }
            };
            future.whenComplete((r, ex) -> releaseSem.run());

            try {
                double price = failoverManager.getCommodityPrice(comm);
                if (price <= 0.0) {
                    future.complete(false);
                    return;
                }
                double minPrice = MarketPriceEngine.MIN_PRICES.getOrDefault(comm, 1.0);
                double rawPayout = calculateSellPayout(price, shares, minPrice);
                double feePercent = Math.max(0.0, plugin.getConfig().getDouble("stocks.trading-fee-percent", 0.5));
                double payout = net.milkbowl.vault.util.MoneyMath.multiply(rawPayout, Math.max(0.0, 1.0 - (feePercent / 100.0)));
                double newPrice = calculateSellNewPrice(price, shares, minPrice);
                if (!net.milkbowl.vault.util.MoneyMath.isValidNonNegative(payout)) {
                    future.complete(false);
                    return;
                }
                Economy econ = getEconomy();
                if (econ == null) {
                    future.complete(false);
                    return;
                }
                // Atomically deduct shares in DB BEFORE depositing money to prevent double-spend/duplication
                if (!failoverManager.deductPlayerStockSharesAtomic(player.getUniqueId(), comm, shares)) {
                    future.complete(false);
                    return;
                }
                failoverManager.updateCommodityPrice(comm, newPrice);

                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                    try {
                        EconomyResponse dRes = econ.depositPlayer(player, payout);
                        if (dRes.transactionSuccess()) {
                            net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
                                Bukkit.getPluginManager().callEvent(new VaultStockPriceChangeEvent(comm, price, newPrice));
                            });
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                failoverManager.savePlayerTransaction(player.getUniqueId(), "DEPOSIT_STOCK_SELL", "default", payout, comm.toUpperCase());
                            });
                            future.complete(true);
                        } else {
                            // Rollback shares and price before releasing the commodity semaphore via future completion
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                try {
                                    failoverManager.addPlayerStockSharesAtomic(player.getUniqueId(), comm, shares);
                                    failoverManager.updateCommodityPrice(comm, price);
                                } finally {
                                    future.complete(false);
                                }
                            });
                        }
                    } catch (Exception e) {
                        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                            try {
                                failoverManager.addPlayerStockSharesAtomic(player.getUniqueId(), comm, shares);
                                failoverManager.updateCommodityPrice(comm, price);
                            } finally {
                                future.completeExceptionally(e);
                            }
                        });
                    }
                });
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }
}
