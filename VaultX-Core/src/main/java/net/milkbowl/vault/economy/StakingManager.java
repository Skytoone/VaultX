package net.milkbowl.vault.economy;

import net.milkbowl.vault.redis.LocalFailoverManager;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.BiFunction;

public class StakingManager implements VaultStakingAPI {

    private final Plugin plugin;
    private final Map<String, VaultStakingAPI.StakeDeposit> activeStakes = new ConcurrentHashMap<>();

    private final java.util.Set<String> claimingStakes = ConcurrentHashMap.newKeySet();

    public StakingManager(Plugin plugin) {
        this.plugin = plugin;
        loadAllFromDb();
    }

    public Plugin getPlugin() {
        return plugin;
    }

    public void loadAllFromDb() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            Map<String, VaultStakingAPI.StakeDeposit> loaded = failover.loadAllStakes();
            for (Map.Entry<String, VaultStakingAPI.StakeDeposit> entry : loaded.entrySet()) {
                if (entry.getValue() != null && !entry.getValue().isClaimed()) {
                    activeStakes.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    public CompletableFuture<EconomyResponse> createStakeAsync(
            OfflinePlayer player, String currency, double amount, int durationDays,
            BiFunction<OfflinePlayer, String, Double> getBalFunc,
            AuctionManager.TriFunction<OfflinePlayer, String, Double, EconomyResponse> withdrawFunc,
            ExecutorService executor) {
        CompletableFuture<EconomyResponse> future = new CompletableFuture<>();
        int maxDurationDays = plugin != null ? plugin.getConfig().getInt("staking.max-duration-days", 365) : 365;
        if (maxDurationDays <= 0 || maxDurationDays > 36500) {
            maxDurationDays = 365;
        }
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount)
                || durationDays <= 0 || durationDays > maxDurationDays || withdrawFunc == null) {
            future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    "Invalid staking parameters (duration must be between 1 and " + maxDurationDays + " days)"));
            return future;
        }
        String curr = (currency == null || currency.trim().isEmpty()) ? "default" : currency.trim().toLowerCase();

        Runnable action = () -> {
            try {
                EconomyResponse res = withdrawFunc.apply(player, curr, amount);
                if (!res.transactionSuccess()) {
                    future.complete(res);
                    return;
                }

                String stakeId = "stake_" + UUID.randomUUID().toString().substring(0, 8);
                long now = System.currentTimeMillis();
                long lockMs = Math.multiplyExact((long) durationDays, 86_400_000L);
                double baseRate = plugin != null ? plugin.getConfig().getDouble("staking.base-rate", 0.05) : 0.05;
                double periodFactor = Math.max(1.0, plugin != null ? plugin.getConfig().getDouble("staking.period-factor", 30.0) : 30.0);
                double maxRate = plugin != null ? plugin.getConfig().getDouble("staking.max-interest-rate", 5.0) : 5.0;
                double rawRate = Math.max(0.0, baseRate * (durationDays / periodFactor + 1.0));
                double rate = maxRate > 0.0 ? Math.min(rawRate, maxRate) : rawRate;

                VaultStakingAPI.StakeDeposit deposit = new VaultStakingAPI.StakeDeposit(
                        stakeId, player.getUniqueId(), curr, amount, rate, now, lockMs, false, false
                );
                activeStakes.put(stakeId, deposit);

                LocalFailoverManager failover = LocalFailoverManager.getInstance();
                if (failover != null && plugin != null) {
                    net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> failover.saveStake(deposit));
                } else if (failover != null) {
                    failover.saveStake(deposit);
                }
                double currentBal = getBalFunc != null ? getBalFunc.apply(player, curr) : 0.0;
                fireStakingEvent(player.getUniqueId(), stakeId, amount, curr, net.milkbowl.vault.economy.events.VaultStakingEvent.Action.STAKED);
                future.complete(new EconomyResponse(amount, currentBal, EconomyResponse.ResponseType.SUCCESS, "Staked " + amount + " " + curr));
            } catch (Exception e) {
                future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, e.getMessage()));
            }
        };

        if (executor != null) {
            executor.execute(action);
        } else {
            CompletableFuture.runAsync(action);
        }
        return future;
    }

    public CompletableFuture<EconomyResponse> claimStakeAsync(
            OfflinePlayer player, String depositId,
            AuctionManager.TriFunction<OfflinePlayer, String, Double, EconomyResponse> depositFunc,
            ExecutorService executor) {
        CompletableFuture<EconomyResponse> future = new CompletableFuture<>();
        if (player == null || depositId == null || depositFunc == null) {
            future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid arguments"));
            return future;
        }

        if (!claimingStakes.add(depositId)) {
            future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Stake deposit is currently being processed"));
            return future;
        }

        try {
            VaultStakingAPI.StakeDeposit deposit = activeStakes.get(depositId);
            if (deposit == null || !deposit.playerUuid().equals(player.getUniqueId())) {
                claimingStakes.remove(depositId);
                future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Stake deposit not found"));
                return future;
            }
            if (deposit.isClaimed()) {
                claimingStakes.remove(depositId);
                future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Stake deposit already claimed"));
                return future;
            }
            long now = System.currentTimeMillis();
            if (now < deposit.stakedAtMs() + deposit.lockPeriodMs()) {
                claimingStakes.remove(depositId);
                future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Stake deposit is still locked"));
                return future;
            }

            Runnable action = () -> {
                try {
                    double totalPayout = net.milkbowl.vault.util.MoneyMath.multiply(deposit.principal(), 1.0 + deposit.interestRate());
                    EconomyResponse res = depositFunc.apply(player, deposit.currency(), totalPayout);
                    if (res.transactionSuccess()) {
                        VaultStakingAPI.StakeDeposit updated = new VaultStakingAPI.StakeDeposit(
                                deposit.depositId(), deposit.playerUuid(), deposit.currency(), deposit.principal(),
                                deposit.interestRate(), deposit.stakedAtMs(), deposit.lockPeriodMs(), true, true
                        );
                        // Evict claimed stake from RAM after persisting claimed status to DB
                        activeStakes.remove(depositId);

                        LocalFailoverManager failover = LocalFailoverManager.getInstance();
                        if (failover != null && plugin != null) {
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> failover.saveStake(updated));
                        } else if (failover != null) {
                            failover.saveStake(updated);
                        }
                        fireStakingEvent(player.getUniqueId(), depositId, totalPayout, deposit.currency(), net.milkbowl.vault.economy.events.VaultStakingEvent.Action.REWARD_CLAIMED);
                    }
                    future.complete(res);
                } catch (Exception e) {
                    future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, e.getMessage()));
                } finally {
                    claimingStakes.remove(depositId);
                }
            };

            if (executor != null) {
                executor.execute(action);
            } else {
                CompletableFuture.runAsync(action);
            }
        } catch (Exception e) {
            claimingStakes.remove(depositId);
            future.complete(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, e.getMessage()));
        }
        return future;
    }

    public CompletableFuture<List<VaultStakingAPI.StakeDeposit>> getActiveStakesAsync(OfflinePlayer player, ExecutorService executor) {
        java.util.function.Supplier<List<VaultStakingAPI.StakeDeposit>> supplier = () -> {
            if (player == null) return Collections.emptyList();
            return activeStakes.values().stream()
                    .filter(s -> s.playerUuid().equals(player.getUniqueId()) && !s.isClaimed())
                    .toList();
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public void saveAllAndClear() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            for (VaultStakingAPI.StakeDeposit deposit : activeStakes.values()) {
                failover.saveStake(deposit);
            }
        }
        activeStakes.clear();
    }

    private MultiCurrencyEconomy getPrimaryEconomy() {
        return net.milkbowl.vault.Vault.getPrimaryEconomy();
    }

    @Override
    public CompletableFuture<EconomyResponse> createStakeAsync(OfflinePlayer player, String currency, double amount, int durationDays) {
        return createStakeAsync(player, currency, amount, durationDays, (p, c) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.getCurrencyBalance(p, c) : 0.0;
        }, (p, c, amt) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.withdrawCurrencyPlayer(p, c, amt) : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "No economy provider");
        }, null);
    }

    @Override
    public CompletableFuture<EconomyResponse> claimStakeAsync(OfflinePlayer player, String depositId) {
        return claimStakeAsync(player, depositId, (p, c, amt) -> {
            var econ = getPrimaryEconomy();
            return econ != null ? econ.depositCurrencyPlayer(p, c, amt) : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "No economy provider");
        }, null);
    }

    @Override
    public CompletableFuture<List<VaultStakingAPI.StakeDeposit>> getActiveStakesAsync(OfflinePlayer player) {
        return getActiveStakesAsync(player, null);
    }

    private void fireStakingEvent(UUID playerUuid, String stakeId, double amount, String currency,
                                  net.milkbowl.vault.economy.events.VaultStakingEvent.Action action) {
        try {
            if (org.bukkit.Bukkit.getServer() != null && org.bukkit.Bukkit.getPluginManager() != null) {
                org.bukkit.Bukkit.getPluginManager().callEvent(
                        new net.milkbowl.vault.economy.events.VaultStakingEvent(playerUuid, stakeId, amount, currency, action));
            }
        } catch (Throwable ignored) {
        }
    }
}
