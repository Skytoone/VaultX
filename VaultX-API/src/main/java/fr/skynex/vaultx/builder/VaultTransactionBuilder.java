package fr.skynex.vaultx.builder;

import fr.skynex.vaultx.util.VaultXHook;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Fluent builder pattern for constructing, validating, and executing VaultX transfers
 * synchronously or asynchronously.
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

    public VaultTransactionBuilder from(UUID senderUuid) {
        this.sender = senderUuid != null ? Bukkit.getOfflinePlayer(senderUuid) : null;
        return this;
    }

    public VaultTransactionBuilder to(OfflinePlayer receiver) {
        this.receiver = receiver;
        return this;
    }

    public VaultTransactionBuilder to(UUID receiverUuid) {
        this.receiver = receiverUuid != null ? Bukkit.getOfflinePlayer(receiverUuid) : null;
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
     * Synchronously executes the transaction using the registered MultiCurrencyEconomy service.
     *
     * @return EconomyResponse describing the outcome
     */
    public EconomyResponse execute() {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    "Transaction amount must be a finite number strictly greater than zero.");
        }
        if (sender == null && receiver == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    "At least one of sender or receiver must be specified.");
        }

        var multiEconOpt = VaultXHook.getMultiCurrencyEconomy();
        if (multiEconOpt.isEmpty()) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    "VaultX MultiCurrencyEconomy service provider is not registered.");
        }

        MultiCurrencyEconomy econ = multiEconOpt.get();
        Supplier<EconomyResponse> action = () -> executeInternal(econ);

        var lockOpt = VaultXHook.getLockAPI();
        if (lockOpt.isPresent()) {
            OfflinePlayer lockTarget = sender != null ? sender : receiver;
            return lockOpt.get().computeWithLock(lockTarget, action);
        }
        return action.get();
    }

    /**
     * Asynchronously executes the transaction using VaultAsyncEconomy if available, or a background future otherwise.
     *
     * @return Future containing EconomyResponse
     */
    public CompletableFuture<EconomyResponse> executeAsync() {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return CompletableFuture.completedFuture(
                    new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                            "Transaction amount must be a finite number strictly greater than zero.")
            );
        }
        if (sender == null && receiver == null) {
            return CompletableFuture.completedFuture(
                    new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                            "At least one of sender or receiver must be specified.")
            );
        }

        // Delegate to VaultAsyncEconomy for single-sided untaxed operations so it uses VaultX's Virtual Thread executor
        if (!applyTax) {
            var asyncOpt = VaultXHook.getAsyncEconomy();
            if (asyncOpt.isPresent()) {
                var asyncEcon = asyncOpt.get();
                if (sender != null && receiver != null) {
                    return asyncEcon.transferCurrencyAsync(sender, receiver, currency, amount)
                            .thenApply(res -> res.transactionSuccess() && reason != null
                                    ? new EconomyResponse(res.amount, res.balance, res.type, reason)
                                    : res);
                }
                if (sender != null) {
                    return asyncEcon.withdrawCurrencyPlayerAsync(sender, currency, amount)
                            .thenApply(res -> res.transactionSuccess() && reason != null
                                    ? new EconomyResponse(res.amount, res.balance, res.type, reason)
                                    : res);
                }
                return asyncEcon.depositCurrencyPlayerAsync(receiver, currency, amount)
                        .thenApply(res -> res.transactionSuccess() && reason != null
                                ? new EconomyResponse(res.amount, res.balance, res.type, reason)
                                : res);
            }
        }

        return CompletableFuture.supplyAsync(this::execute);
    }

    private EconomyResponse executeInternal(MultiCurrencyEconomy econ) {
        double netReceiveAmount = amount;
        if (applyTax) {
            double taxRatePercent = VaultXHook.getInflationAPI()
                    .map(api -> api.getTransactionTaxRate(currency))
                    .orElse(0.0);
            if (taxRatePercent > 0.0 && taxRatePercent < 100.0) {
                netReceiveAmount = Math.max(0.0, amount - (amount * (taxRatePercent / 100.0)));
            }
        }

        if (sender != null && receiver != null && !applyTax) {
            EconomyResponse transferRes = econ.transferCurrency(sender, receiver, currency, amount);
            if (transferRes.transactionSuccess() && reason != null) {
                return new EconomyResponse(transferRes.amount, transferRes.balance, transferRes.type, reason);
            }
            return transferRes;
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
                if (sender != null) {
                    econ.depositCurrencyPlayer(sender, currency, amount);
                }
                return depositRes;
            }
        }

        double newBal = sender != null
                ? econ.getCurrencyBalance(sender, currency)
                : econ.getCurrencyBalance(receiver, currency);
        return new EconomyResponse(netReceiveAmount, newBal, EconomyResponse.ResponseType.SUCCESS, reason);
    }
}
