package net.milkbowl.vault.economy.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.events.VaultBankTransactionEvent;
import net.milkbowl.vault.economy.events.VaultBankTransactionEvent.BankTransactionType;
import net.milkbowl.vault.redis.VaultPostgresManager;
import net.milkbowl.vault.redis.VaultRedisManager;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.StripedLock;
import net.milkbowl.vault.util.UUIDCache;

/**
 * Manages native and delegated bank accounts, bank balance caches, and bank operations.
 */
public class BankEconomyService {

    private static final int MAX_BANK_CACHE_SIZE = 5000;

    private final Plugin plugin;
    private final boolean nativeBanks;
    private final Map<String, Double> bankBalances = new ConcurrentHashMap<>();
    private final StripedLock bankLocks = new StripedLock();

    public BankEconomyService(Plugin plugin, boolean nativeBanks) {
        this.plugin = plugin;
        this.nativeBanks = nativeBanks;
    }

    public boolean hasBankSupport(Economy delegate) {
        if (nativeBanks)
            return true;
        return delegate != null ? delegate.hasBankSupport() : false;
    }

    public Map<String, Double> getBankBalances() {
        return bankBalances;
    }

    public void updateBankCacheFromRedis(String bankName, double balance) {
        bankBalances.put(bankName.toLowerCase(), balance);
    }

    public void removeBankCache(String bankName) {
        if (bankName != null) {
            bankBalances.remove(bankName.toLowerCase());
        }
    }

    public void preloadBanks() {
        if (!nativeBanks)
            return;
        FoliaScheduler.runAsync(plugin, () -> {
            try {
                // 1. Load from local database (SQLite/MySQL)
                Map<String, Double> localBanks = Vault.getFailoverManager().loadAllBanks();
                if (localBanks != null) {
                    for (Map.Entry<String, Double> entry : localBanks.entrySet()) {
                        bankBalances.put(entry.getKey().toLowerCase(), entry.getValue());
                    }
                }

                // 2. If Redis is enabled and online, bulk-load from Redis in a single HGETALL round-trip
                VaultRedisManager redis = VaultRedisManager.getInstance();
                if (redis != null && redis.isOnline()) {
                    Map<String, Double> redisBanks = redis.getAllBankBalances();
                    if (redisBanks != null) {
                        for (Map.Entry<String, Double> entry : redisBanks.entrySet()) {
                            bankBalances.put(entry.getKey().toLowerCase(), entry.getValue());
                        }
                    }
                }
                plugin.getLogger().info("[VaultX] Preloaded " + bankBalances.size() + " banks into memory cache.");
            } catch (Exception e) {
                plugin.getLogger().warning("[VaultX] Failed to preload banks: " + e.getMessage());
            }
        });
    }

    public double getBankBalanceNative(String name) {
        if (name == null) return 0.0;
        String key = name.toLowerCase();
        Double cached = bankBalances.get(key);
        if (cached != null) {
            return cached;
        }
        VaultRedisManager redis = VaultRedisManager.getInstance();
        if (redis != null && redis.isOnline()) {
            double bal = redis.getBankBalance(name);
            if (bal != 0.0 && bankBalances.size() < MAX_BANK_CACHE_SIZE) {
                bankBalances.put(key, bal);
            }
            return bal;
        }
        double bal = Vault.getFailoverManager() != null ? Vault.getFailoverManager().getBankBalance(name) : 0.0;
        if (bal != 0.0 && bankBalances.size() < MAX_BANK_CACHE_SIZE) {
            bankBalances.put(key, bal);
        }
        return bal;
    }

    private boolean acquireRedisBankLock(VaultRedisManager redis, String lockKey, String lockVal, int maxRetries, long retryDelayMs) {
        if (Bukkit.isPrimaryThread()) {
            return redis.acquireLock(lockKey, lockVal, 3000);
        }
        return redis.acquireLockWithRetry(lockKey, lockVal, 3000, maxRetries, retryDelayMs);
    }

    public EconomyResponse createBank(String name, String player, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.createBank(name, player);
        if (name == null || name.trim().isEmpty())
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank name");
        String key = name.toLowerCase();
        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockKey = redisOnline ? ("bank:" + key) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;
        boolean locked = false;

        ReentrantLock localLock = bankLocks.getLock(key);
        localLock.lock();
        VaultBankTransactionEvent pendingEvent = null;
        try {
            if (redisOnline) {
                locked = acquireRedisBankLock(redis, lockKey, lockVal, 3, 25);
                if (!locked) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank lock active. Try again in a moment.");
                }
            }

            if (bankBalances.containsKey(key))
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank exists");

            if (Vault.getFailoverManager() != null && Vault.getFailoverManager().getBankBalance(name) > 0) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank exists");
            }

            bankBalances.put(key, 0.0);

            UUID ownerUuid = null;
            if (player != null && !player.isEmpty()) {
                try {
                    ownerUuid = UUID.fromString(player);
                } catch (IllegalArgumentException ignored) {
                    OfflinePlayer op = UUIDCache.getOfflinePlayerFast(player);
                    if (op != null) {
                        ownerUuid = op.getUniqueId();
                    }
                }
            }
            if (ownerUuid != null && Vault.getFailoverManager() != null) {
                Vault.getFailoverManager().createBankAccount(name, ownerUuid);
            }

            VaultPostgresManager postgres = VaultPostgresManager.getInstance();
            if (redis != null && redis.isOnline()) {
                redis.setBankBalanceSync(name, 0.0);
            } else if (postgres != null) {
                postgres.setBankBalance(name, 0.0);
                if (Vault.getFailoverManager() != null) {
                    Vault.getFailoverManager().saveBankBalance(name, 0.0);
                }
            } else if (Vault.getFailoverManager() != null) {
                Vault.getFailoverManager().saveBankBalance(name, 0.0);
            }
            pendingEvent = new VaultBankTransactionEvent(name, player, 0.0, BankTransactionType.CREATE_BANK, 0.0);
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        } finally {
            if (redis != null && locked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
            if (pendingEvent != null) {
                Bukkit.getPluginManager().callEvent(pendingEvent);
            }
        }
    }

    public EconomyResponse createBank(String name, OfflinePlayer player, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.createBank(name, player);
        return createBank(name, player != null ? (player.getName() != null ? player.getName() : player.getUniqueId().toString()) : "", delegate);
    }

    public EconomyResponse deleteBank(String name, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.deleteBank(name);
        if (name == null)
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank name");
        String key = name.toLowerCase();
        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockKey = redisOnline ? ("bank:" + key) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;
        boolean locked = false;

        ReentrantLock localLock = bankLocks.getLock(key);
        localLock.lock();
        VaultBankTransactionEvent pendingEvent = null;
        try {
            if (redisOnline) {
                locked = acquireRedisBankLock(redis, lockKey, lockVal, 3, 25);
                if (!locked) {
                    return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Bank lock active. Try again in a moment.");
                }
            }

            bankBalances.remove(key);
            VaultPostgresManager postgres = VaultPostgresManager.getInstance();
            if (redis != null && redis.isOnline()) {
                redis.deleteBankFromRedis(name);
            }
            if (postgres != null) {
                postgres.setBankBalance(name, 0.0);
            }
            if (Vault.getFailoverManager() != null) {
                Vault.getFailoverManager().deleteBankAccount(name);
            }
            pendingEvent = new VaultBankTransactionEvent(name, (String) null, 0.0, BankTransactionType.DELETE_BANK, 0.0);
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.SUCCESS, "");
        } finally {
            if (redis != null && locked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
            if (pendingEvent != null) {
                Bukkit.getPluginManager().callEvent(pendingEvent);
            }
        }
    }

    public EconomyResponse bankBalance(String name, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.bankBalance(name);
        return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.SUCCESS, "");
    }

    public EconomyResponse bankHas(String name, double amount, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.bankHas(name, amount);
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0)
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.FAILURE, "Invalid amount");
        double bal = getBankBalanceNative(name);
        if (bal >= amount)
            return new EconomyResponse(0, bal, EconomyResponse.ResponseType.SUCCESS, "");
        return new EconomyResponse(0, bal, EconomyResponse.ResponseType.FAILURE, "Not enough funds");
    }

    public EconomyResponse bankWithdraw(String name, double amount, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.bankWithdraw(name, amount);
        if (name == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.FAILURE, "Invalid transaction amount");
        }
        String key = name.toLowerCase();
        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockKey = redisOnline ? ("bank:" + key) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;
        boolean locked = false;

        ReentrantLock localLock = bankLocks.getLock(key);
        localLock.lock();
        VaultBankTransactionEvent pendingEvent = null;
        try {
            if (redisOnline) {
                locked = acquireRedisBankLock(redis, lockKey, lockVal, 4, 30);
                if (!locked) {
                    return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.FAILURE, "Bank account lock active. Try again in a moment.");
                }
            }

            double bal;
            if (redis != null && redis.isOnline()) {
                bal = redis.getBankBalance(name);
                if (net.milkbowl.vault.util.MoneyMath.compare(bal, amount) >= 0) {
                    bal = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(bal, amount);
                    bankBalances.put(key, bal);
                    redis.setBankBalanceSync(name, bal);
                    pendingEvent = new VaultBankTransactionEvent(name, (String) null, amount, BankTransactionType.WITHDRAW, bal);
                    return new EconomyResponse(amount, bal, EconomyResponse.ResponseType.SUCCESS, "");
                }
                return new EconomyResponse(0, bal, EconomyResponse.ResponseType.FAILURE, "Not enough funds");
            } else if (Vault.getFailoverManager() != null && Vault.getFailoverManager().getDbManager() != null) {
                boolean success = Vault.getFailoverManager().withdrawBankBalanceAtomic(name, amount);
                if (success) {
                    bal = Vault.getFailoverManager().getBankBalance(name);
                    bankBalances.put(key, bal);
                    VaultPostgresManager postgres = VaultPostgresManager.getInstance();
                    if (postgres != null) {
                        postgres.setBankBalance(name, bal);
                    }
                    pendingEvent = new VaultBankTransactionEvent(name, (String) null, amount, BankTransactionType.WITHDRAW, bal);
                    return new EconomyResponse(amount, bal, EconomyResponse.ResponseType.SUCCESS, "");
                } else {
                    bal = Vault.getFailoverManager().getBankBalance(name);
                    bankBalances.put(key, bal);
                    return new EconomyResponse(0, bal, EconomyResponse.ResponseType.FAILURE, "Not enough funds");
                }
            } else {
                bal = getBankBalanceNative(name);
                if (net.milkbowl.vault.util.MoneyMath.compare(bal, amount) >= 0) {
                    bal = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(bal, amount);
                    bankBalances.put(key, bal);
                    if (Vault.getFailoverManager() != null) {
                        Vault.getFailoverManager().saveBankBalance(name, bal);
                    }
                    pendingEvent = new VaultBankTransactionEvent(name, (String) null, amount, BankTransactionType.WITHDRAW, bal);
                    return new EconomyResponse(amount, bal, EconomyResponse.ResponseType.SUCCESS, "");
                }
                return new EconomyResponse(0, bal, EconomyResponse.ResponseType.FAILURE, "Not enough funds");
            }
        } finally {
            if (redis != null && locked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
            if (pendingEvent != null) {
                Bukkit.getPluginManager().callEvent(pendingEvent);
            }
        }
    }

    public EconomyResponse bankDeposit(String name, double amount, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.bankDeposit(name, amount);
        if (name == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.FAILURE, "Invalid transaction amount");
        }
        String key = name.toLowerCase();
        VaultRedisManager redis = VaultRedisManager.getInstance();
        boolean redisOnline = redis != null && redis.isOnline();
        String lockKey = redisOnline ? ("bank:" + key) : null;
        String lockVal = redisOnline ? UUID.randomUUID().toString() : null;
        boolean locked = false;

        ReentrantLock localLock = bankLocks.getLock(key);
        localLock.lock();
        VaultBankTransactionEvent pendingEvent = null;
        try {
            if (redisOnline) {
                locked = acquireRedisBankLock(redis, lockKey, lockVal, 4, 30);
                if (!locked) {
                    return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.FAILURE, "Bank account lock active. Try again in a moment.");
                }
            }

            double bal;
            if (redis != null && redis.isOnline()) {
                bal = net.milkbowl.vault.util.MoneyMath.add(redis.getBankBalance(name), amount);
                bankBalances.put(key, bal);
                redis.setBankBalanceSync(name, bal);
            } else if (Vault.getFailoverManager() != null && Vault.getFailoverManager().getDbManager() != null) {
                Vault.getFailoverManager().depositBankBalanceAtomic(name, amount);
                bal = Vault.getFailoverManager().getBankBalance(name);
                bankBalances.put(key, bal);
            } else {
                bal = net.milkbowl.vault.util.MoneyMath.add(getBankBalanceNative(name), amount);
                bankBalances.put(key, bal);
                if (Vault.getFailoverManager() != null) {
                    Vault.getFailoverManager().saveBankBalance(name, bal);
                }
            }
            VaultPostgresManager postgres = VaultPostgresManager.getInstance();
            if (postgres != null) {
                postgres.setBankBalance(name, bal);
            }
            pendingEvent = new VaultBankTransactionEvent(name, (String) null, amount, BankTransactionType.DEPOSIT, bal);
            return new EconomyResponse(amount, bal, EconomyResponse.ResponseType.SUCCESS, "");
        } finally {
            if (redis != null && locked) {
                redis.releaseLock(lockKey, lockVal);
            }
            localLock.unlock();
            if (pendingEvent != null) {
                Bukkit.getPluginManager().callEvent(pendingEvent);
            }
        }
    }

    private UUID resolvePlayerUuid(String playerName) {
        if (playerName == null || playerName.isEmpty()) return null;
        try {
            return UUID.fromString(playerName);
        } catch (IllegalArgumentException ignored) {
            OfflinePlayer op = UUIDCache.getOfflinePlayerFast(playerName);
            return op != null ? op.getUniqueId() : null;
        }
    }

    public EconomyResponse isBankOwner(String name, String playerName, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.isBankOwner(name, playerName);
        if (name == null || playerName == null || playerName.isEmpty())
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank or player");
        UUID uuid = resolvePlayerUuid(playerName);
        if (uuid == null || Vault.getFailoverManager() == null)
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player or bank not found");
        UUID owner = Vault.getFailoverManager().getBankAccountOwner(name);
        if (owner != null && owner.equals(uuid)) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.SUCCESS, "");
        }
        String role = Vault.getFailoverManager().getBankRole(name, uuid);
        if ("OWNER".equalsIgnoreCase(role)) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.SUCCESS, "");
        }
        return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player is not the bank owner");
    }

    public EconomyResponse isBankOwner(String name, OfflinePlayer player, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.isBankOwner(name, player);
        return isBankOwner(name, player != null ? player.getUniqueId().toString() : null, delegate);
    }

    public EconomyResponse isBankMember(String name, String playerName, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.isBankMember(name, playerName);
        if (name == null || playerName == null || playerName.isEmpty())
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank or player");
        UUID uuid = resolvePlayerUuid(playerName);
        if (uuid == null || Vault.getFailoverManager() == null)
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player or bank not found");
        String role = Vault.getFailoverManager().getBankRole(name, uuid);
        if (role != null && !role.toUpperCase().startsWith("INVITED_")) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.SUCCESS, "");
        }
        UUID owner = Vault.getFailoverManager().getBankAccountOwner(name);
        if (owner != null && owner.equals(uuid)) {
            return new EconomyResponse(0, getBankBalanceNative(name), EconomyResponse.ResponseType.SUCCESS, "");
        }
        return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player is not a bank member");
    }

    public EconomyResponse isBankMember(String name, OfflinePlayer player, Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.isBankMember(name, player);
        return isBankMember(name, player != null ? player.getUniqueId().toString() : null, delegate);
    }

    public List<String> getBanks(Economy delegate) {
        if (!nativeBanks && delegate != null)
            return delegate.getBanks();
        return new ArrayList<>(bankBalances.keySet());
    }

    public void clear() {
        bankBalances.clear();
    }
}
