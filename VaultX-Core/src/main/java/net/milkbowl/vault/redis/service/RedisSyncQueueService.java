package net.milkbowl.vault.redis.service;

import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.redis.RedisPayloadEncryptor;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Handles debounced balance publishing, batch sync queueing, and shutdown flush tasks.
 */
public class RedisSyncQueueService {

    private final JedisPool pool;
    private final String serverId;
    private final String syncChannel;
    private final RedisPayloadEncryptor encryptor;
    private final LocalFailoverManager failoverManager;
    private final ScheduledExecutorService redisExecutor;
    private final RedisScriptService scriptService;

    private final Map<String, ScheduledFuture<?>> pendingPublishes = new ConcurrentHashMap<>();
    private final Map<String, Double> pendingBalances = new ConcurrentHashMap<>();

    public RedisSyncQueueService(
            JedisPool pool,
            String serverId,
            String syncChannel,
            RedisPayloadEncryptor encryptor,
            LocalFailoverManager failoverManager,
            ScheduledExecutorService redisExecutor,
            RedisScriptService scriptService) {
        this.pool = pool;
        this.serverId = serverId;
        this.syncChannel = syncChannel;
        this.encryptor = encryptor;
        this.failoverManager = failoverManager;
        this.redisExecutor = redisExecutor;
        this.scriptService = scriptService;
    }

    public void queueBalancePublish(UUID playerUuid, String currency, double balance, boolean isOnline) {
        if (playerUuid == null) return;
        String curr = (currency == null || currency.isBlank()) ? "default" : currency.toLowerCase(Locale.ROOT);
        String key = playerUuid.toString() + ":" + curr;
        AtomicReference<ScheduledFuture<?>> selfRef = new AtomicReference<>();

        pendingPublishes.compute(key, (k, existing) -> {
            pendingBalances.put(k, balance);
            if (existing != null && !existing.isDone()) {
                existing.cancel(false);
            }
            ScheduledFuture<?> future = redisExecutor.schedule(() -> {
                ScheduledFuture<?> self = selfRef.get();
                Double[] holder = new Double[1];
                pendingPublishes.computeIfPresent(k, (pk, cur) -> {
                    if (self == null || cur == self) {
                        holder[0] = pendingBalances.remove(pk);
                        return null;
                    }
                    return cur;
                });
                Double latestBal = holder[0];
                if (latestBal == null) return;

                var redisMgr = net.milkbowl.vault.redis.VaultRedisManager.getInstance();
                boolean liveOnline = (redisMgr != null) ? redisMgr.isOnline() : isOnline;

                if (liveOnline && pool != null && !pool.isClosed()) {
                    try (Jedis jedis = pool.getResource()) {
                        long timestamp = System.currentTimeMillis();
                        String uuidStr = playerUuid.toString();
                        String sha1 = scriptService.getOrLoadSha1(jedis);
                        redis.clients.jedis.Pipeline pipeline = jedis.pipelined();
                        pipeline.hset("vaultx:balances:" + uuidStr, curr, String.valueOf(latestBal));
                        pipeline.hset("vaultx:timestamps:" + uuidStr, curr, String.valueOf(timestamp));
                        scriptService.queueUpdateLeaderboardAndStats(pipeline, sha1, curr, uuidStr, latestBal);
                        String payload = serverId + ":" + uuidStr + ":" + curr + ":" + latestBal + ":" + timestamp;
                        pipeline.publish(syncChannel, encryptor.encrypt(payload));
                        pipeline.sync();
                    } catch (Exception e) {
                        if (failoverManager != null) {
                            failoverManager.queueBalanceSync(playerUuid, curr, latestBal);
                        }
                    }
                } else if (failoverManager != null) {
                    failoverManager.queueBalanceSync(playerUuid, curr, latestBal);
                }
            }, 300, TimeUnit.MILLISECONDS);
            selfRef.set(future);
            return future;
        });
    }

    public void flushAndClear(boolean isOnline) {
        for (ScheduledFuture<?> future : pendingPublishes.values()) {
            if (future != null) {
                try {
                    future.cancel(false);
                } catch (Exception ignored) {}
            }
        }
        pendingPublishes.clear();

        if (isOnline && pool != null && !pool.isClosed() && !pendingBalances.isEmpty()) {
            try (Jedis jedis = pool.getResource()) {
                String sha1 = scriptService.getOrLoadSha1(jedis);
                redis.clients.jedis.Pipeline pipeline = jedis.pipelined();
                long timestamp = System.currentTimeMillis();
                for (Map.Entry<String, Double> entry : pendingBalances.entrySet()) {
                    String[] parts = entry.getKey().split(":");
                    if (parts.length == 2) {
                        try {
                            UUID playerUuid = UUID.fromString(parts[0]);
                            String uuidStr = playerUuid.toString();
                            String curr = parts[1].toLowerCase(Locale.ROOT);
                            double balance = entry.getValue();
                            pipeline.hset("vaultx:balances:" + uuidStr, curr, String.valueOf(balance));
                            pipeline.hset("vaultx:timestamps:" + uuidStr, curr, String.valueOf(timestamp));
                            scriptService.queueUpdateLeaderboardAndStats(pipeline, sha1, curr, uuidStr, balance);
                            String payload = serverId + ":" + uuidStr + ":" + curr + ":" + balance + ":" + timestamp;
                            pipeline.publish(syncChannel, encryptor.encrypt(payload));
                        } catch (Exception ignored) {}
                    }
                }
                pipeline.sync();
            } catch (Exception e) {
                if (failoverManager != null) {
                    for (Map.Entry<String, Double> entry : pendingBalances.entrySet()) {
                        String[] parts = entry.getKey().split(":");
                        if (parts.length == 2) {
                            try {
                                failoverManager.queueBalanceSync(UUID.fromString(parts[0]), parts[1].toLowerCase(Locale.ROOT), entry.getValue());
                            } catch (Exception ignored) {}
                        }
                    }
                }
            }
        } else if (failoverManager != null) {
            for (Map.Entry<String, Double> entry : pendingBalances.entrySet()) {
                String[] parts = entry.getKey().split(":");
                if (parts.length == 2) {
                    try {
                        failoverManager.queueBalanceSync(UUID.fromString(parts[0]), parts[1].toLowerCase(Locale.ROOT), entry.getValue());
                    } catch (Exception ignored) {}
                }
            }
        }
        pendingBalances.clear();
    }
}
