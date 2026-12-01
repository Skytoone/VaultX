package net.milkbowl.vault.economy.service;

import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultBatchTransactionAPI;
import net.milkbowl.vault.util.StripedLock;
import org.bukkit.Bukkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Specialized service for executing atomic transaction batches with automated rollback
 * and deadlock-free sorted per-account locking.
 */
public class BatchTransactionService implements VaultBatchTransactionAPI {

    private final MultiCurrencyEconomy economy;
    private final ExecutorService asyncExecutor;
    private final StripedLock batchLocks = new StripedLock();

    public BatchTransactionService(MultiCurrencyEconomy economy, ExecutorService asyncExecutor) {
        this.economy = economy;
        this.asyncExecutor = asyncExecutor;
    }

    @Override
    public CompletableFuture<BatchResult> executeAtomicBatchAsync(List<BatchOperation> operations) {
        return CompletableFuture.supplyAsync(() -> {
            if (operations == null || operations.isEmpty()) {
                return new BatchResult(true, "Empty operations list", Collections.emptyList());
            }

            // Collect unique player UUIDs in deterministic order to avoid deadlocks
            Set<UUID> sortedUuids = new TreeSet<>();
            for (BatchOperation op : operations) {
                if (op == null || op.player() == null || Double.isNaN(op.amount()) || Double.isInfinite(op.amount()) || op.amount() <= 0) {
                    return new BatchResult(false, "Invalid batch operation detected.", Collections.emptyList());
                }
                sortedUuids.add(op.player().getUniqueId());
            }

            // Acquire unique stripe locks in deterministic identity order
            List<ReentrantLock> acquiredLocks = new ArrayList<>();
            for (UUID uuid : sortedUuids) {
                ReentrantLock lock = batchLocks.getLock(uuid);
                if (!acquiredLocks.contains(lock)) {
                    acquiredLocks.add(lock);
                }
            }
            acquiredLocks.sort(java.util.Comparator.comparingInt(System::identityHashCode));

            for (ReentrantLock lock : acquiredLocks) {
                lock.lock();
            }

            try {
                List<EconomyResponse> responses = new ArrayList<>();
                List<BatchOperation> executed = new ArrayList<>();

                for (BatchOperation op : operations) {
                    EconomyResponse resp;
                    if (op.type() == OperationType.DEPOSIT) {
                        resp = economy.depositCurrencyPlayer(op.player(), op.currency(), op.amount());
                    } else {
                        resp = economy.withdrawCurrencyPlayer(op.player(), op.currency(), op.amount());
                    }
                    responses.add(resp);

                    if (!resp.transactionSuccess()) {
                        // ROLLBACK executed operations in reverse order
                        for (int i = executed.size() - 1; i >= 0; i--) {
                            BatchOperation exec = executed.get(i);
                            EconomyResponse rbResp = (exec.type() == OperationType.DEPOSIT)
                                    ? economy.withdrawCurrencyPlayer(exec.player(), exec.currency(), exec.amount())
                                    : economy.depositCurrencyPlayer(exec.player(), exec.currency(), exec.amount());
                            if (rbResp == null || !rbResp.transactionSuccess()) {
                                Bukkit.getLogger().severe("[VaultX Batch] CRITICAL: Rollback failed for player "
                                        + exec.player().getUniqueId() + " (" + exec.type() + " " + exec.amount()
                                        + " " + exec.currency() + "): " + (rbResp != null ? rbResp.errorMessage : "null"));
                            }
                        }
                        return new BatchResult(false,
                                "Operation failed: " + resp.errorMessage + ". All batch operations rolled back.",
                                responses);
                    }
                    executed.add(op);
                }
                return new BatchResult(true, null, responses);
            } finally {
                for (int i = acquiredLocks.size() - 1; i >= 0; i--) {
                    acquiredLocks.get(i).unlock();
                }
            }
        }, asyncExecutor);
    }
}
