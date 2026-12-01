package fr.skynex.vaultx.builder;

import fr.skynex.vaultx.util.VaultXHook;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.OfflinePlayer;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Fluent builder pattern for constructing, validating, and executing complex asynchronous VaultX transfers.
 */
public class VaultTransactionBuilder {

    private OfflinePlayer sender;
    private OfflinePlayer receiver;
    private String currency = "default";
    private double amount = 0.0;
    private boolean applyTax = false;
    private String reason = null;

    private VaultTransactionBuilder() {}

    public static VaultTransactionBuilder create() {
        return new VaultTransactionBuilder();
    }

    public VaultTransactionBuilder from(OfflinePlayer sender) {
        this.sender = sender;
        return this;
    }

    public VaultTransactionBuilder to(OfflinePlayer receiver) {
        this.receiver = receiver;
        return this;
    }

    public VaultTransactionBuilder currency(String currency) {
        this.currency = currency != null ? currency : "default";
        return this;
    }

    public VaultTransactionBuilder amount(double amount) {
        this.amount = amount;
        return this;
    }

    public VaultTransactionBuilder applyTax(boolean applyTax) {
        this.applyTax = applyTax;
        return this;
    }

    public VaultTransactionBuilder reason(String reason) {
        this.reason = reason;
        return this;
    }

    /**
     * Asynchronously executes the transaction using the registered MultiCurrencyEconomy service.
     *
     * @return Future containing EconomyResponse
     */
    public CompletableFuture<EconomyResponse> executeAsync() {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return CompletableFuture.completedFuture(
                    new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Transaction amount must be a finite number strictly greater than zero.")
            );
        }

        return CompletableFuture.supplyAsync(() -> {
            var multiEconOpt = VaultXHook.getMultiCurrencyEconomy();
            if (multiEconOpt.isEmpty()) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "VaultX MultiCurrencyEconomy service provider is not registered.");
            }

            MultiCurrencyEconomy econ = multiEconOpt.get();

            double netReceiveAmount = amount;
            if (applyTax) {
                double taxRatePercent = VaultXHook.getInflationAPI()
                        .map(api -> api.getTransactionTaxRate(currency))
                        .orElse(0.0);
                if (taxRatePercent > 0.0 && taxRatePercent < 100.0) {
                    netReceiveAmount = Math.max(0.0, amount - (amount * (taxRatePercent / 100.0)));
                }
            }

            if (sender != null) {
                var withdrawRes = econ.withdrawCurrencyPlayer(sender, currency, amount);
                if (!withdrawRes.transactionSuccess()) {
                    return withdrawRes;
                }
            }

            if (receiver != null && netReceiveAmount > 0.0) {
                var depositRes = econ.depositCurrencyPlayer(receiver, currency, netReceiveAmount);
                if (!depositRes.transactionSuccess()) {
                    // Rollback sender if deposit fails
                    if (sender != null) {
                        econ.depositCurrencyPlayer(sender, currency, amount);
                    }
                    return depositRes;
                }
            }

            double newBal = sender != null ? econ.getCurrencyBalance(sender, currency) : (receiver != null ? econ.getCurrencyBalance(receiver, currency) : 0);
            return new EconomyResponse(netReceiveAmount, newBal, EconomyResponse.ResponseType.SUCCESS, reason);
        });
    }
}
