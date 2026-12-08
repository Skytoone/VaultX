package net.milkbowl.vault.economy.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.redis.VaultPostgresManager;
import net.milkbowl.vault.redis.VaultRedisManager;
import net.milkbowl.vault.util.FoliaScheduler;

/**
 * Service encapsulating high-performance O(1) in-memory balance caching,
 * rate limiting state machine, and cleanup routines.
 */
public class BalanceCacheManager {

    public record CacheEntry(double balance, long timestamp) {
    }

    private final Plugin plugin;
    private final boolean useCache;
    private final boolean rateLimiterEnabled;
    private final int maxTps;
    private final int cooldownSeconds;
    private final long onlineCacheTtlMs;

    public record RateLimitState(long windowStart, int count, long blockUntil) {
    }

    private final Map<UUID, Map<String, CacheEntry>> balanceCache = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, CacheEntry>> offlineBalanceCache = new ConcurrentHashMap<>();
    private static final long OFFLINE_CACHE_TTL_MS = 10000L;
    private static final long NEGATIVE_CACHE_TTL_MS = 30000L;

    private final Map<UUID, Long> negativeAccountCache = new ConcurrentHashMap<>();

    private static final int MAX_OFFLINE_CACHE_SIZE = 5000;
    private static final int MAX_NEGATIVE_CACHE_SIZE = 5000;

    private final Map<UUID, RateLimitState> rateLimitMap = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> onlinePlayers = ConcurrentHashMap.newKeySet();

    private final LongAdder cacheHits = new LongAdder();
    private final LongAdder cacheMisses = new LongAdder();

    private final BukkitTask cleanupTask;

    public BalanceCacheManager(Plugin plugin, boolean useCache, boolean rateLimiterEnabled,
                               int maxTps, int cooldownSeconds) {
        this.plugin = plugin;
        this.useCache = useCache;
        this.rateLimiterEnabled = rateLimiterEnabled;
        this.maxTps = maxTps;
        this.cooldownSeconds = cooldownSeconds;
        this.onlineCacheTtlMs = plugin != null ? plugin.getConfig().getLong("economy.cache-ttl-ms", 1000L) : 1000L;

        // Clean up rate limiting state and expired cache entries every 30 seconds
        this.cleanupTask = FoliaScheduler.runTimerAsync(plugin, () -> {
            long now = System.currentTimeMillis();

            if (this.useCache) {
                balanceCache.entrySet().removeIf(entry -> {
                    UUID uuid = entry.getKey();
                    if (!onlinePlayers.contains(uuid)) {
                        return true;
                    }
                    Map<String, CacheEntry> inner = entry.getValue();
                    if (inner != null) {
                        inner.entrySet().removeIf(e -> (now - e.getValue().timestamp) > (onlineCacheTtlMs * 10));
                        return inner.isEmpty();
                    }
                    return true;
                });

                offlineBalanceCache.entrySet().removeIf(entry -> {
                    Map<String, CacheEntry> inner = entry.getValue();
                    if (inner != null) {
                        inner.entrySet().removeIf(e -> (now - e.getValue().timestamp) > OFFLINE_CACHE_TTL_MS);
                        return inner.isEmpty();
                    }
                    return true;
                });
            }

            negativeAccountCache.values().removeIf(expiry -> now > expiry);

            rateLimitMap.entrySet().removeIf(e -> {
                RateLimitState state = e.getValue();
                if (state == null) return true;
                boolean windowExpired = (now - state.windowStart()) > 1000L;
                boolean blockExpired = state.blockUntil() > 0 && now > state.blockUntil();
                return windowExpired && (state.blockUntil() == 0 || blockExpired);
            });
        }, 300L, 300L);
    }

    public boolean isUseCache() {
        return useCache;
    }

    public long getOnlineCacheTtlMs() {
        return onlineCacheTtlMs;
    }

    public long getCacheHits() {
        return cacheHits.sum();
    }

    public long getCacheMisses() {
        return cacheMisses.sum();
    }

    public void recordHit() {
        cacheHits.increment();
    }

    public void recordMiss() {
        cacheMisses.increment();
    }

    public Map<UUID, Map<String, CacheEntry>> getBalanceCache() {
        return balanceCache;
    }

    public Map<UUID, Map<String, CacheEntry>> getOfflineBalanceCache() {
        return offlineBalanceCache;
    }

    public Map<UUID, Long> getNegativeAccountCache() {
        return negativeAccountCache;
    }

    public boolean isRateLimited(OfflinePlayer player) {
        if (!rateLimiterEnabled || player == null)
            return false;
        UUID uuid = player.getUniqueId();
        long now = System.currentTimeMillis();
        boolean[] isLimited = new boolean[1];
        int[] newlyExceededCount = new int[1];

        rateLimitMap.compute(uuid, (key, state) -> {
            if (state != null && state.blockUntil() > 0) {
                if (now < state.blockUntil()) {
                    isLimited[0] = true;
                    return state;
                }
            }
            if (state == null || (now - state.windowStart()) > 1000L) {
                return new RateLimitState(now, 1, 0L);
            }
            int newCount = state.count() + 1;
            if (newCount > maxTps) {
                long blockedUntil = now + (cooldownSeconds * 1000L);
                isLimited[0] = true;
                newlyExceededCount[0] = newCount;
                return new RateLimitState(state.windowStart(), newCount, blockedUntil);
            }
            return new RateLimitState(state.windowStart(), newCount, 0L);
        });

        if (newlyExceededCount[0] > 0) {
            if (player.isOnline()) {
                plugin.getLogger().warning("[Vault Security] Player " + player.getName()
                        + " exceeded transaction rate limit! Blocked for " + cooldownSeconds + "s.");
            }
            if (net.milkbowl.vault.Vault.getFirewall() != null) {
                net.milkbowl.vault.Vault.getFirewall().notifyRateLimit(player, newlyExceededCount[0], maxTps, cooldownSeconds);
            }
        }

        return isLimited[0];
    }

    public void invalidateCache(OfflinePlayer player) {
        if (player != null) {
            UUID uuid = player.getUniqueId();
            onlinePlayers.remove(uuid);
            rateLimitMap.remove(uuid);
            negativeAccountCache.remove(uuid);
            if (useCache) {
                balanceCache.remove(uuid);
                offlineBalanceCache.remove(uuid);
            }
        }
    }

    public void purgePlayerCache(UUID uuid) {
        if (uuid == null)
            return;
        onlinePlayers.remove(uuid);
        balanceCache.remove(uuid);
        offlineBalanceCache.remove(uuid);
        negativeAccountCache.remove(uuid);
        rateLimitMap.remove(uuid);
    }

    public void onPlayerJoin(Player player, Runnable warmCacheTask) {
        if (player == null) return;
        UUID uuid = player.getUniqueId();
        onlinePlayers.add(uuid);
        Map<String, CacheEntry> offlineBals = offlineBalanceCache.remove(uuid);
        if (offlineBals != null) {
            balanceCache.put(uuid, new ConcurrentHashMap<>(offlineBals));
        } else {
            FoliaScheduler.runAsync(plugin, warmCacheTask);
        }
    }

    public double getNativeDefaultBalance(UUID uuid) {
        VaultRedisManager redis = VaultRedisManager.getInstance();
        if (redis != null) {
            return redis.getCustomCurrencyBalance(uuid, "default");
        }
        return net.milkbowl.vault.Vault.getFailoverManager().getCustomCurrencyBalance(uuid, "default");
    }

    public void warmCache(UUID uuid, Economy delegate, List<String> supportedCurrencies) {
        if (!useCache || uuid == null)
            return;
        long now = System.currentTimeMillis();
        OfflinePlayer op = Bukkit.getOfflinePlayer(uuid);
        Map<String, CacheEntry> playerMap = balanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>());

        // Batch-fetch storage balances once when native storage is needed (avoids N+1 Redis/SQL roundtrips)
        Map<String, Double> storageBalances = null;
        if (delegate == null || !(delegate instanceof MultiCurrencyEconomy)) {
            VaultRedisManager redis = VaultRedisManager.getInstance();
            if (redis != null) {
                storageBalances = redis.getAllCustomCurrencyBalances(uuid);
            } else {
                var fm = net.milkbowl.vault.Vault.getFailoverManager();
                if (fm != null) {
                    storageBalances = fm.getAllCustomCurrencyBalances(uuid);
                }
            }
        }

        double defaultBal = (delegate != null)
                ? delegate.getBalance(op)
                : (storageBalances != null ? storageBalances.getOrDefault("default", 0.0) : getNativeDefaultBalance(uuid));
        playerMap.put("default", new CacheEntry(defaultBal, now));

        if (supportedCurrencies != null) {
            for (String currency : supportedCurrencies) {
                if (currency == null || currency.equalsIgnoreCase("default")) {
                    continue;
                }
                String currKey = currency.toLowerCase();
                double bal;
                if (delegate instanceof MultiCurrencyEconomy multi) {
                    bal = multi.getCurrencyBalance(op, currency);
                } else if (storageBalances != null) {
                    bal = storageBalances.getOrDefault(currKey, 0.0);
                } else {
                    bal = resolveStorageBalance(uuid, currency);
                }
                playerMap.put(currKey, new CacheEntry(bal, now));
            }
        }
    }

    public void updateCache(OfflinePlayer player, String currency, double newBalance) {
        if (player == null)
            return;
        if (useCache) {
            UUID uuid = player.getUniqueId();
            String curr = currency == null ? "default" : currency.toLowerCase();
            long now = System.currentTimeMillis();
            if (player.isOnline()) {
                balanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr,
                        new CacheEntry(newBalance, now));
            } else {
                evictOfflineCacheIfNeeded(uuid, now);
                offlineBalanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr,
                        new CacheEntry(newBalance, now));
            }
        }
        VaultRedisManager redis = VaultRedisManager.getInstance();
        if (redis != null) {
            redis.publishBalanceUpdate(player.getUniqueId(), currency == null ? "default" : currency, newBalance);
        }
        VaultPostgresManager postgres = VaultPostgresManager.getInstance();
        if (postgres != null) {
            postgres.updateBalance(player.getUniqueId(), currency == null ? "default" : currency, newBalance);
        }
    }

    public void updateCacheFromRedis(UUID uuid, String currency, double newBalance) {
        if (useCache && uuid != null) {
            String curr = currency == null ? "default" : currency.toLowerCase();
            long now = System.currentTimeMillis();
            if (onlinePlayers.contains(uuid)) {
                balanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr,
                        new CacheEntry(newBalance, now));
            } else {
                evictOfflineCacheIfNeeded(uuid, now);
                offlineBalanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr,
                        new CacheEntry(newBalance, now));
            }
        }
    }

    public void saveCustomCurrencyBalance(OfflinePlayer player, String currency, double balance) {
        String curr = currency == null ? "default" : currency.toLowerCase();
        VaultRedisManager redis = VaultRedisManager.getInstance();
        VaultPostgresManager postgres = VaultPostgresManager.getInstance();
        if (redis != null) {
            redis.setCustomCurrencyBalance(player.getUniqueId(), curr, balance);
        } else {
            if (postgres != null) {
                postgres.updateBalance(player.getUniqueId(), curr, balance);
            }
            final UUID uuid = player.getUniqueId();
            final String normalizedCurr = curr;
            final double newBal = balance;
            FoliaScheduler.runAsync(plugin, () -> {
                net.milkbowl.vault.Vault.getFailoverManager().saveCustomCurrencyBalance(uuid, normalizedCurr, newBal);
            });
        }
    }

    public long getEffectiveTtl() {
        VaultRedisManager redis = VaultRedisManager.getInstance();
        if (redis != null && redis.isOnline()) {
            return Math.max(onlineCacheTtlMs, 30000L);
        }
        return onlineCacheTtlMs;
    }

    public boolean hasStorageBackend() {
        return VaultRedisManager.getInstance() != null || net.milkbowl.vault.Vault.getFailoverManager() != null;
    }

    /**
     * Résout le solde depuis Redis ou le LocalFailoverManager.
     * Remplace le bloc Redis/Failover copié ~6× dans OptimizedEconomy.
     */
    public double resolveStorageBalance(UUID uuid, String currency) {
        if (uuid == null) return 0.0;
        VaultRedisManager redis = VaultRedisManager.getInstance();
        if (redis != null) {
            return redis.getCustomCurrencyBalance(uuid, currency);
        }
        var fm = net.milkbowl.vault.Vault.getFailoverManager();
        return fm != null ? fm.getCustomCurrencyBalance(uuid, currency) : 0.0;
    }

    /**
     * Récupère le solde depuis le cache si valide, sinon appelle le fetcher puis met à jour le cache.
     * Unifie le pattern get-or-fetch répété 3× dans OptimizedEconomy (getBalance + getCurrencyBalance).
     *
     * @param uuid            UUID du joueur
     * @param isOnline        true si le joueur est connecté (utilise balanceCache, sinon offlineBalanceCache)
     * @param hasPlayedBefore false pour activer la vérification du negative-account cache
     * @param currency        devise (null → "default")
     * @param fetcher         fournisseur de la valeur réelle si cache absent/expiré
     */
    public double getOrFetchBalance(UUID uuid, boolean isOnline, boolean hasPlayedBefore,
                                    String currency, java.util.function.Supplier<Double> fetcher) {
        if (!useCache) return fetcher.get();
        long now = System.currentTimeMillis();
        String curr = (currency == null) ? "default" : currency.toLowerCase();

        if (isOnline) {
            Map<String, CacheEntry> playerBals = balanceCache.get(uuid);
            if (playerBals != null) {
                CacheEntry cached = playerBals.get(curr);
                if (cached != null && (now - cached.timestamp()) < getEffectiveTtl()) {
                    recordHit();
                    return cached.balance();
                }
            }
            recordMiss();
            double bal = fetcher.get();
            balanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr, new CacheEntry(bal, now));
            return bal;
        } else {
            if (!hasPlayedBefore) {
                Long blockedUntil = negativeAccountCache.get(uuid);
                if (blockedUntil != null && now < blockedUntil) {
                    recordHit();
                    return 0.0;
                }
            }
            Map<String, CacheEntry> playerBals = offlineBalanceCache.get(uuid);
            if (playerBals != null) {
                CacheEntry entry = playerBals.get(curr);
                if (entry != null && (now - entry.timestamp()) < OFFLINE_CACHE_TTL_MS) {
                    recordHit();
                    return entry.balance();
                }
            }
            recordMiss();
            double bal = fetcher.get();
            if (bal == 0.0 && !hasPlayedBefore) {
                evictNegativeCacheIfNeeded(uuid, now);
                negativeAccountCache.put(uuid, now + NEGATIVE_CACHE_TTL_MS);
            }
            evictOfflineCacheIfNeeded(uuid, now);
            offlineBalanceCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(curr, new CacheEntry(bal, now));
            return bal;
        }
    }

    void evictOfflineCacheIfNeeded(UUID incomingUuid, long now) {
        if (offlineBalanceCache.size() < MAX_OFFLINE_CACHE_SIZE || offlineBalanceCache.containsKey(incomingUuid)) {
            return;
        }
        offlineBalanceCache.entrySet().removeIf(entry -> {
            Map<String, CacheEntry> inner = entry.getValue();
            if (inner == null || inner.isEmpty()) return true;
            inner.entrySet().removeIf(e -> (now - e.getValue().timestamp()) > OFFLINE_CACHE_TTL_MS);
            return inner.isEmpty();
        });
        if (offlineBalanceCache.size() >= MAX_OFFLINE_CACHE_SIZE) {
            int toRemove = Math.max(1, MAX_OFFLINE_CACHE_SIZE / 4);
            var it = offlineBalanceCache.keySet().iterator();
            while (it.hasNext() && toRemove > 0) {
                it.next();
                it.remove();
                toRemove--;
            }
        }
    }

    void evictNegativeCacheIfNeeded(UUID incomingUuid, long now) {
        if (negativeAccountCache.size() < MAX_NEGATIVE_CACHE_SIZE || negativeAccountCache.containsKey(incomingUuid)) {
            return;
        }
        negativeAccountCache.values().removeIf(expiry -> now > expiry);
        if (negativeAccountCache.size() >= MAX_NEGATIVE_CACHE_SIZE) {
            int toRemove = Math.max(1, MAX_NEGATIVE_CACHE_SIZE / 4);
            var it = negativeAccountCache.keySet().iterator();
            while (it.hasNext() && toRemove > 0) {
                it.next();
                it.remove();
                toRemove--;
            }
        }
    }

    /**
     * Retourne une Map UUID → (devise → solde) fusionnant les caches online et offline.
     * Les entrées online ont priorité sur les entrées offline pour le même joueur/devise.
     * Utiliser dans createSnapshotAsync pour ne pas exposer les Maps internes.
     */
    public Map<UUID, Map<String, Double>> collectAllCachedBalances() {
        Map<UUID, Map<String, Double>> result = new HashMap<>();
        // Offline d’abord (priorité basse)
        for (Map.Entry<UUID, Map<String, CacheEntry>> entry : offlineBalanceCache.entrySet()) {
            Map<String, Double> playerBals = new HashMap<>();
            for (Map.Entry<String, CacheEntry> cEntry : entry.getValue().entrySet()) {
                playerBals.put(cEntry.getKey().toLowerCase(), cEntry.getValue().balance());
            }
            result.put(entry.getKey(), playerBals);
        }
        // Online ensuite (priorité haute, écrase si conflit)
        for (Map.Entry<UUID, Map<String, CacheEntry>> entry : balanceCache.entrySet()) {
            Map<String, Double> playerBals = result.computeIfAbsent(entry.getKey(), k -> new HashMap<>());
            for (Map.Entry<String, CacheEntry> cEntry : entry.getValue().entrySet()) {
                playerBals.put(cEntry.getKey().toLowerCase(), cEntry.getValue().balance());
            }
        }
        return result;
    }

    public void clearAllBalanceCaches() {
        balanceCache.clear();
        offlineBalanceCache.clear();
        negativeAccountCache.clear();
    }

    public void shutdown() {
        if (cleanupTask != null) {
            try {
                cleanupTask.cancel();
            } catch (Exception ignored) {
            }
        }
        balanceCache.clear();
        offlineBalanceCache.clear();
        negativeAccountCache.clear();
        rateLimitMap.clear();
        onlinePlayers.clear();
    }
}
