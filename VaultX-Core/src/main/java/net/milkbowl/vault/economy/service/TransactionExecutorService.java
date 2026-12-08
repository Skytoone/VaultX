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
    private final boolean resolveCallerForAudit;
    private final StripedLock localLocks = new StripedLock();

    public TransactionExecutorService(Plugin plugin, BalanceCacheManager balanceCacheManager, boolean debugTransactions) {
        this.plugin = plugin;
        this.balanceCacheManager = balanceCacheManager;
        this.debugTransactions = debugTransactions;
        boolean resolveAudit = false;
        try {
            if (plugin != null && plugin.getConfig() != null) {
                resolveAudit = plugin.getConfig().getBoolean("advanced.resolve-caller-plugin", false);
            }
        } catch (Throwable ignored) {
        }
        this.resolveCallerForAudit = resolveAudit;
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
        return executeTransaction(player, targetPlayer, amount, currency, type, eventType, null, balanceSupplier, currencyBalanceSupplier, transaction);
    }

    public EconomyResponse executeTransaction(
            OfflinePlayer player,
            OfflinePlayer targetPlayer,
            double amount,
            String currency,
            String type,
            TransactionType eventType,
            String reason,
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
        String currNorm = currency == null ? "default" : currency.toLowerCase();

        UUID firstUuid = player.getUniqueId();
        UUID secondUuid = (targetPlayer != null && !targetPlayer.getUniqueId().equals(firstUuid))
                ? targetPlayer.getUniqueId()
                : null;
        if (secondUuid != null && firstUuid.compareTo(secondUuid) > 0) {
            UUID tmp = firstUuid;
            firstUuid = secondUuid;
            secondUuid = tmp;
        }

        String firstKey = redisOnline ? (firstUuid + ":" + currNorm) : null;
        String secondKey = (redisOnline && secondUuid != null) ? (secondUuid + ":" + currNorm) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;

        int firstIdx = redisOnline ? localLocks.getStripeIndex(firstKey) : localLocks.getStripeIndex(firstUuid);
        int secondIdx = (secondUuid != null)
                ? (redisOnline ? localLocks.getStripeIndex(secondKey) : localLocks.getStripeIndex(secondUuid))
                : -1;

        final ReentrantLock firstLocal;
        final ReentrantLock secondLocal;
        if (secondIdx == -1 || secondIdx == firstIdx) {
            firstLocal = localLocks.getLockByIndex(firstIdx);
            secondLocal = null;
        } else {
            int lowIdx = Math.min(firstIdx, secondIdx);
            int highIdx = Math.max(firstIdx, secondIdx);
            firstLocal = localLocks.getLockByIndex(lowIdx);
            secondLocal = localLocks.getLockByIndex(highIdx);
        }

        boolean firstRedisLocked = false;
        boolean secondRedisLocked = false;

        firstLocal.lock();
        if (secondLocal != null) {
            secondLocal.lock();
        }
        double currentBalance = 0.0;
        boolean balanceFetched = false;
        try {
            if (redisOnline) {
                firstRedisLocked = redis.acquireLock(firstKey, lockVal, 3000);
                if (!firstRedisLocked) {
                    currentBalance = (currency == null) ? balanceSupplier.apply(player) : currencyBalanceSupplier.apply(currency);
                    return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, "Account lock active. Try again in a moment.");
                }
                if (secondKey != null) {
                    secondRedisLocked = redis.acquireLock(secondKey, lockVal, 3000);
                    if (!secondRedisLocked) {
                        currentBalance = (currency == null) ? balanceSupplier.apply(player) : currencyBalanceSupplier.apply(currency);
                        return new EconomyResponse(0, currentBalance, EconomyResponse.ResponseType.FAILURE, "Target account lock active. Try again in a moment.");
                    }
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
                triggerEventAsync(player, targetPlayer, amount, currency, eventType, reason, response.balance);
                if (firewall != null) {
                    firewall.recordTransaction(player, amount);
                }
                if (VaultXVisuals.areNotificationsEnabled()) {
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
            if (redis != null && secondRedisLocked) {
                redis.releaseLock(secondKey, lockVal);
            }
            if (redis != null && firstRedisLocked) {
                redis.releaseLock(firstKey, lockVal);
            }
            if (secondLocal != null) {
                secondLocal.unlock();
            }
            firstLocal.unlock();
        }
    }

    /**
     * Executes an account-scoped operation (such as setCurrencyBalance) under local + Redis lock.
     */
    public EconomyResponse executeLocked(OfflinePlayer player, String currency, EconomyTransaction action) {
        if (player == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player cannot be null");
        }
        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockKey = redisOnline ? (player.getUniqueId() + ":" + (currency == null ? "default" : currency.toLowerCase())) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;
        ReentrantLock localLock = redisOnline ? localLocks.getLock(lockKey) : localLocks.getLock(player.getUniqueId());
        boolean redisLocked = false;

        localLock.lock();
        try {
            if (redisOnline) {
                redisLocked = redis.acquireLock(lockKey, lockVal, 3000);
                if (!redisLocked) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Account lock active. Try again in a moment.");
                }
            }
            return action.execute();
        } catch (Exception e) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Transaction error: " + e.getMessage());
        } finally {
            if (redis != null && redisLocked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
        }
    }

    public void triggerEventAsync(OfflinePlayer player, OfflinePlayer targetPlayer, double amount, String currency, TransactionType type, double newBalance) {
        triggerEventAsync(player, targetPlayer, amount, currency, type, null, newBalance);
    }

    public void triggerEventAsync(OfflinePlayer player, OfflinePlayer targetPlayer, double amount, String currency, TransactionType type, String reason, double newBalance) {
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

        String caller = (hasListeners || debugTransactions || resolveCallerForAudit) ? findCallerPlugin() : "VaultX";
        String curr = currency == null ? "default" : currency;
        FoliaScheduler.runAsync(plugin, () -> {
            if (hasListeners) {
                VaultTransactionEvent event = new VaultTransactionEvent(player, targetPlayer, amount, curr, type, caller, reason, newBalance);
                Bukkit.getPluginManager().callEvent(event);
            }
            if (hasFailover) {
                fm.savePlayerTransaction(player.getUniqueId(), type.name(), curr, amount, caller);
            }
        });
    }

    private static final StackWalker CALLER_WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    private String findCallerPlugin() {
        try {
            return CALLER_WALKER.walk(frames -> frames
                    .map(StackWalker.StackFrame::getDeclaringClass)
                    .filter(cls -> {
                        String name = cls.getName();
                        return !name.startsWith("net.milkbowl.vault.")
                                && !name.startsWith("fr.skynex.vaultx.")
                                && !name.startsWith("java.")
                                && !name.startsWith("jdk.")
                                && !name.startsWith("sun.");
                    })
                    .findFirst()
                    .map(cls -> {
                        try {
                            if (Bukkit.getServer() != null) {
                                return org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(cls).getName();
                            }
                        } catch (Throwable ignored) {
                        }
                        String className = cls.getName();
                        int firstDot = className.indexOf('.');
                        int secondDot = firstDot > 0 ? className.indexOf('.', firstDot + 1) : -1;
                        return secondDot > 0 ? className.substring(0, secondDot) : className;
                    })
                    .orElse("VaultX"));
        } catch (Throwable ignored) {
            return "VaultX";
        }
    }
}
