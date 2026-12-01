package net.milkbowl.vault.economy.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.OptimizedEconomy;
import net.milkbowl.vault.economy.VaultLoanAPI;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.redis.LocalFailoverManager.LoanRecord;

/**
 * Service encapsulating database-backed credit score computations and loan creation/repayment workflows.
 */
public class LoanEconomyService implements VaultLoanAPI {

    private final Plugin plugin;
    private final ExecutorService asyncExecutor;
    private final OptimizedEconomy economy;

    public LoanEconomyService(Plugin plugin, ExecutorService asyncExecutor, OptimizedEconomy economy) {
        this.plugin = plugin;
        this.asyncExecutor = asyncExecutor;
        this.economy = economy;
    }

    @Override
    public CompletableFuture<Integer> getCreditScoreAsync(OfflinePlayer player) {
        return CompletableFuture.supplyAsync(() -> {
            if (player == null) return 300;
            double bal = economy.getBalance(player);
            LocalFailoverManager fm = Vault.getFailoverManager();
            double debt = fm != null ? fm.getPlayerDebt(player.getUniqueId()) : 0.0;
            int activeLoansCount = 0;
            if (fm != null) {
                for (LoanRecord r : fm.getLoansForPlayer(player.getUniqueId())) {
                    if ("ACTIVE".equalsIgnoreCase(r.status)) {
                        activeLoansCount++;
                    }
                }
            }
            int score = 650 + (int) Math.min(200, bal / 1000.0) - (int) Math.min(250, debt / 500.0) - (activeLoansCount * 25);
            return Math.min(850, Math.max(300, score));
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<EconomyResponse> takeLoanAsync(OfflinePlayer player, String currency,
            double amount, int durationDays, double interestRate) {
        if (!plugin.getConfig().getBoolean("loans.enabled", true)) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0,
                    EconomyResponse.ResponseType.FAILURE, "Loans feature is disabled in config.yml"));
        }
        if (player == null || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount)
                || durationDays <= 0 || durationDays > 3650
                || !net.milkbowl.vault.util.MoneyMath.isValidNonNegative(interestRate)) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0,
                    EconomyResponse.ResponseType.FAILURE, "Invalid loan parameters"));
        }

        final String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase();
        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Loan database unavailable");
            }

            double maxLoan = plugin.getConfig().contains("loans.max-borrow-amount")
                    ? plugin.getConfig().getDouble("loans.max-borrow-amount", 500000.0)
                    : plugin.getConfig().getDouble("loans.max-loan-amount", 100000.0);
            if (maxLoan > 0 && amount > maxLoan) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Loan exceeds maximum allowed amount (" + maxLoan + ")");
            }

            int maxActiveLoans = plugin.getConfig().contains("loans.max-loans-per-player")
                    ? plugin.getConfig().getInt("loans.max-loans-per-player", 3)
                    : plugin.getConfig().getInt("loans.max-active-loans", 3);
            List<LoanRecord> existing = fm.getLoansForPlayer(player.getUniqueId());
            long activeCount = existing.stream().filter(l -> "ACTIVE".equalsIgnoreCase(l.status)).count();
            if (activeCount >= maxActiveLoans) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Maximum active loans reached (" + maxActiveLoans + ")");
            }

            double normalizedRate = interestRate > 1.0 ? (interestRate / 100.0) : interestRate;
            double totalRepayment = amount * (1.0 + normalizedRate);
            long nextBilling = System.currentTimeMillis() + (durationDays * 86400000L / Math.max(1, Math.min(durationDays, 10)));

            String loanId = "loan_" + UUID.randomUUID().toString().substring(0, 8);
            LoanRecord record = new LoanRecord(
                    loanId,
                    player.getUniqueId(),
                    "central_bank:" + curr,
                    amount,
                    totalRepayment,
                    normalizedRate,
                    nextBilling,
                    "ACTIVE"
            );

            EconomyResponse depRes = "default".equals(curr)
                    ? economy.depositPlayer(player, amount)
                    : economy.depositCurrencyPlayer(player, curr, amount);
            if (depRes == null || !depRes.transactionSuccess()) {
                return depRes != null ? depRes
                        : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Failed to disburse loan funds");
            }

            fm.saveLoan(record);
            return new EconomyResponse(amount, depRes.balance, EconomyResponse.ResponseType.SUCCESS, loanId);
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<EconomyResponse> repayLoanAsync(OfflinePlayer player, String loanId, double amount) {
        if (!plugin.getConfig().getBoolean("loans.enabled", true)) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0,
                    EconomyResponse.ResponseType.FAILURE, "Loans feature is disabled in config.yml"));
        }
        if (player == null || loanId == null || loanId.isEmpty()
                || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0,
                    EconomyResponse.ResponseType.FAILURE, "Invalid loan repayment parameters"));
        }

        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Loan database unavailable");
            }

            List<LoanRecord> playerLoans = fm.getLoansForPlayer(player.getUniqueId());
            LoanRecord target = null;
            for (LoanRecord r : playerLoans) {
                if (r.id.equals(loanId) && "ACTIVE".equalsIgnoreCase(r.status)) {
                    target = r;
                    break;
                }
            }
            if (target == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Active loan not found: " + loanId);
            }

            double payment = Math.min(amount, target.remaining);
            String curr = target.bankName != null && target.bankName.startsWith("central_bank:")
                    ? target.bankName.substring("central_bank:".length())
                    : "default";

            EconomyResponse wRes = "default".equalsIgnoreCase(curr)
                    ? economy.withdrawPlayer(player, payment)
                    : economy.withdrawCurrencyPlayer(player, curr, payment);
            if (wRes == null || !wRes.transactionSuccess()) {
                return wRes != null ? wRes
                        : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Insufficient funds for repayment");
            }

            double newRemaining = Math.max(0.0, target.remaining - payment);
            String newStatus = newRemaining <= 0.001 ? "PAID" : "ACTIVE";
            fm.updateLoanRemaining(target.id, newRemaining <= 0.001 ? 0.0 : newRemaining, newStatus);

            return new EconomyResponse(payment, wRes.balance, EconomyResponse.ResponseType.SUCCESS,
                    newStatus.equals("PAID") ? "Loan fully repaid" : "Partial repayment applied");
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<LoanDetails>> getActiveLoansAsync(OfflinePlayer player) {
        if (player == null) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) return Collections.emptyList();

            List<LoanDetails> result = new ArrayList<>();
            for (LoanRecord r : fm.getLoansForPlayer(player.getUniqueId())) {
                if ("ACTIVE".equalsIgnoreCase(r.status)) {
                    String curr = r.bankName != null && r.bankName.startsWith("central_bank:")
                            ? r.bankName.substring("central_bank:".length())
                            : "default";
                    int remainingDays = Math.max(1, (int) Math.ceil(Math.max(0L, r.nextBilling - System.currentTimeMillis()) / 86400000.0));
                    result.add(new LoanDetails(
                            r.id,
                            r.borrower,
                            curr,
                            r.principal,
                            r.remaining,
                            r.interestRate,
                            remainingDays,
                            r.nextBilling
                    ));
                }
            }
            return result;
        }, asyncExecutor);
    }
}
