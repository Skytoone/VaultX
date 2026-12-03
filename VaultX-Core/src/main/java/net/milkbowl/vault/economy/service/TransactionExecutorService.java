package net.milkbowl.vault.economy.service;

import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.events.VaultPreTransactionEvent;
import net.milkbowl.vault.economy.events.VaultTransactionEvent;
import net.milkbowl.vault.economy.events.VaultTransactionEvent.TransactionType;
import net.milkbowl.vault.redis.VaultRedisManager;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.StripedLock;
import net.milkbowl.vault.util.VaultXVisuals;

public class TransactionExecutorService {

    @FunctionalInterface
    public interface EconomyTransaction {
        EconomyResponse execute() throws Exception;
    }

    private final Plugin plugin;
    private final BalanceCacheManager balanceCacheManager;
    private final boolean debugTransactions;
    private final StripedLock localLocks = new StripedLock();

    public TransactionExecutorService(Plugin plugin, BalanceCacheManager balanceCacheManager, boolean debugTransactions) {
        this.plugin = plugin;
        this.balanceCacheManager = balanceCacheManager;
        this.debugTransactions = debugTransactions;
    }

    public EconomyResponse executeTransaction(
            OfflinePlayer player,
            double amount,
            String currency,
            String type,
            TransactionType eventType,
            Function<OfflinePlayer, Double> balanceSupplier,
            Function<String, Double> currencyBalanceSupplier,
            EconomyTransaction transaction) {
        return executeTransaction(player, null, amount, currency, type, eventType, balanceSupplier, currencyBalanceSupplier, transaction);
    }

    public EconomyResponse executeTransaction(
            OfflinePlayer player,
            OfflinePlayer targetPlayer,
            double amount,
            String currency,
            String type,
            TransactionType eventType,
            Function<OfflinePlayer, Double> balanceSupplier,
            Function<String, Double> currencyBalanceSupplier,
            EconomyTransaction transaction) {

        if (balanceCacheManager.isRateLimited(player)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Rate limit exceeded");
        }
        if (player == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player cannot be null");
        }
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid transaction amount");
        }

        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockVal = null;
        String lockKey = null;
        ReentrantLock localLock;
        if (redisOnline) {
            lockVal = UUID.randomUUID().toString();
            lockKey = player.getUniqueId().toString() + ":" + (currency == null ? "default" : currency.toLowerCase());
            localLock = localLocks.getLock(lockKey);
        } else {
            localLock = localLocks.getLock(player.getUniqueId());
        }
        boolean locked = false;

        localLock.lock();
        double currentBalance = 0.0;
        boolean balanceFetched = false;
        try {
            if (redisOnline) {
                locked = redis.acquireLock(lockKey, lockVal, 3000);
                if (!locked) {
                    currentBalance = (currency == null) ? balanceSupplier.apply(player) : currencyBalanceSupplier.apply(currency);
                    return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, "Account lock active. Try again in a moment.");
                }
            }

            boolean hasPreListeners = VaultPreTransactionEvent.getHandlerList().getRegisteredListeners().length > 0;
            net.milkbowl.vault.security.TransactionFirewall firewall = net.milkbowl.vault.Vault.getFirewall();

            if (hasPreListeners || firewall != null) {
                currentBalance = (currency == null) ? balanceSupplier.apply(player) : currencyBalanceSupplier.apply(currency);
                balanceFetched = true;
            }

            if (hasPreListeners) {
                VaultPreTransactionEvent.TransactionType preType = switch (eventType) {
                    case DEPOSIT -> VaultPreTransactionEvent.TransactionType.DEPOSIT;
                    case WITHDRAW -> VaultPreTransactionEvent.TransactionType.WITHDRAW;
                    case TRANSFER -> VaultPreTransactionEvent.TransactionType.TRANSFER;
                    case SET -> VaultPreTransactionEvent.TransactionType.SET;
                };
                VaultPreTransactionEvent preEvent = new VaultPreTransactionEvent(player, targetPlayer, amount, currency, preType, findCallerPlugin());
                Bukkit.getPluginManager().callEvent(preEvent);
                if (preEvent.isCancelled()) {
                    return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, preEvent.getCancelReason());
                }
            }

            if (firewall != null) {
                if (!firewall.checkTransaction(player, amount, type, currentBalance)) {
                    return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, "Transaction blocked by safety firewall");
                }
            }

            EconomyResponse response = transaction.execute();
            if (response.transactionSuccess()) {
                balanceCacheManager.updateCache(player, currency, response.balance);
                triggerEventAsync(player, targetPlayer, amount, currency, eventType, response.balance);
                if (firewall != null) {
                    firewall.recordTransaction(player, amount);
                }
                Player onlinePlayer = player.getPlayer();
                if (onlinePlayer != null && onlinePlayer.isOnline()) {
                    FoliaScheduler.runEntitySync(plugin, onlinePlayer, () ->
                        VaultXVisuals.sendTransactionNotification(
                                onlinePlayer,
                                currency == null ? "default" : currency,
                                amount,
                                eventType == TransactionType.DEPOSIT
                        )
                    );
                }
            }
            return response;
        } catch (Exception e) {
            if (!balanceFetched) {
                try {
                    currentBalance = (currency == null) ? balanceSupplier.apply(player) : currencyBalanceSupplier.apply(currency);
                } catch (Exception ignored) {}
            }
            return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, "Transaction error: " + e.getMessage());
        } finally {
            if (redis != null && locked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
        }
    }

    public void triggerEventAsync(OfflinePlayer player, OfflinePlayer targetPlayer, double amount, String currency, TransactionType type, double newBalance) {
        boolean hasListeners = VaultTransactionEvent.getHandlerList().getRegisteredListeners().length > 0;
        var fm = net.milkbowl.vault.Vault.getFailoverManager();
        boolean hasFailover = fm != null && player != null;

        if (!hasListeners && !hasFailover && !debugTransactions) {
            return;
        }

        if (debugTransactions) {
            Bukkit.getLogger().info("[Vault Debug] Transaction: " + type + " " + amount + " ("
                    + (currency == null ? "default" : currency) + ") for player "
                    + (player != null ? player.getName() : "Unknown") + " | New Balance: " + newBalance);
        }

        String caller = findCallerPlugin();
        String curr = currency == null ? "default" : currency;
        FoliaScheduler.runAsync(plugin, () -> {
            if (hasListeners) {
                VaultTransactionEvent event = new VaultTransactionEvent(player, targetPlayer, amount, curr, type, caller, null, newBalance);
                Bukkit.getPluginManager().callEvent(event);
            }
            if (hasFailover) {
                fm.savePlayerTransaction(player.getUniqueId(), type.name(), curr, amount, caller);
            }
        });
    }

    private String findCallerPlugin() {
        if (!debugTransactions) return "VaultX";
        try {
            StackTraceElement[] stack = Thread.currentThread().getStackTrace();
            for (int i = 2; i < stack.length; i++) {
                String className = stack[i].getClassName();
                if (!className.startsWith("net.milkbowl.vault.economy") && !className.startsWith("java.lang")) {
                    int idx = className.indexOf('.', className.indexOf('.') + 1);
                    if (idx > 0) return className.substring(0, idx);
                    return className;
                }
            }
        } catch (Exception ignored) {}
        return "Unknown";
    }
}
