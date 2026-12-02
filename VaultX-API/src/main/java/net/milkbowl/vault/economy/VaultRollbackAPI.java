package net.milkbowl.vault.economy;

import org.bukkit.OfflinePlayer;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Anti-dupe rollback and money-flow tracing API for moderation, security auditing,
 * and automated exploit mitigation.
 */
public interface VaultRollbackAPI {

    /**
     * Represents a directed money transfer between two players.
     */
    record TransferEdge(
            long timestamp,
            UUID senderUuid,
            UUID receiverUuid,
            String currency,
            double amount,
            String source
    ) {}

    /**
     * Represents a player reached during a money-flow graph traversal.
     */
    record TraceNode(
            UUID playerUuid,
            int depth,
            double totalReceived,
            double totalSent,
            List<TransferEdge> incomingEdges
    ) {}

    /**
     * Result of tracing outgoing money flows from a suspect player.
     */
    record TraceResult(
            UUID originUuid,
            long sinceTimestamp,
            int maxDepth,
            List<TraceNode> taintedNodes,
            List<TransferEdge> edges,
            double totalTaintedVolume,
            int frozenCount
    ) {}

    /**
     * Planned or applied balance adjustment for a single player and currency.
     */
    record CurrencyAdjustment(
            UUID playerUuid,
            String currency,
            double currentBalance,
            double delta,
            double projectedBalance,
            int transactionCount
    ) {}

    /**
     * Result of a rollback preview (dry-run) or execution.
     */
    record RollbackResult(
            UUID originUuid,
            long sinceTimestamp,
            boolean dryRun,
            boolean includeChain,
            List<CurrencyAdjustment> adjustments,
            int totalTransactionsReverted,
            int playersAffected,
            String summary
    ) {}

    /**
     * Traces outgoing money transfers from a player over the given lookback duration using BFS.
     *
     * @param originUuid    Starting suspect player UUID
     * @param durationMs    Lookback window in milliseconds
     * @param maxDepth      Maximum transfer hops to follow (e.g., 1..10)
     * @param freezeTainted If true, freezes all discovered downstream recipients via TransactionFirewall
     * @return Future containing the trace graph result
     */
    CompletableFuture<TraceResult> traceMoneyFlowAsync(UUID originUuid, long durationMs, int maxDepth, boolean freezeTainted);

    default CompletableFuture<TraceResult> traceMoneyFlowAsync(OfflinePlayer player, long durationMs, int maxDepth, boolean freezeTainted) {
        if (player == null) {
            return CompletableFuture.completedFuture(null);
        }
        return traceMoneyFlowAsync(player.getUniqueId(), durationMs, maxDepth, freezeTainted);
    }

    /**
     * Rolls back a player's economy transactions over the given lookback duration.
     *
     * @param originUuid     Target player UUID
     * @param durationMs     Lookback window in milliseconds
     * @param currencyFilter Optional currency filter (null or "all" for all currencies)
     * @param dryRun         If true, computes projected adjustments without modifying any balances
     * @param includeChain   If true, also claws back outgoing transfers sent to downstream recipients in the window
     * @param actorName      Name of the admin/system initiating the rollback (for audit logging)
     * @return Future containing the rollback result
     */
    CompletableFuture<RollbackResult> rollbackPlayerAsync(
            UUID originUuid,
            long durationMs,
            String currencyFilter,
            boolean dryRun,
            boolean includeChain,
            String actorName
    );

    default CompletableFuture<RollbackResult> rollbackPlayerAsync(
            OfflinePlayer player,
            long durationMs,
            String currencyFilter,
            boolean dryRun,
            boolean includeChain,
            String actorName
    ) {
        if (player == null) {
            return CompletableFuture.completedFuture(null);
        }
        return rollbackPlayerAsync(player.getUniqueId(), durationMs, currencyFilter, dryRun, includeChain, actorName);
    }
}
