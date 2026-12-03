package net.milkbowl.vault.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Interface providing real-time exchange rates and conversion capabilities between multi-currencies in VaultX.
 */
public interface CurrencyExchangeAPI {

    /**
     * Result of executing an actual currency exchange for a player.
     */
    record ExchangeResult(
            boolean success,
            String message,
            double receivedAmount,
            double newFromBalance,
            double newToBalance
    ) {}

    /**
     * Gets the exchange multiplier from source currency to target currency.
     * @param fromCurrency Source currency ID (e.g. "gems")
     * @param toCurrency Target currency ID (e.g. "dollars")
     * @return Exchange multiplier (1.0 if identical or unregistered)
     */
    double getExchangeRate(String fromCurrency, String toCurrency);

    /**
     * Converts an amount from source currency to target currency (pure calculation, does not modify balances).
     * @param fromCurrency Source currency ID
     * @param toCurrency Target currency ID
     * @param amount Source amount
     * @return Converted amount in target currency
     */
    double convert(String fromCurrency, String toCurrency, double amount);

    /**
     * @return Map of all active currency exchange rates configured in VaultX.
     */
    Map<String, Double> getAllExchangeRates();

    /**
     * Executes an atomic currency exchange for a player, withdrawing {@code amount} from {@code fromCurrency}
     * and depositing the converted amount into {@code toCurrency}.
     */
    default ExchangeResult exchange(OfflinePlayer player, String fromCurrency, String toCurrency, double amount) {
        return new ExchangeResult(false, "Currency exchange execution is not supported by this provider.", 0, 0, 0);
    }

    /**
     * Executes an atomic currency exchange for a player by UUID.
     */
    default ExchangeResult exchange(UUID playerUuid, String fromCurrency, String toCurrency, double amount) {
        if (playerUuid == null) {
            return new ExchangeResult(false, "Player UUID cannot be null.", 0, 0, 0);
        }
        return exchange(Bukkit.getOfflinePlayer(playerUuid), fromCurrency, toCurrency, amount);
    }

    /**
     * Asynchronously executes an atomic currency exchange for a player.
     */
    default CompletableFuture<ExchangeResult> exchangeAsync(OfflinePlayer player, String fromCurrency, String toCurrency, double amount) {
        return CompletableFuture.supplyAsync(() -> exchange(player, fromCurrency, toCurrency, amount));
    }

    /**
     * Asynchronously executes an atomic currency exchange for a player by UUID.
     */
    default CompletableFuture<ExchangeResult> exchangeAsync(UUID playerUuid, String fromCurrency, String toCurrency, double amount) {
        return CompletableFuture.supplyAsync(() -> exchange(playerUuid, fromCurrency, toCurrency, amount));
    }
}
