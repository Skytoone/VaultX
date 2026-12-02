package net.milkbowl.vault.persistence.writer;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.redis.LocalFailoverManager.AuditRecord;
import net.milkbowl.vault.redis.LocalFailoverManager.PendingSyncRecord;
import net.milkbowl.vault.redis.LocalFailoverManager.PlayerTransactionRecord;

public class AsyncBatchWriter {

    private final DatabaseConnectionManager dbManager;
    private final Plugin plugin;

    private final BlockingQueue<PlayerTransactionRecord> transactionQueue;
    private final BlockingQueue<AuditRecord> auditQueue;
    private final BlockingQueue<PendingSyncRecord> syncQueue;

    private Thread batchWriterThread;
    private volatile boolean running = true;

    private final AtomicLong totalBatchWriteTimeMs = new AtomicLong(0);
    private final AtomicLong batchWriteCount = new AtomicLong(0);

    private static final int MAX_RETRIES = 3;
    private static final int MAX_BATCH_SIZE = 500;
    private final java.util.concurrent.locks.ReentrantLock flushLock = new java.util.concurrent.locks.ReentrantLock();
    private final AtomicInteger txRetryCount = new AtomicInteger(0);
    private final AtomicInteger auditRetryCount = new AtomicInteger(0);
    private final AtomicInteger syncRetryCount = new AtomicInteger(0);

    public AsyncBatchWriter(DatabaseConnectionManager dbManager, Plugin plugin) {
        this.dbManager = dbManager;
        this.plugin = plugin;
        int maxQueueCapacity = plugin.getConfig().getInt("advanced.batch-queue-limit", 50000);
        this.transactionQueue = new LinkedBlockingQueue<>(maxQueueCapacity);
        this.auditQueue = new LinkedBlockingQueue<>(maxQueueCapacity);
        this.syncQueue = new LinkedBlockingQueue<>(maxQueueCapacity);
        startBatchWriter();
    }

    public void queueBalanceSync(UUID uuid, String currency, double balance) {
        if (!syncQueue.offer(new PendingSyncRecord(
                uuid.toString(),
                currency == null ? "default" : currency,
                balance,
                System.currentTimeMillis()
        ))) {
            plugin.getLogger().warning("[Vault Failover] Sync batch queue is full; dropping pending sync record for " + uuid);
        }
    }

    public void saveSecurityAudit(UUID uuid, String name, double amount, String action, String details) {
        if (!auditQueue.offer(new AuditRecord(
                System.currentTimeMillis(),
                uuid != null ? uuid.toString() : null,
                name,
                amount,
                action,
                details
        ))) {
            plugin.getLogger().warning("[Vault Failover] Audit batch queue is full; dropping security audit record.");
        }
    }

    public void savePlayerTransaction(PlayerTransactionRecord record) {
        if (!transactionQueue.offer(record)) {
            plugin.getLogger().warning("[Vault Failover] Transaction batch queue is full; dropping player transaction record.");
        }
    }

    public double getAverageBatchWriteLatencyMs() {
        long count = batchWriteCount.get();
        if (count == 0) return 0.0;
        return (double) totalBatchWriteTimeMs.get() / count;
    }

    private void startBatchWriter() {
        this.running = true;
        this.batchWriterThread = new Thread(this::runBatchWriteLoop, "VaultX-BatchWriter");
        this.batchWriterThread.setDaemon(true);
        this.batchWriterThread.start();
    }

    private void runBatchWriteLoop() {
        while (running || !transactionQueue.isEmpty() || !auditQueue.isEmpty() || !syncQueue.isEmpty()) {
            PlayerTransactionRecord firstTx = null;
            try {
                if (running && transactionQueue.isEmpty() && auditQueue.isEmpty() && syncQueue.isEmpty()) {
                    firstTx = transactionQueue.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException e) {
                running = false;
            }
            try {
                boolean hadFailure = flushBatchQueues(firstTx);
                if (hadFailure && running) {
                    try {
                        Thread.sleep(250L);
                    } catch (InterruptedException ie) {
                        running = false;
                    }
                }
            } catch (Exception e) {
                plugin.getLogger().severe("[Vault Failover] Error in batch writer loop: " + e.getMessage());
            }
            if (!running && transactionQueue.isEmpty() && auditQueue.isEmpty() && syncQueue.isEmpty()) {
                break;
            }
        }
    }

    private boolean flushBatchQueues(PlayerTransactionRecord firstTx) {
        boolean hadFailure = false;
        flushLock.lock();
        try {
            if (firstTx != null || !transactionQueue.isEmpty()) {
                List<PlayerTransactionRecord> txList = new ArrayList<>(Math.min(MAX_BATCH_SIZE, transactionQueue.size() + 1));
                if (firstTx != null) {
                    txList.add(firstTx);
                    transactionQueue.drainTo(txList, MAX_BATCH_SIZE - 1);
                } else {
                    transactionQueue.drainTo(txList, MAX_BATCH_SIZE);
                }
                if (!txList.isEmpty()) {
                    long start = System.currentTimeMillis();
                    String query = "INSERT INTO player_transactions (timestamp, uuid, type, currency, amount, other_party, category) VALUES (?, ?, ?, ?, ?, ?, ?)";
                    boolean success = dbManager.executeDatabaseOperationChecked(conn -> {
                        boolean autoCommit = conn.getAutoCommit();
                        conn.setAutoCommit(false);
                        try (PreparedStatement pstmt = conn.prepareStatement(query)) {
                            for (PlayerTransactionRecord r : txList) {
                                pstmt.setLong(1, r.timestamp);
                                pstmt.setString(2, r.uuid);
                                pstmt.setString(3, r.type);
                                pstmt.setString(4, r.currency);
                                pstmt.setDouble(5, r.amount);
                                pstmt.setString(6, r.otherParty);
                                pstmt.setString(7, r.category);
                                pstmt.addBatch();
                            }
                            pstmt.executeBatch();
                            conn.commit();
                        } catch (Exception e) {
                            conn.rollback();
                            throw e;
                        } finally {
                            conn.setAutoCommit(autoCommit);
                        }
                    }, "Failed batch insert for player transactions");
                    if (success) {
                        txRetryCount.set(0);
                        batchWriteCount.incrementAndGet();
                        totalBatchWriteTimeMs.addAndGet(System.currentTimeMillis() - start);
                    } else {
                        hadFailure = true;
                        int retries = txRetryCount.incrementAndGet();
                        if (retries < MAX_RETRIES) {
                            plugin.getLogger().warning("[Vault Failover] Retrying player transactions batch insert (" + retries + "/" + MAX_RETRIES + ")");
                            for (PlayerTransactionRecord r : txList) {
                                if (!transactionQueue.offer(r)) break;
                            }
                        } else {
                            plugin.getLogger().severe("[Vault Failover] Dropping " + txList.size() + " player transaction records after " + MAX_RETRIES + " failed batch insert attempts");
                            txRetryCount.set(0);
                        }
                    }
                }
            }

            if (!auditQueue.isEmpty()) {
                List<AuditRecord> auditList = new ArrayList<>(Math.min(MAX_BATCH_SIZE, auditQueue.size()));
                auditQueue.drainTo(auditList, MAX_BATCH_SIZE);
                if (!auditList.isEmpty()) {
                    long start = System.currentTimeMillis();
                    String query = "INSERT INTO security_audits (timestamp, uuid, name, amount, action, details) VALUES (?, ?, ?, ?, ?, ?)";
                    boolean success = dbManager.executeDatabaseOperationChecked(conn -> {
                        boolean autoCommit = conn.getAutoCommit();
                        conn.setAutoCommit(false);
                        try (PreparedStatement pstmt = conn.prepareStatement(query)) {
                            for (AuditRecord r : auditList) {
                                pstmt.setLong(1, r.timestamp);
                                pstmt.setString(2, r.uuid);
                                pstmt.setString(3, r.name);
                                pstmt.setDouble(4, r.amount);
                                pstmt.setString(5, r.action);
                                pstmt.setString(6, r.details);
                                pstmt.addBatch();
                            }
                            pstmt.executeBatch();
                            conn.commit();
                        } catch (Exception e) {
                            conn.rollback();
                            throw e;
                        } finally {
                            conn.setAutoCommit(autoCommit);
                        }
                    }, "Failed batch insert for security audits");
                    if (success) {
                        auditRetryCount.set(0);
                        batchWriteCount.incrementAndGet();
                        totalBatchWriteTimeMs.addAndGet(System.currentTimeMillis() - start);
                    } else {
                        hadFailure = true;
                        int retries = auditRetryCount.incrementAndGet();
                        if (retries < MAX_RETRIES) {
                            plugin.getLogger().warning("[Vault Failover] Retrying security audits batch insert (" + retries + "/" + MAX_RETRIES + ")");
                            for (AuditRecord r : auditList) {
                                if (!auditQueue.offer(r)) break;
                            }
                        } else {
                            plugin.getLogger().severe("[Vault Failover] Dropping " + auditList.size() + " security audit records after " + MAX_RETRIES + " failed batch insert attempts");
                            auditRetryCount.set(0);
                        }
                    }
                }
            }

            if (!syncQueue.isEmpty()) {
                List<PendingSyncRecord> syncList = new ArrayList<>(Math.min(MAX_BATCH_SIZE, syncQueue.size()));
                syncQueue.drainTo(syncList, MAX_BATCH_SIZE);
                if (!syncList.isEmpty()) {
                    long start = System.currentTimeMillis();
                    String query = "INSERT INTO pending_syncs (uuid, currency, balance, timestamp) VALUES (?, ?, ?, ?)";
                    boolean success = dbManager.executeDatabaseOperationChecked(conn -> {
                        boolean autoCommit = conn.getAutoCommit();
                        conn.setAutoCommit(false);
                        try (PreparedStatement pstmt = conn.prepareStatement(query)) {
                            for (PendingSyncRecord r : syncList) {
                                pstmt.setString(1, r.uuid);
                                pstmt.setString(2, r.currency);
                                pstmt.setDouble(3, r.balance);
                                pstmt.setLong(4, r.timestamp);
                                pstmt.addBatch();
                            }
                            pstmt.executeBatch();
                            conn.commit();
                        } catch (Exception e) {
                            conn.rollback();
                            throw e;
                        } finally {
                            conn.setAutoCommit(autoCommit);
                        }
                    }, "Failed batch insert for pending syncs");
                    if (success) {
                        syncRetryCount.set(0);
                        batchWriteCount.incrementAndGet();
                        totalBatchWriteTimeMs.addAndGet(System.currentTimeMillis() - start);
                    } else {
                        hadFailure = true;
                        int retries = syncRetryCount.incrementAndGet();
                        if (retries < MAX_RETRIES) {
                            plugin.getLogger().warning("[Vault Failover] Retrying pending syncs batch insert (" + retries + "/" + MAX_RETRIES + ")");
                            for (PendingSyncRecord r : syncList) {
                                if (!syncQueue.offer(r)) break;
                            }
                        } else {
                            plugin.getLogger().severe("[Vault Failover] Dropping " + syncList.size() + " pending sync records after " + MAX_RETRIES + " failed batch insert attempts");
                            syncRetryCount.set(0);
                        }
                    }
                }
            }
        } finally {
            flushLock.unlock();
        }
        return hadFailure;
    }

    public void close() {
        this.running = false;
        if (batchWriterThread != null) {
            try {
                batchWriterThread.interrupt();
                batchWriterThread.join(5000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        while (!transactionQueue.isEmpty() || !auditQueue.isEmpty() || !syncQueue.isEmpty()) {
            if (flushBatchQueues(null)) {
                break;
            }
        }
    }
}
