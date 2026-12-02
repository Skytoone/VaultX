package net.milkbowl.vault.economy;

import net.milkbowl.vault.redis.LocalFailoverManager;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;

public class CreditManager implements VaultCreditAPI {

    private final Plugin plugin;
    private final Map<UUID, Map<String, VaultCreditAPI.CreditAccount>> creditAccounts = new ConcurrentHashMap<>();

    public CreditManager(Plugin plugin) {
        this.plugin = plugin;
        // Credit accounts are lazy-loaded per player on demand to keep RAM footprint bounded
    }

    public Plugin getPlugin() {
        return plugin;
    }

    private static final int MAX_CREDIT_CACHE_SIZE = 5000;

    private Map<String, VaultCreditAPI.CreditAccount> getOrLoadPlayerCreditAccounts(UUID uuid) {
        if (creditAccounts.size() >= MAX_CREDIT_CACHE_SIZE && !creditAccounts.containsKey(uuid)) {
            creditAccounts.keySet().removeIf(id -> org.bukkit.Bukkit.getPlayer(id) == null);
            if (creditAccounts.size() >= MAX_CREDIT_CACHE_SIZE) {
                saveAllAndClear();
            }
        }
        return creditAccounts.computeIfAbsent(uuid, k -> {
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            Map<String, VaultCreditAPI.CreditAccount> loaded = failover != null ? failover.loadCreditAccountsForPlayer(k) : null;
            return new ConcurrentHashMap<>(loaded != null ? loaded : new java.util.HashMap<>());
        });
    }

    public CompletableFuture<VaultCreditAPI.CreditAccount> getCreditAccountAsync(OfflinePlayer player, String currency, ExecutorService executor) {
        java.util.function.Supplier<VaultCreditAPI.CreditAccount> supplier = () -> {
            if (player == null) {
                return new VaultCreditAPI.CreditAccount(new UUID(0L, 0L), "default", 0.0, 0.0, 300, true);
            }
            UUID uuid = player.getUniqueId();
            String curr = currency == null ? "default" : currency;
            Map<String, VaultCreditAPI.CreditAccount> playerMap = getOrLoadPlayerCreditAccounts(uuid);
            VaultCreditAPI.CreditAccount acc = playerMap.computeIfAbsent(curr, c -> new VaultCreditAPI.CreditAccount(uuid, c, 500.0, 0.0, 700, false));

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.saveCreditAccount(acc);
            }
            return acc;
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<EconomyResponse> setOverdraftLimitAsync(OfflinePlayer player, String currency, double limit, ExecutorService executor) {
        java.util.function.Supplier<EconomyResponse> supplier = () -> {
            if (player == null || Double.isNaN(limit) || Double.isInfinite(limit) || limit < 0) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid arguments");
            }
            String curr = currency == null ? "default" : currency;
            Map<String, VaultCreditAPI.CreditAccount> accMap = getOrLoadPlayerCreditAccounts(player.getUniqueId());
            VaultCreditAPI.CreditAccount existing = accMap.getOrDefault(curr, new VaultCreditAPI.CreditAccount(player.getUniqueId(), curr, 500.0, 0.0, 700, false));
            VaultCreditAPI.CreditAccount updated = new VaultCreditAPI.CreditAccount(existing.playerUuid(), curr, limit, existing.currentUsedCredit(), existing.creditScore(), existing.isFrozen());
            accMap.put(curr, updated);

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.saveCreditAccount(updated);
            }
            return new EconomyResponse(limit, limit, EconomyResponse.ResponseType.SUCCESS, "Overdraft limit updated to " + limit);
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    /**
     * Canonical credit score formula (300..850) shared across loans, credit accounts, and placeholders.
     */
    public static int computeCreditScore(double balance, double debt, int activeLoansCount) {
        int score = 650 + (int) Math.min(200, Math.max(0.0, balance) / 1000.0)
                - (int) Math.min(250, Math.max(0.0, debt) / 500.0)
                - (Math.max(0, activeLoansCount) * 25);
        return Math.min(850, Math.max(300, score));
    }

    public CompletableFuture<Integer> updateCreditScoreAsync(OfflinePlayer player, Function<OfflinePlayer, Double> getBalFunc, ExecutorService executor) {
        java.util.function.Supplier<Integer> supplier = () -> {
            if (player == null) return 300;
            double bal = getBalFunc != null ? getBalFunc.apply(player) : 0.0;
            UUID uuid = player.getUniqueId();
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            double debt = failover != null ? failover.getPlayerDebt(uuid) : 0.0;
            int activeLoansCount = 0;
            if (failover != null) {
                for (net.milkbowl.vault.model.LoanRecord r : failover.getLoansForPlayer(uuid)) {
                    if ("ACTIVE".equalsIgnoreCase(r.status)) {
                        activeLoansCount++;
                    }
                }
            }
            int score = computeCreditScore(bal, debt, activeLoansCount);

            Map<String, VaultCreditAPI.CreditAccount> playerMap = getOrLoadPlayerCreditAccounts(uuid);
            VaultCreditAPI.CreditAccount existing = playerMap.getOrDefault("default", new VaultCreditAPI.CreditAccount(uuid, "default", 500.0, 0.0, 700, false));
            VaultCreditAPI.CreditAccount updated = new VaultCreditAPI.CreditAccount(existing.playerUuid(), existing.currency(), existing.overdraftLimit(), existing.currentUsedCredit(), score, existing.isFrozen());
            playerMap.put(existing.currency(), updated);

            if (failover != null) {
                failover.saveCreditAccount(updated);
            }
            return score;
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public void invalidatePlayer(UUID uuid) {
        Map<String, VaultCreditAPI.CreditAccount> accMap = creditAccounts.get(uuid);
        if (accMap != null) {
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                for (VaultCreditAPI.CreditAccount acc : accMap.values()) {
                    failover.saveCreditAccount(acc);
                }
            }
            creditAccounts.remove(uuid);
        }
    }

    public void saveAllAndClear() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            for (Map.Entry<UUID, Map<String, VaultCreditAPI.CreditAccount>> entry : creditAccounts.entrySet()) {
                for (VaultCreditAPI.CreditAccount acc : entry.getValue().values()) {
                    failover.saveCreditAccount(acc);
                }
            }
        }
        creditAccounts.clear();
    }

    @Override
    public CompletableFuture<VaultCreditAPI.CreditAccount> getCreditAccountAsync(OfflinePlayer player, String currency) {
        return getCreditAccountAsync(player, currency, null);
    }

    @Override
    public CompletableFuture<EconomyResponse> setOverdraftLimitAsync(OfflinePlayer player, String currency, double limit) {
        return setOverdraftLimitAsync(player, currency, limit, null);
    }

    @Override
    public CompletableFuture<Integer> updateCreditScoreAsync(OfflinePlayer player) {
        return updateCreditScoreAsync(player, p -> {
            var econ = net.milkbowl.vault.Vault.getPrimaryEconomy();
            return econ != null ? econ.getBalance(p) : 0.0;
        }, null);
    }
}
