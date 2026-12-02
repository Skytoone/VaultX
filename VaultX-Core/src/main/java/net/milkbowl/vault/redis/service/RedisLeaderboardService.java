package net.milkbowl.vault.redis.service;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Handles Redis leaderboard calculation, stats updating via Lua scripts, and in-memory leaderboard caching.
 */
public class RedisLeaderboardService {

    public static class LeaderboardEntry {
        public final String name;
        public final double balance;

        public LeaderboardEntry(String name, double balance) {
            this.name = name;
            this.balance = balance;
        }
    }

    private static final String UPDATE_BALANCE_STATS_LUA = "local oldScore = redis.call('zscore', KEYS[1], ARGV[1])\n" +
            "redis.call('zadd', KEYS[1], ARGV[2], ARGV[1])\n" +
            "local diff = tonumber(ARGV[2])\n" +
            "if oldScore then\n" +
            "    diff = tonumber(ARGV[2]) - tonumber(oldScore)\n" +
            "else\n" +
            "    redis.call('incr', KEYS[3])\n" +
            "end\n" +
            "redis.call('incrbyfloat', KEYS[2], diff)\n" +
            "return 1";

    private final Plugin plugin;
    private final JedisPool pool;
    private final ScheduledExecutorService redisExecutor;
    private final Map<String, List<LeaderboardEntry>> leaderboardCaches = new ConcurrentHashMap<>();
    private ScheduledFuture<?> leaderboardTaskFuture;
    private volatile String updateScriptSha1 = null;

    public RedisLeaderboardService(Plugin plugin, JedisPool pool, ScheduledExecutorService redisExecutor) {
        this.plugin = plugin;
        this.pool = pool;
        this.redisExecutor = redisExecutor;
    }

    public String getOrLoadSha1(Jedis jedis) {
        String sha = updateScriptSha1;
        if (sha == null && jedis != null) {
            try {
                sha = jedis.scriptLoad(UPDATE_BALANCE_STATS_LUA);
                updateScriptSha1 = sha;
            } catch (Exception ignored) {}
        }
        return sha;
    }

    public void queueUpdateLeaderboardAndStats(redis.clients.jedis.Pipeline pipeline, String sha1, String curr, String member, double score) {
        String leaderboardKey = "vaultx:leaderboard:" + curr;
        String totalMoneyKey = "vaultx:stats:total_money:" + curr;
        String accountsCountKey = "vaultx:stats:accounts_count:" + curr;

        List<String> keys = Arrays.asList(leaderboardKey, totalMoneyKey, accountsCountKey);
        List<String> args = Arrays.asList(member, String.valueOf(score));

        if (sha1 != null) {
            pipeline.evalsha(sha1, keys, args);
        } else {
            pipeline.eval(UPDATE_BALANCE_STATS_LUA, keys, args);
        }
    }

    public void updateLeaderboardAndStats(Jedis jedis, String curr, String member, double score) {
        String leaderboardKey = "vaultx:leaderboard:" + curr;
        String totalMoneyKey = "vaultx:stats:total_money:" + curr;
        String accountsCountKey = "vaultx:stats:accounts_count:" + curr;

        List<String> keys = Arrays.asList(leaderboardKey, totalMoneyKey, accountsCountKey);
        List<String> args = Arrays.asList(member, String.valueOf(score));

        try {
            if (updateScriptSha1 == null) {
                updateScriptSha1 = jedis.scriptLoad(UPDATE_BALANCE_STATS_LUA);
            }
            jedis.evalsha(updateScriptSha1, keys, args);
        } catch (Exception e) {
            try {
                updateScriptSha1 = jedis.scriptLoad(UPDATE_BALANCE_STATS_LUA);
            } catch (Exception ignored) {}
            jedis.eval(UPDATE_BALANCE_STATS_LUA, keys, args);
        }
    }

    public void startLeaderboardUpdater(boolean isOnline) {
        startLeaderboardUpdater(() -> isOnline);
    }

    public void startLeaderboardUpdater(java.util.function.BooleanSupplier isOnlineSupplier) {
        long interval = plugin.getConfig().getLong("redis.leaderboard-cache-interval-seconds", 60);
        leaderboardTaskFuture = redisExecutor.scheduleAtFixedRate(() -> {
            if (isOnlineSupplier == null || !isOnlineSupplier.getAsBoolean() || pool == null || pool.isClosed()) return;
            try (Jedis jedis = pool.getResource()) {
                java.util.Set<String> keys = new java.util.HashSet<>();
                String cursor = redis.clients.jedis.params.ScanParams.SCAN_POINTER_START;
                redis.clients.jedis.params.ScanParams scanParams = new redis.clients.jedis.params.ScanParams()
                        .match("vaultx:leaderboard:*")
                        .count(100);
                do {
                    redis.clients.jedis.resps.ScanResult<String> scanResult = jedis.scan(cursor, scanParams);
                    keys.addAll(scanResult.getResult());
                    cursor = scanResult.getCursor();
                } while (!redis.clients.jedis.params.ScanParams.SCAN_POINTER_START.equals(cursor));

                for (String key : keys) {
                    String currency = key.substring("vaultx:leaderboard:".length());
                    java.util.List<redis.clients.jedis.resps.Tuple> range = jedis.zrevrangeWithScores(key, 0, 9);
                    if (range.isEmpty()) {
                        leaderboardCaches.put(currency, java.util.Collections.emptyList());
                        continue;
                    }
                    String[] uuidArr = new String[range.size()];
                    for (int i = 0; i < range.size(); i++) {
                        uuidArr[i] = range.get(i).getElement();
                    }
                    List<String> redisNames = null;
                    try {
                        redisNames = jedis.hmget("vaultx:name_cache", uuidArr);
                    } catch (Exception ignored) {}

                    List<LeaderboardEntry> list = new ArrayList<>(range.size());
                    for (int i = 0; i < range.size(); i++) {
                        redis.clients.jedis.resps.Tuple tuple = range.get(i);
                        String uuidStr = tuple.getElement();
                        double score = tuple.getScore();
                        String name = (redisNames != null && i < redisNames.size()) ? redisNames.get(i) : null;
                        if (name == null) {
                            try {
                                name = net.milkbowl.vault.util.UUIDCache.getName(java.util.UUID.fromString(uuidStr));
                            } catch (Exception ignored) {}
                        }
                        if (name == null) {
                            name = uuidStr.length() >= 8 ? uuidStr.substring(0, 8) : uuidStr;
                        }
                        list.add(new LeaderboardEntry(name, score));
                    }
                    leaderboardCaches.put(currency, java.util.Collections.unmodifiableList(list));
                }
            } catch (Exception e) {
                // Suppress background sync errors
            }
        }, 5, interval, TimeUnit.SECONDS);
    }

    public void stopLeaderboardUpdater() {
        if (leaderboardTaskFuture != null) {
            try {
                leaderboardTaskFuture.cancel(false);
            } catch (Exception ignored) {}
        }
        leaderboardCaches.clear();
    }

    public List<LeaderboardEntry> getCachedLeaderboard(String currency) {
        return leaderboardCaches.getOrDefault(currency == null ? "default" : currency, java.util.Collections.emptyList());
    }
}
