package net.milkbowl.vault.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.UUID;

/**
 * VaultX Modern API extension for native multi-currency support.
 * Allows plugins to check or modify balances of custom currencies (e.g., "gems", "tokens")
 * without needing separate Economy implementations.
 */
public interface MultiCurrencyEconomy extends Economy {

    /**
     * @return A list of all currencies supported by this economy provider.
     */
    java.util.List<String> getSupportedCurrencies();

    /**
     * Gets balance of a player in a specific currency.
     */
    double getCurrencyBalance(OfflinePlayer player, String currency);
    
    /**
     * Gets balance of a player in a specific currency.
     */
    double getCurrencyBalance(String playerName, String currency);

    /**
     * Withdraws an amount from a player in a specific currency.
     */
    EconomyResponse withdrawCurrencyPlayer(OfflinePlayer player, String currency, double amount);
    
    /**
     * Withdraws an amount from a player in a specific currency.
     */
    EconomyResponse withdrawCurrencyPlayer(String playerName, String currency, double amount);

    /**
     * Deposits an amount to a player in a specific currency.
     */
    EconomyResponse depositCurrencyPlayer(OfflinePlayer player, String currency, double amount);
    
    /**
     * Deposits an amount to a player in a specific currency.
     */
    EconomyResponse depositCurrencyPlayer(String playerName, String currency, double amount);

    /**
     * Checks if the player has an account for the given currency.
     */
    boolean hasCurrencyAccount(OfflinePlayer player, String currency);

    /**
     * Checks if the player has at least the specified amount in the given currency.
     */
    boolean hasCurrency(OfflinePlayer player, String currency, double amount);

    /**
     * Checks if the player has at least the specified amount in the given currency.
     */
    default boolean hasCurrency(String playerName, String currency, double amount) {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount < 0) return false;
        return getCurrencyBalance(playerName, currency) >= amount;
    }

    /**
     * Gets balance of a player by UUID in a specific currency.
     */
    default double getCurrencyBalance(UUID playerUuid, String currency) {
        if (playerUuid == null) return 0.0;
        return getCurrencyBalance(Bukkit.getOfflinePlayer(playerUuid), currency);
    }

    /**
     * Withdraws an amount from a player by UUID in a specific currency.
     */
    default EconomyResponse withdrawCurrencyPlayer(UUID playerUuid, String currency, double amount) {
        if (playerUuid == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null");
        }
        return withdrawCurrencyPlayer(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    /**
     * Deposits an amount to a player by UUID in a specific currency.
     */
    default EconomyResponse depositCurrencyPlayer(UUID playerUuid, String currency, double amount) {
        if (playerUuid == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null");
        }
        return depositCurrencyPlayer(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    /**
     * Checks if the player has an account for the given currency by UUID.
     */
    default boolean hasCurrencyAccount(UUID playerUuid, String currency) {
        return playerUuid != null && hasCurrencyAccount(Bukkit.getOfflinePlayer(playerUuid), currency);
    }

    /**
     * Checks if the player has at least the specified amount in the given currency by UUID.
     */
    default boolean hasCurrency(UUID playerUuid, String currency, double amount) {
        return playerUuid != null && hasCurrency(Bukkit.getOfflinePlayer(playerUuid), currency, amount);
    }

    /**
     * Sets a player's balance for a given currency to an exact target value.
     */
    default EconomyResponse setCurrencyBalance(OfflinePlayer player, String currency, double targetBalance) {
        if (player == null || Double.isNaN(targetBalance) || Double.isInfinite(targetBalance) || targetBalance < 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid player or target balance");
        }
        double current = getCurrencyBalance(player, currency);
        double diff = targetBalance - current;
        if (Math.abs(diff) < 1e-9) {
            return new EconomyResponse(0, current, EconomyResponse.ResponseType.SUCCESS, "");
        }
        return diff > 0
                ? depositCurrencyPlayer(player, currency, diff)
                : withdrawCurrencyPlayer(player, currency, -diff);
    }

    /**
     * Sets a player's balance by UUID for a given currency to an exact target value.
     */
    default EconomyResponse setCurrencyBalance(UUID playerUuid, String currency, double targetBalance) {
        if (playerUuid == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Player UUID cannot be null");
        }
        return setCurrencyBalance(Bukkit.getOfflinePlayer(playerUuid), currency, targetBalance);
    }

    /**
     * Transfers an amount in a specific currency from one player to another, with automatic rollback on deposit failure.
     */
    default EconomyResponse transferCurrency(OfflinePlayer from, OfflinePlayer to, String currency, double amount) {
        if (from == null || to == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Sender and receiver must not be null");
        }
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Transfer amount must be positive");
        }
        if (from.getUniqueId().equals(to.getUniqueId())) {
            return new EconomyResponse(0, getCurrencyBalance(from, currency), EconomyResponse.ResponseType.FAILURE, "Cannot transfer to self");
        }
        EconomyResponse withdrawRes = withdrawCurrencyPlayer(from, currency, amount);
        if (!withdrawRes.transactionSuccess()) {
            return withdrawRes;
        }
        EconomyResponse depositRes = depositCurrencyPlayer(to, currency, amount);
        if (!depositRes.transactionSuccess()) {
            depositCurrencyPlayer(from, currency, amount);
            return depositRes;
        }
        return new EconomyResponse(amount, withdrawRes.balance, EconomyResponse.ResponseType.SUCCESS, "");
    }

    /**
     * Transfers an amount in a specific currency between two players by UUID.
     */
    default EconomyResponse transferCurrency(UUID fromUuid, UUID toUuid, String currency, double amount) {
        if (fromUuid == null || toUuid == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Sender and receiver UUIDs must not be null");
        }
        return transferCurrency(Bukkit.getOfflinePlayer(fromUuid), Bukkit.getOfflinePlayer(toUuid), currency, amount);
    }

    /**
     * Transfers an amount in a specific currency from one player to another with an optional audit/event reason.
     */
    default EconomyResponse transferCurrency(OfflinePlayer from, OfflinePlayer to, String currency, double amount, String reason) {
        EconomyResponse res = transferCurrency(from, to, currency, amount);
        if (res.transactionSuccess() && reason != null) {
            return new EconomyResponse(res.amount, res.balance, res.type, reason);
        }
        return res;
    }
}
