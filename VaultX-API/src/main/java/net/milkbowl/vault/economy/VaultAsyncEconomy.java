package net.milkbowl.vault.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import java.util.concurrent.CompletableFuture;
import java.util.List;
import java.util.UUID;

public interface VaultAsyncEconomy {
    
    CompletableFuture<Double> getBalanceAsync(OfflinePlayer player);
    CompletableFuture<Double> getBalanceAsync(String playerName);
    
    CompletableFuture<EconomyResponse> withdrawPlayerAsync(OfflinePlayer player, double amount);
    CompletableFuture<EconomyResponse> withdrawPlayerAsync(String playerName, double amount);
    
    CompletableFuture<EconomyResponse> depositPlayerAsync(OfflinePlayer player, double amount);
    CompletableFuture<EconomyResponse> depositPlayerAsync(String playerName, double amount);
    
    CompletableFuture<EconomyResponse> bankBalanceAsync(String name);
    CompletableFuture<EconomyResponse> bankDepositAsync(String name, double amount);
    CompletableFuture<EconomyResponse> bankWithdrawAsync(String name, double amount);
    CompletableFuture<List<String>> getBanksAsync();

    CompletableFuture<Double> getCurrencyBalanceAsync(OfflinePlayer player, String currency);
    CompletableFuture<Double> getCurrencyBalanceAsync(String playerName, String currency);
    
    CompletableFuture<EconomyResponse> withdrawCurrencyPlayerAsync(OfflinePlayer player, String currency, double amount);
    CompletableFuture<EconomyResponse> withdrawCurrencyPlayerAsync(String playerName, String currency, double amount);
    
    CompletableFuture<EconomyResponse> depositCurrencyPlayerAsync(OfflinePlayer player, String currency, double amount);
    CompletableFuture<EconomyResponse> depositCurrencyPlayerAsync(String playerName, String currency, double amount);

    // --- UUID overloads ---

    default CompletableFuture<Double> getBalanceAsync(UUID playerUuid) {
        return playerUuid == null ? CompletableFuture.completedFuture(0.0) : getBalanceAsync(Bukkit.getOfflinePlayer(playerUuid));
    }

    default CompletableFuture<EconomyResponse> withdrawPlayerAsync(UUID playerUuid, double amount) {
        if (playerUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null"));
        }
        return withdrawPlayerAsync(Bukkit.getOfflinePlayer(playerUuid), amount);
    }

    default CompletableFuture<EconomyResponse> depositPlayerAsync(UUID playerUuid, double amount) {
        if (playerUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null"));
        }
        return depositPlayerAsync(Bukkit.getOfflinePlayer(playerUuid), amount);
    }

    default CompletableFuture<Double> getCurrencyBalanceAsync(UUID playerUuid, String currency) {
        return playerUuid == null ? CompletableFuture.completedFuture(0.0) : getCurrencyBalanceAsync(Bukkit.getOfflinePlayer(playerUuid), currency);
    }

    default CompletableFuture<EconomyResponse> withdrawCurrencyPlayerAsync(UUID playerUuid, String currency, double amount) {
        if (playerUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null"));
        }
        return withdrawCurrencyPlayerAsync(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    default CompletableFuture<EconomyResponse> depositCurrencyPlayerAsync(UUID playerUuid, String currency, double amount) {
        if (playerUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null"));
        }
        return depositCurrencyPlayerAsync(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    // --- Balance checks ---

    default CompletableFuture<Boolean> hasAsync(OfflinePlayer player, double amount) {
        if (player == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) {
            return CompletableFuture.completedFuture(false);
        }
        return getBalanceAsync(player).thenApply(bal -> bal >= amount);
    }

    default CompletableFuture<Boolean> hasAsync(UUID playerUuid, double amount) {
        return playerUuid == null ? CompletableFuture.completedFuture(false) : hasAsync(Bukkit.getOfflinePlayer(playerUuid), amount);
    }

    default CompletableFuture<Boolean> hasCurrencyAsync(OfflinePlayer player, String currency, double amount) {
        if (player == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) {
            return CompletableFuture.completedFuture(false);
        }
        return getCurrencyBalanceAsync(player, currency).thenApply(bal -> bal >= amount);
    }

    default CompletableFuture<Boolean> hasCurrencyAsync(UUID playerUuid, String currency, double amount) {
        return playerUuid == null ? CompletableFuture.completedFuture(false) : hasCurrencyAsync(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    // --- Exact balance setting ---

    default CompletableFuture<EconomyResponse> setBalanceAsync(OfflinePlayer player, double targetBalance) {
        return setCurrencyBalanceAsync(player, "default", targetBalance);
    }

    default CompletableFuture<EconomyResponse> setBalanceAsync(UUID playerUuid, double targetBalance) {
        return setCurrencyBalanceAsync(playerUuid, "default", targetBalance);
    }

    default CompletableFuture<EconomyResponse> setCurrencyBalanceAsync(OfflinePlayer player, String currency, double targetBalance) {
        if (player == null || Double.isNaN(targetBalance) || Double.isInfinite(targetBalance) || targetBalance < 0) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid player or target balance"));
        }
        return getCurrencyBalanceAsync(player, currency).thenCompose(current -> {
            double diff = targetBalance - current;
            if (Math.abs(diff) < 1e-9) {
                return CompletableFuture.completedFuture(new EconomyResponse(0, current, EconomyResponse.ResponseType.SUCCESS, ""));
            }
            return diff > 0
                    ? depositCurrencyPlayerAsync(player, currency, diff)
                    : withdrawCurrencyPlayerAsync(player, currency, -diff);
        });
    }

    default CompletableFuture<EconomyResponse> setCurrencyBalanceAsync(UUID playerUuid, String currency, double targetBalance) {
        if (playerUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null"));
        }
        return setCurrencyBalanceAsync(Bukkit.getOfflinePlayer(playerUuid), currency, targetBalance);
    }

    // --- Atomic transfers ---

    default CompletableFuture<EconomyResponse> transferAsync(OfflinePlayer from, OfflinePlayer to, double amount) {
        return transferCurrencyAsync(from, to, "default", amount);
    }

    default CompletableFuture<EconomyResponse> transferAsync(UUID fromUuid, UUID toUuid, double amount) {
        return transferCurrencyAsync(fromUuid, toUuid, "default", amount);
    }

    default CompletableFuture<EconomyResponse> transferCurrencyAsync(OfflinePlayer from, OfflinePlayer to, String currency, double amount) {
        if (from == null || to == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Sender and receiver must not be null"));
        }
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Transfer amount must be positive"));
        }
        if (from.getUniqueId().equals(to.getUniqueId())) {
            return getCurrencyBalanceAsync(from, currency).thenApply(bal ->
                    new EconomyResponse(0, bal, EconomyResponse.ResponseType.FAILURE, "Cannot transfer to self"));
        }
        return withdrawCurrencyPlayerAsync(from, currency, amount).thenCompose(withdrawRes -> {
            if (!withdrawRes.transactionSuccess()) {
                return CompletableFuture.completedFuture(withdrawRes);
            }
            return depositCurrencyPlayerAsync(to, currency, amount).thenCompose(depositRes -> {
                if (!depositRes.transactionSuccess()) {
                    return depositCurrencyPlayerAsync(from, currency, amount).thenApply(ignored -> depositRes);
                }
                return CompletableFuture.completedFuture(
                        new EconomyResponse(amount, withdrawRes.balance, EconomyResponse.ResponseType.SUCCESS, ""));
            });
        });
    }

    default CompletableFuture<EconomyResponse> transferCurrencyAsync(UUID fromUuid, UUID toUuid, String currency, double amount) {
        if (fromUuid == null || toUuid == null) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Sender and receiver UUIDs must not be null"));
        }
        return transferCurrencyAsync(Bukkit.getOfflinePlayer(fromUuid), Bukkit.getOfflinePlayer(toUuid), currency, amount);
    }

    default CompletableFuture<EconomyResponse> transferCurrencyAsync(OfflinePlayer from, OfflinePlayer to, String currency, double amount, String reason) {
        return transferCurrencyAsync(from, to, currency, amount).thenApply(res ->
                res.transactionSuccess() && reason != null
                        ? new EconomyResponse(res.amount, res.balance, res.type, reason)
                        : res);
    }
}
