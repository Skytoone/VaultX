package net.milkbowl.vault.economy.service;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.*;
import net.milkbowl.vault.persistence.repository.EnterpriseBankingRepository;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.util.FoliaScheduler;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.function.BiConsumer;

/**
 * Encapsulates advanced enterprise economy services (Snapshots, MultiSig, AMM Exchange,
 * Smart Contracts, Standing Orders, Cashback & Loyalty) backed by full database persistence
 * and thread-safe state management.
 */
public class AdvancedBankingService implements VaultSnapshotAPI, VaultMultiSigAPI, VaultAMMExchangeAPI, VaultSmartContractAPI, VaultStandingOrderAPI, VaultCashbackLoyaltyAPI {

    private final Plugin plugin;
    private final ExecutorService asyncExecutor;

    private final Map<String, MultiSigAccountDetails> multiSigAccounts = new ConcurrentHashMap<>();
    private final Map<String, PendingMultiSigTransaction> pendingMultiSigTxs = new ConcurrentHashMap<>();
    private final Map<String, LiquidityPool> ammPools = new ConcurrentHashMap<>();
    private final Map<String, SmartContract> smartContracts = new ConcurrentHashMap<>();
    private final Map<String, StandingOrder> standingOrders = new ConcurrentHashMap<>();
    private final Map<UUID, double[]> loyaltyCache = new ConcurrentHashMap<>(); // [totalSpent, loyaltyPoints]

    private static final int MAX_LOYALTY_CACHE_SIZE = 5000;

    private final java.util.concurrent.locks.ReentrantLock multiSigLock = new java.util.concurrent.locks.ReentrantLock();
    private final java.util.concurrent.locks.ReentrantLock ammLock = new java.util.concurrent.locks.ReentrantLock();
    private final java.util.concurrent.locks.ReentrantLock contractLock = new java.util.concurrent.locks.ReentrantLock();
    private final java.util.concurrent.locks.ReentrantLock standingOrderLock = new java.util.concurrent.locks.ReentrantLock();
    private final java.util.concurrent.locks.ReentrantLock loyaltyLock = new java.util.concurrent.locks.ReentrantLock();

    private BukkitTask backgroundTask;

    public void evictLoyaltyCache(UUID uuid) {
        if (uuid != null) {
            loyaltyCache.remove(uuid);
        }
    }

    public AdvancedBankingService(ExecutorService asyncExecutor) {
        this(null, asyncExecutor);
    }

    public AdvancedBankingService(Plugin plugin, ExecutorService asyncExecutor) {
        this.plugin = plugin;
        this.asyncExecutor = asyncExecutor;
        if (plugin != null) {
            FoliaScheduler.runAsync(plugin, this::loadAllFromDb);
            this.backgroundTask = FoliaScheduler.runTimerAsync(plugin, this::runPeriodicMaintenance, 1200L, 1200L);
        } else {
            loadAllFromDb();
        }
    }

    private EnterpriseBankingRepository getRepo() {
        LocalFailoverManager fm = Vault.getFailoverManager();
        return fm != null ? fm.getEnterpriseBankingRepository() : null;
    }

    private OptimizedEconomy getPrimaryEcon() {
        return Vault.getPrimaryEconomy();
    }

    private void loadAllFromDb() {
        EnterpriseBankingRepository repo = getRepo();
        if (repo == null) return;
        try {
            multiSigAccounts.putAll(repo.loadAllMultiSigAccounts());
            pendingMultiSigTxs.putAll(repo.loadPendingMultiSigTransactions());
            ammPools.putAll(repo.loadAllAmmPools());
            smartContracts.putAll(repo.loadActiveSmartContracts());
            Map<String, StandingOrder> loadedOrders = repo.loadAllStandingOrders();
            if (loadedOrders != null) {
                for (Map.Entry<String, StandingOrder> e : loadedOrders.entrySet()) {
                    if (e.getValue() != null && e.getValue().status == OrderStatus.ACTIVE) {
                        standingOrders.put(e.getKey(), e.getValue());
                    }
                }
            }
        } catch (Exception e) {
            if (plugin != null) {
                plugin.getLogger().warning("[VaultX Enterprise] Failed to load enterprise banking state: " + e.getMessage());
            }
        }
    }

    private void runPeriodicMaintenance() {
        long now = System.currentTimeMillis();
        // 1. Expire smart contracts and refund locked escrow to creators
        List<String> expiredContracts = new ArrayList<>();
        for (SmartContract c : smartContracts.values()) {
            if (c.status == ContractStatus.ACTIVE && c.expiresAt > 0 && now >= c.expiresAt) {
                expiredContracts.add(c.contractId);
            }
        }
        for (String id : expiredContracts) {
            expireSmartContract(id);
        }

        // 2. Process due standing orders
        List<String> dueOrders = new ArrayList<>();
        for (StandingOrder o : standingOrders.values()) {
            if (o.status == OrderStatus.ACTIVE && now >= o.nextPaymentTime) {
                dueOrders.add(o.orderId);
            }
        }
        for (String orderId : dueOrders) {
            processOrderInternal(orderId);
        }

        // 3. Expire stale pending multi-sig transactions
        multiSigLock.lock();
        try {
            EnterpriseBankingRepository repo = getRepo();
            pendingMultiSigTxs.entrySet().removeIf(entry -> {
                if (now >= entry.getValue().expiresAt) {
                    if (repo != null) {
                        repo.saveMultiSigTransaction(entry.getValue(), "EXPIRED");
                    }
                    return true;
                }
                return false;
            });
        } finally {
            multiSigLock.unlock();
        }

        // 4. Evict offline players from loyaltyCache if it exceeds cap
        if (loyaltyCache.size() > MAX_LOYALTY_CACHE_SIZE) {
            loyaltyCache.keySet().removeIf(uuid -> Bukkit.getPlayer(uuid) == null);
            if (loyaltyCache.size() > MAX_LOYALTY_CACHE_SIZE) {
                loyaltyCache.clear();
            }
        }
    }

    public void shutdown() {
        if (backgroundTask != null) {
            try {
                backgroundTask.cancel();
            } catch (Exception ignored) {}
            backgroundTask = null;
        }
        multiSigAccounts.clear();
        pendingMultiSigTxs.clear();
        ammPools.clear();
        smartContracts.clear();
        standingOrders.clear();
        loyaltyCache.clear();
    }

    private static EconomyResponse withdraw(MultiCurrencyEconomy econ, OfflinePlayer player, String currency, double amount) {
        if (currency == null || currency.equalsIgnoreCase("default")) {
            return econ.withdrawPlayer(player, amount);
        }
        return econ.withdrawCurrencyPlayer(player, currency, amount);
    }

    private static EconomyResponse deposit(MultiCurrencyEconomy econ, OfflinePlayer player, String currency, double amount) {
        if (currency == null || currency.equalsIgnoreCase("default")) {
            return econ.depositPlayer(player, amount);
        }
        return econ.depositCurrencyPlayer(player, currency, amount);
    }

    // =========================================================================
    // 1. VaultSnapshotAPI (Fixed: SETS exact balance instead of depositing!)
    // =========================================================================

    @Override
    public CompletableFuture<VaultSnapshotAPI.EconomySnapshot> createSnapshotAsync(String label) {
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ == null) return CompletableFuture.completedFuture(null);
        return createSnapshotAsync(label, econ.getSupportedCurrencies(), econ.getBalanceCacheManager());
    }

    public CompletableFuture<VaultSnapshotAPI.EconomySnapshot> createSnapshotAsync(
            String label,
            List<String> currencies,
            BalanceCacheManager balanceCacheManager) {
        return CompletableFuture.supplyAsync(() -> {
            String snapshotId = "snap_" + System.currentTimeMillis() + "_"
                    + UUID.randomUUID().toString().substring(0, 6);
            long timestamp = System.currentTimeMillis();

            Map<UUID, Map<String, Double>> snapshotBalances = balanceCacheManager.collectAllCachedBalances();

            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm != null) {
                for (String curr : currencies) {
                    Map<UUID, Double> topMap = fm.getTopBalances(curr, 10000);
                    if (topMap != null) {
                        for (Map.Entry<UUID, Double> tEntry : topMap.entrySet()) {
                            snapshotBalances.computeIfAbsent(tEntry.getKey(), k -> new HashMap<>())
                                    .putIfAbsent(curr.toLowerCase(), tEntry.getValue());
                        }
                    }
                }
            }

            int totalAccounts = snapshotBalances.size();
            double totalNetWorth = 0.0;
            for (Map<String, Double> pBals : snapshotBalances.values()) {
                for (Double val : pBals.values()) {
                    if (val != null && val > 0) totalNetWorth += val;
                }
            }

            if (fm != null) {
                fm.createSnapshot(snapshotId, label != null ? label : "Snapshot " + snapshotId,
                        timestamp, totalAccounts, totalNetWorth, snapshotBalances);
            }

            return new VaultSnapshotAPI.EconomySnapshot(snapshotId, timestamp,
                    label != null ? label : "Snapshot " + snapshotId, totalAccounts, totalNetWorth);
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Boolean> restoreServerSnapshotAsync(String snapshotId) {
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ == null) return CompletableFuture.completedFuture(false);
        return restoreServerSnapshotAsync(snapshotId, econ.getBalanceCacheManager(),
                (op, entry) -> econ.setCurrencyBalance(op, entry.getKey(), entry.getValue()));
    }

    public CompletableFuture<Boolean> restoreServerSnapshotAsync(
            String snapshotId,
            BalanceCacheManager balanceCacheManager,
            BiConsumer<OfflinePlayer, Map.Entry<String, Double>> balanceSaver) {
        return CompletableFuture.supplyAsync(() -> {
            if (snapshotId == null) return false;
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) return false;

            Map<UUID, Map<String, Double>> snapshotBalances = fm.getSnapshotBalances(snapshotId);
            if (snapshotBalances.isEmpty()) return false;

            balanceCacheManager.getBalanceCache().clear();
            balanceCacheManager.getOfflineBalanceCache().clear();

            for (Map.Entry<UUID, Map<String, Double>> entry : snapshotBalances.entrySet()) {
                OfflinePlayer op = Bukkit.getOfflinePlayer(entry.getKey());
                for (Map.Entry<String, Double> bEntry : entry.getValue().entrySet()) {
                    balanceSaver.accept(op, bEntry);
                }
            }
            return true;
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Boolean> restorePlayerSnapshotAsync(UUID playerUuid, String snapshotId) {
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ == null) return CompletableFuture.completedFuture(false);
        return restorePlayerSnapshotAsync(playerUuid, snapshotId, econ.getBalanceCacheManager(),
                (op, entry) -> econ.setCurrencyBalance(op, entry.getKey(), entry.getValue()));
    }

    public CompletableFuture<Boolean> restorePlayerSnapshotAsync(
            UUID playerUuid,
            String snapshotId,
            BalanceCacheManager balanceCacheManager,
            BiConsumer<OfflinePlayer, Map.Entry<String, Double>> balanceSaver) {
        return CompletableFuture.supplyAsync(() -> {
            if (playerUuid == null || snapshotId == null) return false;
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) return false;

            Map<String, Double> playerBals = fm.getPlayerSnapshotBalances(playerUuid, snapshotId);
            if (playerBals.isEmpty()) return false;

            balanceCacheManager.getBalanceCache().remove(playerUuid);
            balanceCacheManager.getOfflineBalanceCache().remove(playerUuid);

            OfflinePlayer op = Bukkit.getOfflinePlayer(playerUuid);
            for (Map.Entry<String, Double> entry : playerBals.entrySet()) {
                balanceSaver.accept(op, entry);
            }
            return true;
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<VaultSnapshotAPI.EconomySnapshot>> getSnapshotsAsync(int limit) {
        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            return fm != null ? fm.getSnapshotsFromDb(limit) : Collections.emptyList();
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Boolean> deleteSnapshotAsync(String snapshotId) {
        return CompletableFuture.supplyAsync(() -> {
            if (snapshotId == null) return false;
            LocalFailoverManager fm = Vault.getFailoverManager();
            return fm != null && fm.deleteSnapshotFromDb(snapshotId);
        }, asyncExecutor);
    }

    // =========================================================================
    // 2. VaultMultiSigAPI
    // =========================================================================

    @Override
    public CompletableFuture<MultiSigResult> createAccountAsync(String accountName, String currency, List<UUID> initialMembers, int requiredSignatures) {
        return CompletableFuture.supplyAsync(() -> {
            if (accountName == null || accountName.trim().isEmpty()) {
                return new MultiSigResult(false, "Account name cannot be empty.", null);
            }
            if (initialMembers == null || initialMembers.isEmpty()) {
                return new MultiSigResult(false, "At least one initial member is required.", null);
            }
            List<UUID> uniqueMembers = new ArrayList<>(new LinkedHashSet<>(initialMembers));
            if (requiredSignatures < 1 || requiredSignatures > uniqueMembers.size()) {
                return new MultiSigResult(false, "Required signatures must be between 1 and member count.", null);
            }
            String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase();
            String accountId = "ms_" + UUID.randomUUID().toString().substring(0, 8);
            MultiSigAccountDetails acc = new MultiSigAccountDetails(
                    accountId, accountName.trim(), curr, 0.0, requiredSignatures, uniqueMembers, new HashMap<>()
            );
            multiSigLock.lock();
            try {
                multiSigAccounts.put(accountId, acc);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveMultiSigAccount(acc);
            } finally {
                multiSigLock.unlock();
            }
            return new MultiSigResult(true, "Multi-sig account created successfully.", accountId);
        }, asyncExecutor);
    }

    /**
     * Helper to deposit player funds into a Multi-Sig account.
     */
    public CompletableFuture<MultiSigResult> depositToAccountAsync(String accountId, OfflinePlayer depositor, double amount) {
        return CompletableFuture.supplyAsync(() -> {
            if (accountId == null || depositor == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
                return new MultiSigResult(false, "Invalid deposit arguments.", null);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new MultiSigResult(false, "Economy provider unavailable.", null);
            }
            multiSigLock.lock();
            try {
                MultiSigAccountDetails acc = multiSigAccounts.get(accountId);
                if (acc == null) {
                    return new MultiSigResult(false, "Multi-sig account not found.", null);
                }
                EconomyResponse wRes = withdraw(econ, depositor, acc.currency, amount);
                if (wRes == null || !wRes.transactionSuccess()) {
                    return new MultiSigResult(false, "Insufficient funds to deposit.", null);
                }
                MultiSigAccountDetails updated = new MultiSigAccountDetails(
                        acc.accountId, acc.name, acc.currency, acc.balance + amount,
                        acc.requiredSignatures, acc.memberUuids, acc.rankDailyLimits
                );
                multiSigAccounts.put(accountId, updated);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveMultiSigAccount(updated);
                return new MultiSigResult(true, "Deposited " + amount + " into multi-sig account.", accountId);
            } finally {
                multiSigLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<MultiSigResult> requestWithdrawalAsync(String accountId, OfflinePlayer requester, OfflinePlayer recipient, double amount) {
        return CompletableFuture.supplyAsync(() -> {
            if (accountId == null || requester == null || recipient == null
                    || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
                return new MultiSigResult(false, "Invalid withdrawal request parameters.", null);
            }
            multiSigLock.lock();
            try {
                MultiSigAccountDetails acc = multiSigAccounts.get(accountId);
                if (acc == null) {
                    return new MultiSigResult(false, "Multi-sig account not found.", null);
                }
                if (!acc.memberUuids.contains(requester.getUniqueId())) {
                    return new MultiSigResult(false, "Requester is not a member of this multi-sig account.", null);
                }
                if (acc.balance < amount) {
                    return new MultiSigResult(false, "Insufficient multi-sig account balance.", null);
                }

                String txId = "tx_" + UUID.randomUUID().toString().substring(0, 8);
                List<UUID> signers = new ArrayList<>();
                signers.add(requester.getUniqueId());
                long expiresAt = System.currentTimeMillis() + 86400000L; // 24h expiry

                PendingMultiSigTransaction tx = new PendingMultiSigTransaction(
                        txId, accountId, requester.getUniqueId(), recipient.getUniqueId(),
                        amount, acc.currency, signers, acc.requiredSignatures, expiresAt
                );

                // If only 1 signature is required, execute immediately!
                if (signers.size() >= acc.requiredSignatures) {
                    return executeMultiSigWithdrawalLocked(acc, tx);
                }

                pendingMultiSigTxs.put(txId, tx);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveMultiSigTransaction(tx, "PENDING");
                return new MultiSigResult(true, "Withdrawal requested (" + signers.size() + "/" + acc.requiredSignatures + " signatures).", txId);
            } finally {
                multiSigLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<MultiSigResult> signTransactionAsync(String txId, OfflinePlayer signer) {
        return CompletableFuture.supplyAsync(() -> {
            if (txId == null || signer == null) {
                return new MultiSigResult(false, "Invalid transaction ID or signer.", txId);
            }
            multiSigLock.lock();
            try {
                PendingMultiSigTransaction tx = pendingMultiSigTxs.get(txId);
                if (tx == null) {
                    return new MultiSigResult(false, "Pending transaction not found.", txId);
                }
                if (System.currentTimeMillis() >= tx.expiresAt) {
                    pendingMultiSigTxs.remove(txId);
                    EnterpriseBankingRepository repo = getRepo();
                    if (repo != null) repo.saveMultiSigTransaction(tx, "EXPIRED");
                    return new MultiSigResult(false, "Transaction has expired.", txId);
                }
                MultiSigAccountDetails acc = multiSigAccounts.get(tx.accountId);
                if (acc == null || !acc.memberUuids.contains(signer.getUniqueId())) {
                    return new MultiSigResult(false, "Signer is not an authorized member of this account.", txId);
                }
                if (tx.currentSigners.contains(signer.getUniqueId())) {
                    return new MultiSigResult(false, "Signer has already signed this transaction.", txId);
                }

                List<UUID> updatedSigners = new ArrayList<>(tx.currentSigners);
                updatedSigners.add(signer.getUniqueId());
                PendingMultiSigTransaction updatedTx = new PendingMultiSigTransaction(
                        tx.txId, tx.accountId, tx.requesterUuid, tx.targetUuid,
                        tx.amount, tx.currency, updatedSigners, tx.requiredSignatures, tx.expiresAt
                );

                if (updatedSigners.size() >= tx.requiredSignatures) {
                    pendingMultiSigTxs.remove(txId);
                    return executeMultiSigWithdrawalLocked(acc, updatedTx);
                }

                pendingMultiSigTxs.put(txId, updatedTx);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveMultiSigTransaction(updatedTx, "PENDING");
                return new MultiSigResult(true, "Signature recorded (" + updatedSigners.size() + "/" + tx.requiredSignatures + ").", txId);
            } finally {
                multiSigLock.unlock();
            }
        }, asyncExecutor);
    }

    private MultiSigResult executeMultiSigWithdrawalLocked(MultiSigAccountDetails acc, PendingMultiSigTransaction tx) {
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ == null) {
            return new MultiSigResult(false, "Economy provider unavailable.", tx.txId);
        }
        if (acc.balance < tx.amount) {
            EnterpriseBankingRepository repo = getRepo();
            if (repo != null) repo.saveMultiSigTransaction(tx, "FAILED");
            return new MultiSigResult(false, "Insufficient multi-sig account balance at execution time.", tx.txId);
        }

        OfflinePlayer recipient = Bukkit.getOfflinePlayer(tx.targetUuid);
        EconomyResponse depRes = deposit(econ, recipient, tx.currency, tx.amount);
        if (depRes == null || !depRes.transactionSuccess()) {
            return new MultiSigResult(false, "Failed to transfer funds to recipient.", tx.txId);
        }

        MultiSigAccountDetails updatedAcc = new MultiSigAccountDetails(
                acc.accountId, acc.name, acc.currency, acc.balance - tx.amount,
                acc.requiredSignatures, acc.memberUuids, acc.rankDailyLimits
        );
        multiSigAccounts.put(acc.accountId, updatedAcc);
        EnterpriseBankingRepository repo = getRepo();
        if (repo != null) {
            repo.saveMultiSigAccount(updatedAcc);
            repo.saveMultiSigTransaction(tx, "EXECUTED");
        }
        return new MultiSigResult(true, "Transaction threshold met and executed.", tx.txId);
    }

    @Override
    public CompletableFuture<MultiSigResult> cancelTransactionAsync(String txId, OfflinePlayer requester) {
        return CompletableFuture.supplyAsync(() -> {
            if (txId == null || requester == null) {
                return new MultiSigResult(false, "Invalid arguments.", txId);
            }
            multiSigLock.lock();
            try {
                PendingMultiSigTransaction tx = pendingMultiSigTxs.get(txId);
                if (tx == null) {
                    return new MultiSigResult(false, "Pending transaction not found.", txId);
                }
                MultiSigAccountDetails acc = multiSigAccounts.get(tx.accountId);
                boolean isMember = acc != null && acc.memberUuids.contains(requester.getUniqueId());
                if (!tx.requesterUuid.equals(requester.getUniqueId()) && !isMember) {
                    return new MultiSigResult(false, "Not authorized to cancel this transaction.", txId);
                }
                pendingMultiSigTxs.remove(txId);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveMultiSigTransaction(tx, "CANCELLED");
                return new MultiSigResult(true, "Transaction cancelled.", txId);
            } finally {
                multiSigLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<PendingMultiSigTransaction>> getPendingTransactionsAsync(String accountId) {
        return CompletableFuture.supplyAsync(() -> {
            if (accountId == null) return Collections.emptyList();
            long now = System.currentTimeMillis();
            List<PendingMultiSigTransaction> result = new ArrayList<>();
            for (PendingMultiSigTransaction tx : pendingMultiSigTxs.values()) {
                if (accountId.equals(tx.accountId) && now < tx.expiresAt) {
                    result.add(tx);
                }
            }
            return result;
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<MultiSigAccountDetails> getAccountDetailsAsync(String accountId) {
        return CompletableFuture.completedFuture(accountId != null ? multiSigAccounts.get(accountId) : null);
    }

    // =========================================================================
    // 3. VaultAMMExchangeAPI (Constant Product Automated Market Maker: x * y = k)
    // =========================================================================

    @Override
    public CompletableFuture<LiquidityPool> createPoolAsync(String baseCurrency, String targetCurrency, double initialBaseReserve, double initialTargetReserve, double feePercentage) {
        return CompletableFuture.supplyAsync(() -> {
            if (baseCurrency == null || targetCurrency == null || baseCurrency.equalsIgnoreCase(targetCurrency)) {
                return null;
            }
            if (Double.isNaN(initialBaseReserve) || Double.isInfinite(initialBaseReserve) || initialBaseReserve <= 0
                    || Double.isNaN(initialTargetReserve) || Double.isInfinite(initialTargetReserve) || initialTargetReserve <= 0
                    || Double.isNaN(feePercentage) || feePercentage < 0 || feePercentage >= 100) {
                return null;
            }
            String base = baseCurrency.toLowerCase();
            String target = targetCurrency.toLowerCase();
            String poolId = "pool_" + base + "_" + target;
            LiquidityPool pool = new LiquidityPool(poolId, base, target, initialBaseReserve, initialTargetReserve, feePercentage);
            ammLock.lock();
            try {
                ammPools.put(poolId, pool);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveAmmPool(pool);
            } finally {
                ammLock.unlock();
            }
            return pool;
        }, asyncExecutor);
    }

    private SwapQuote computeQuote(LiquidityPool pool, String currencyIn, double amountIn) {
        if (pool == null || currencyIn == null || Double.isNaN(amountIn) || Double.isInfinite(amountIn) || amountIn <= 0) {
            return null;
        }
        boolean isBaseIn = currencyIn.equalsIgnoreCase(pool.baseCurrency);
        boolean isTargetIn = currencyIn.equalsIgnoreCase(pool.targetCurrency);
        if (!isBaseIn && !isTargetIn) {
            return null;
        }
        double reserveIn = isBaseIn ? pool.baseReserve : pool.targetReserve;
        double reserveOut = isBaseIn ? pool.targetReserve : pool.baseReserve;
        String currencyOut = isBaseIn ? pool.targetCurrency : pool.baseCurrency;

        if (reserveIn <= 0 || reserveOut <= 0) return null;

        double feeAmount = net.milkbowl.vault.util.MoneyMath.percent(amountIn, pool.feePercentage);
        double effectiveIn = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(amountIn, feeAmount);
        if (effectiveIn <= 0) return null;

        // Constant product formula using BigDecimal: (reserveIn + effectiveIn) * (reserveOut - amountOut) = reserveIn * reserveOut
        double amountOut = net.milkbowl.vault.util.MoneyMath.divide(
                net.milkbowl.vault.util.MoneyMath.multiply(reserveOut, effectiveIn),
                net.milkbowl.vault.util.MoneyMath.add(reserveIn, effectiveIn)
        );
        double spotPrice = net.milkbowl.vault.util.MoneyMath.divide(reserveOut, reserveIn);
        double effectivePrice = net.milkbowl.vault.util.MoneyMath.divide(amountOut, effectiveIn);
        double priceImpactPct = spotPrice > 0 ? Math.max(0.0, (1.0 - (effectivePrice / spotPrice)) * 100.0) : 0.0;

        return new SwapQuote(currencyIn.toLowerCase(), amountIn, currencyOut, amountOut, priceImpactPct, feeAmount);
    }

    @Override
    public CompletableFuture<SwapQuote> getSwapQuoteAsync(String poolId, String currencyIn, double amountIn) {
        return CompletableFuture.supplyAsync(() -> {
            if (poolId == null) return null;
            ammLock.lock();
            try {
                return computeQuote(ammPools.get(poolId), currencyIn, amountIn);
            } finally {
                ammLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<SwapResult> executeSwapAsync(String poolId, OfflinePlayer player, String currencyIn, double amountIn, double minAmountOut) {
        return CompletableFuture.supplyAsync(() -> {
            if (poolId == null || player == null || currencyIn == null
                    || Double.isNaN(amountIn) || Double.isInfinite(amountIn) || amountIn <= 0) {
                return new SwapResult(false, "Invalid swap parameters.", 0.0);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new SwapResult(false, "Economy provider unavailable.", 0.0);
            }

            ammLock.lock();
            try {
                LiquidityPool pool = ammPools.get(poolId);
                if (pool == null) {
                    return new SwapResult(false, "Liquidity pool not found.", 0.0);
                }
                SwapQuote quote = computeQuote(pool, currencyIn, amountIn);
                if (quote == null || quote.amountOut <= 0) {
                    return new SwapResult(false, "Invalid swap currency or insufficient pool liquidity.", 0.0);
                }
                if (quote.amountOut < minAmountOut) {
                    return new SwapResult(false, "Slippage tolerance exceeded (expected >= " + minAmountOut + ", got " + quote.amountOut + ").", 0.0);
                }

                EconomyResponse wRes = withdraw(econ, player, quote.currencyIn, amountIn);
                if (wRes == null || !wRes.transactionSuccess()) {
                    return new SwapResult(false, "Insufficient " + quote.currencyIn + " balance.", 0.0);
                }

                EconomyResponse dRes = deposit(econ, player, quote.currencyOut, quote.amountOut);
                if (dRes == null || !dRes.transactionSuccess()) {
                    deposit(econ, player, quote.currencyIn, amountIn); // Rollback
                    return new SwapResult(false, "Failed to credit swapped currency.", 0.0);
                }

                boolean isBaseIn = quote.currencyIn.equalsIgnoreCase(pool.baseCurrency);
                double newBase = isBaseIn ? (pool.baseReserve + amountIn) : (pool.baseReserve - quote.amountOut);
                double newTarget = isBaseIn ? (pool.targetReserve - quote.amountOut) : (pool.targetReserve + amountIn);

                LiquidityPool updatedPool = new LiquidityPool(pool.poolId, pool.baseCurrency, pool.targetCurrency, newBase, newTarget, pool.feePercentage);
                ammPools.put(poolId, updatedPool);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveAmmPool(updatedPool);

                return new SwapResult(true, "Swap executed successfully.", quote.amountOut);
            } finally {
                ammLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Boolean> addLiquidityAsync(String poolId, OfflinePlayer provider, double baseAmount, double targetAmount) {
        return CompletableFuture.supplyAsync(() -> {
            if (poolId == null || provider == null
                    || Double.isNaN(baseAmount) || Double.isInfinite(baseAmount) || baseAmount <= 0
                    || Double.isNaN(targetAmount) || Double.isInfinite(targetAmount) || targetAmount <= 0) {
                return false;
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) return false;

            ammLock.lock();
            try {
                LiquidityPool pool = ammPools.get(poolId);
                if (pool == null) return false;

                EconomyResponse wBase = withdraw(econ, provider, pool.baseCurrency, baseAmount);
                if (wBase == null || !wBase.transactionSuccess()) return false;

                EconomyResponse wTarget = withdraw(econ, provider, pool.targetCurrency, targetAmount);
                if (wTarget == null || !wTarget.transactionSuccess()) {
                    deposit(econ, provider, pool.baseCurrency, baseAmount); // Rollback
                    return false;
                }

                LiquidityPool updated = new LiquidityPool(
                        pool.poolId, pool.baseCurrency, pool.targetCurrency,
                        pool.baseReserve + baseAmount, pool.targetReserve + targetAmount, pool.feePercentage
                );
                ammPools.put(poolId, updated);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveAmmPool(updated);
                return true;
            } finally {
                ammLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<List<LiquidityPool>> getAllPoolsAsync() {
        return CompletableFuture.completedFuture(new ArrayList<>(ammPools.values()));
    }

    // =========================================================================
    // 4. VaultSmartContractAPI (Escrow-Backed Conditional Contracts)
    // =========================================================================

    private CompletableFuture<ContractResult> createContractInternal(
            OfflinePlayer creator, UUID targetUuid, ContractType type, double rewardAmount, String currency, long durationSeconds) {
        return CompletableFuture.supplyAsync(() -> {
            if (creator == null || Double.isNaN(rewardAmount) || Double.isInfinite(rewardAmount) || rewardAmount <= 0 || durationSeconds <= 0) {
                return new ContractResult(false, "Invalid contract parameters.", null);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new ContractResult(false, "Economy provider unavailable.", null);
            }
            String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase();

            // Lock reward funds in escrow immediately
            EconomyResponse wRes = withdraw(econ, creator, curr, rewardAmount);
            if (wRes == null || !wRes.transactionSuccess()) {
                return new ContractResult(false, "Insufficient funds to lock contract reward.", null);
            }

            String id = "sc_" + UUID.randomUUID().toString().substring(0, 8);
            long expiresAt = System.currentTimeMillis() + (durationSeconds * 1000L);
            SmartContract contract = new SmartContract(
                    id, creator.getUniqueId(), targetUuid, type, rewardAmount, curr, expiresAt, ContractStatus.ACTIVE
            );

            contractLock.lock();
            try {
                smartContracts.put(id, contract);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveSmartContract(contract);
            } finally {
                contractLock.unlock();
            }
            return new ContractResult(true, type.name() + " contract created and funds locked.", id);
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<ContractResult> createBountyContractAsync(OfflinePlayer creator, OfflinePlayer targetPlayer, double rewardAmount, String currency, long durationSeconds) {
        if (targetPlayer == null) {
            return CompletableFuture.completedFuture(new ContractResult(false, "Target player cannot be null.", null));
        }
        return createContractInternal(creator, targetPlayer.getUniqueId(), ContractType.BOUNTY, rewardAmount, currency, durationSeconds);
    }

    @Override
    public CompletableFuture<ContractResult> createQuestContractAsync(OfflinePlayer creator, String questId, double rewardAmount, String currency, long durationSeconds) {
        UUID questUuid = questId != null ? UUID.nameUUIDFromBytes(("quest:" + questId).getBytes(java.nio.charset.StandardCharsets.UTF_8)) : null;
        return createContractInternal(creator, questUuid, ContractType.QUEST, rewardAmount, currency, durationSeconds);
    }

    @Override
    public CompletableFuture<ContractResult> claimContractAsync(String contractId, OfflinePlayer claimant) {
        return CompletableFuture.supplyAsync(() -> {
            if (contractId == null || claimant == null) {
                return new ContractResult(false, "Invalid contract claim parameters.", contractId);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new ContractResult(false, "Economy provider unavailable.", contractId);
            }
            contractLock.lock();
            try {
                SmartContract c = smartContracts.get(contractId);
                if (c == null || c.status != ContractStatus.ACTIVE) {
                    return new ContractResult(false, "Contract not found or no longer active.", contractId);
                }
                if (c.expiresAt > 0 && System.currentTimeMillis() >= c.expiresAt) {
                    expireSmartContractLocked(c);
                    return new ContractResult(false, "Contract has expired.", contractId);
                }

                EconomyResponse depRes = deposit(econ, claimant, c.currency, c.lockedAmount);
                if (depRes == null || !depRes.transactionSuccess()) {
                    return new ContractResult(false, "Failed to transfer contract reward.", contractId);
                }

                SmartContract fulfilled = new SmartContract(
                        c.contractId, c.creatorUuid, c.targetUuid, c.type, c.lockedAmount, c.currency, c.expiresAt, ContractStatus.FULFILLED
                );
                smartContracts.remove(contractId);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveSmartContract(fulfilled);
                return new ContractResult(true, "Contract fulfilled and reward paid.", contractId);
            } finally {
                contractLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<ContractResult> cancelContractAsync(String contractId, OfflinePlayer creator) {
        return CompletableFuture.supplyAsync(() -> {
            if (contractId == null || creator == null) {
                return new ContractResult(false, "Invalid cancellation parameters.", contractId);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new ContractResult(false, "Economy provider unavailable.", contractId);
            }
            contractLock.lock();
            try {
                SmartContract c = smartContracts.get(contractId);
                if (c == null || c.status != ContractStatus.ACTIVE) {
                    return new ContractResult(false, "Contract not found or no longer active.", contractId);
                }
                if (!c.creatorUuid.equals(creator.getUniqueId())) {
                    return new ContractResult(false, "Only the contract creator can cancel it.", contractId);
                }

                EconomyResponse refundRes = deposit(econ, creator, c.currency, c.lockedAmount);
                if (refundRes == null || !refundRes.transactionSuccess()) {
                    return new ContractResult(false, "Failed to refund locked funds.", contractId);
                }

                SmartContract cancelled = new SmartContract(
                        c.contractId, c.creatorUuid, c.targetUuid, c.type, c.lockedAmount, c.currency, c.expiresAt, ContractStatus.CANCELLED
                );
                smartContracts.remove(contractId);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveSmartContract(cancelled);
                return new ContractResult(true, "Contract cancelled and funds refunded.", contractId);
            } finally {
                contractLock.unlock();
            }
        }, asyncExecutor);
    }

    private void expireSmartContract(String contractId) {
        contractLock.lock();
        try {
            SmartContract c = smartContracts.get(contractId);
            if (c != null && c.status == ContractStatus.ACTIVE) {
                expireSmartContractLocked(c);
            }
        } finally {
            contractLock.unlock();
        }
    }

    private void expireSmartContractLocked(SmartContract c) {
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ != null) {
            deposit(econ, Bukkit.getOfflinePlayer(c.creatorUuid), c.currency, c.lockedAmount);
        }
        SmartContract expired = new SmartContract(
                c.contractId, c.creatorUuid, c.targetUuid, c.type, c.lockedAmount, c.currency, c.expiresAt, ContractStatus.EXPIRED
        );
        smartContracts.remove(c.contractId);
        EnterpriseBankingRepository repo = getRepo();
        if (repo != null) repo.saveSmartContract(expired);
    }

    @Override
    public CompletableFuture<List<SmartContract>> getActiveContractsAsync() {
        return CompletableFuture.supplyAsync(() -> {
            long now = System.currentTimeMillis();
            List<SmartContract> list = new ArrayList<>();
            for (SmartContract c : smartContracts.values()) {
                if (c.status == ContractStatus.ACTIVE && (c.expiresAt <= 0 || now < c.expiresAt)) {
                    list.add(c);
                }
            }
            return list;
        }, asyncExecutor);
    }

    // =========================================================================
    // 5. VaultStandingOrderAPI (Automated Recurring Payments)
    // =========================================================================

    @Override
    public CompletableFuture<OrderResult> createOrderAsync(OfflinePlayer payer, OfflinePlayer payee, double amount, String currency, long intervalSeconds) {
        return CompletableFuture.supplyAsync(() -> {
            if (payer == null || payee == null || payer.getUniqueId().equals(payee.getUniqueId())
                    || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0 || intervalSeconds <= 0) {
                return new OrderResult(false, "Invalid standing order parameters.", null);
            }
            String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase();
            String id = "so_" + UUID.randomUUID().toString().substring(0, 8);
            long nextPayment = System.currentTimeMillis() + (intervalSeconds * 1000L);
            StandingOrder order = new StandingOrder(
                    id, payer.getUniqueId(), payee.getUniqueId(), amount, curr, intervalSeconds, nextPayment, OrderStatus.ACTIVE, 0
            );
            standingOrderLock.lock();
            try {
                standingOrders.put(id, order);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveStandingOrder(order);
            } finally {
                standingOrderLock.unlock();
            }
            return new OrderResult(true, "Standing order created.", id);
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<OrderResult> cancelOrderAsync(String orderId, OfflinePlayer requester) {
        return CompletableFuture.supplyAsync(() -> {
            if (orderId == null || requester == null) {
                return new OrderResult(false, "Invalid arguments.", orderId);
            }
            standingOrderLock.lock();
            try {
                StandingOrder order = standingOrders.get(orderId);
                if (order == null) {
                    return new OrderResult(false, "Standing order not found.", orderId);
                }
                if (!order.payerUuid.equals(requester.getUniqueId()) && !order.payeeUuid.equals(requester.getUniqueId())) {
                    return new OrderResult(false, "Not authorized to cancel this standing order.", orderId);
                }
                StandingOrder cancelled = new StandingOrder(
                        order.orderId, order.payerUuid, order.payeeUuid, order.amount, order.currency,
                        order.intervalSeconds, order.nextPaymentTime, OrderStatus.CANCELLED, order.consecutiveFailures
                );
                standingOrders.remove(orderId);
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveStandingOrder(cancelled);
                return new OrderResult(true, "Standing order cancelled.", orderId);
            } finally {
                standingOrderLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<OrderResult> processOrderAsync(String orderId) {
        return CompletableFuture.supplyAsync(() -> processOrderInternal(orderId), asyncExecutor);
    }

    private OrderResult processOrderInternal(String orderId) {
        if (orderId == null) return new OrderResult(false, "Invalid order ID.", null);
        OptimizedEconomy econ = getPrimaryEcon();
        if (econ == null) return new OrderResult(false, "Economy provider unavailable.", orderId);

        standingOrderLock.lock();
        try {
            StandingOrder order = standingOrders.get(orderId);
            if (order == null || order.status != OrderStatus.ACTIVE) {
                return new OrderResult(false, "Standing order not found or inactive.", orderId);
            }

            OfflinePlayer payer = Bukkit.getOfflinePlayer(order.payerUuid);
            OfflinePlayer payee = Bukkit.getOfflinePlayer(order.payeeUuid);
            long nextPayment = System.currentTimeMillis() + (order.intervalSeconds * 1000L);

            EconomyResponse wRes = withdraw(econ, payer, order.currency, order.amount);
            if (wRes == null || !wRes.transactionSuccess()) {
                int failures = order.consecutiveFailures + 1;
                OrderStatus newStatus = failures >= 3 ? OrderStatus.FAILED_INSUFFICIENT_FUNDS : OrderStatus.ACTIVE;
                StandingOrder updated = new StandingOrder(
                        order.orderId, order.payerUuid, order.payeeUuid, order.amount, order.currency,
                        order.intervalSeconds, nextPayment, newStatus, failures
                );
                if (newStatus == OrderStatus.FAILED_INSUFFICIENT_FUNDS) {
                    standingOrders.remove(orderId);
                } else {
                    standingOrders.put(orderId, updated);
                }
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveStandingOrder(updated);
                return new OrderResult(false, "Payer has insufficient funds (failure " + failures + "/3).", orderId);
            }

            EconomyResponse dRes = deposit(econ, payee, order.currency, order.amount);
            if (dRes == null || !dRes.transactionSuccess()) {
                deposit(econ, payer, order.currency, order.amount); // Rollback
                return new OrderResult(false, "Failed to deposit standing order to payee.", orderId);
            }

            StandingOrder updated = new StandingOrder(
                    order.orderId, order.payerUuid, order.payeeUuid, order.amount, order.currency,
                    order.intervalSeconds, nextPayment, OrderStatus.ACTIVE, 0
            );
            standingOrders.put(orderId, updated);
            EnterpriseBankingRepository repo = getRepo();
            if (repo != null) repo.saveStandingOrder(updated);
            return new OrderResult(true, "Standing order processed successfully.", orderId);
        } finally {
            standingOrderLock.unlock();
        }
    }

    @Override
    public CompletableFuture<List<StandingOrder>> getPlayerOrdersAsync(OfflinePlayer player) {
        return CompletableFuture.supplyAsync(() -> {
            if (player == null) return Collections.emptyList();
            UUID uuid = player.getUniqueId();
            List<StandingOrder> result = new ArrayList<>();
            for (StandingOrder order : standingOrders.values()) {
                if (order.payerUuid.equals(uuid) || order.payeeUuid.equals(uuid)) {
                    result.add(order);
                }
            }
            return result;
        }, asyncExecutor);
    }

    // =========================================================================
    // 6. VaultCashbackLoyaltyAPI (Persisted Tiers, Cashback & Points Redemption)
    // =========================================================================

    private double[] getOrLoadLoyaltyLocked(UUID uuid) {
        return loyaltyCache.computeIfAbsent(uuid, id -> {
            EnterpriseBankingRepository repo = getRepo();
            return repo != null ? repo.loadLoyaltyData(id) : new double[]{0.0, 0.0};
        });
    }

    private static LoyaltyProfile buildLoyaltyProfile(UUID uuid, double totalSpent, double points) {
        String tier;
        double cashbackPct;
        if (totalSpent >= 1_000_000.0) {
            tier = "Diamond";
            cashbackPct = 0.10;
        } else if (totalSpent >= 250_000.0) {
            tier = "Platinum";
            cashbackPct = 0.075;
        } else if (totalSpent >= 50_000.0) {
            tier = "Gold";
            cashbackPct = 0.05;
        } else if (totalSpent >= 10_000.0) {
            tier = "Silver";
            cashbackPct = 0.025;
        } else {
            tier = "Bronze";
            cashbackPct = 0.01;
        }
        return new LoyaltyProfile(uuid, totalSpent, tier, cashbackPct, points);
    }

    @Override
    public CompletableFuture<CashbackResult> processPurchaseCashbackAsync(OfflinePlayer player, double purchaseAmount, String purchaseCurrency, String cashbackCurrency) {
        return CompletableFuture.supplyAsync(() -> {
            if (player == null || Double.isNaN(purchaseAmount) || Double.isInfinite(purchaseAmount) || purchaseAmount <= 0) {
                return new CashbackResult(false, 0.0, 0.0);
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) {
                return new CashbackResult(false, 0.0, 0.0);
            }

            UUID uuid = player.getUniqueId();
            String cbCurr = (cashbackCurrency == null || cashbackCurrency.isEmpty())
                    ? ((purchaseCurrency == null || purchaseCurrency.isEmpty()) ? "default" : purchaseCurrency.toLowerCase())
                    : cashbackCurrency.toLowerCase();

            loyaltyLock.lock();
            try {
                double[] data = getOrLoadLoyaltyLocked(uuid);
                LoyaltyProfile profile = buildLoyaltyProfile(uuid, data[0], data[1]);
                double cashback = purchaseAmount * profile.cashbackPercentage;
                double pointsEarned = purchaseAmount * 0.1; // 1 loyalty point per 10 currency units spent

                if (cashback > 0) {
                    EconomyResponse dRes = deposit(econ, player, cbCurr, cashback);
                    if (dRes == null || !dRes.transactionSuccess()) {
                        return new CashbackResult(false, 0.0, 0.0);
                    }
                }

                data[0] += purchaseAmount;
                data[1] += pointsEarned;
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveLoyaltyData(uuid, data[0], data[1]);

                return new CashbackResult(true, cashback, pointsEarned);
            } finally {
                loyaltyLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<LoyaltyProfile> getLoyaltyProfileAsync(OfflinePlayer player) {
        return CompletableFuture.supplyAsync(() -> {
            if (player == null) {
                return new LoyaltyProfile(new UUID(0L, 0L), 0.0, "Bronze", 0.01, 0.0);
            }
            loyaltyLock.lock();
            try {
                double[] data = getOrLoadLoyaltyLocked(player.getUniqueId());
                return buildLoyaltyProfile(player.getUniqueId(), data[0], data[1]);
            } finally {
                loyaltyLock.unlock();
            }
        }, asyncExecutor);
    }

    @Override
    public CompletableFuture<Boolean> redeemLoyaltyPointsAsync(OfflinePlayer player, double pointsAmount, String rewardCurrency, double exchangeRate) {
        return CompletableFuture.supplyAsync(() -> {
            if (player == null || Double.isNaN(pointsAmount) || Double.isInfinite(pointsAmount) || pointsAmount <= 0
                    || Double.isNaN(exchangeRate) || Double.isInfinite(exchangeRate) || exchangeRate <= 0) {
                return false;
            }
            OptimizedEconomy econ = getPrimaryEcon();
            if (econ == null) return false;

            UUID uuid = player.getUniqueId();
            String curr = (rewardCurrency == null || rewardCurrency.isEmpty()) ? "default" : rewardCurrency.toLowerCase();

            loyaltyLock.lock();
            try {
                double[] data = getOrLoadLoyaltyLocked(uuid);
                if (data[1] < pointsAmount) {
                    return false;
                }
                double reward = pointsAmount * exchangeRate;
                EconomyResponse dRes = deposit(econ, player, curr, reward);
                if (dRes == null || !dRes.transactionSuccess()) {
                    return false;
                }
                data[1] -= pointsAmount;
                EnterpriseBankingRepository repo = getRepo();
                if (repo != null) repo.saveLoyaltyData(uuid, data[0], data[1]);
                return true;
            } finally {
                loyaltyLock.unlock();
            }
        }, asyncExecutor);
    }
}
