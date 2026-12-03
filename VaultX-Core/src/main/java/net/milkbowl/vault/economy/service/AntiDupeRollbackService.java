package net.milkbowl.vault.economy.service;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultRollbackAPI;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.model.PlayerTransactionRecord;
import net.milkbowl.vault.security.TransactionFirewall;
import net.milkbowl.vault.util.MoneyMath;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Implements anti-dupe transaction rollbacks and multi-hop BFS money-flow tracing.
 */
public class AntiDupeRollbackService implements VaultRollbackAPI {

    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)([smhdw])", Pattern.CASE_INSENSITIVE);
    private static final int DEFAULT_CHAIN_TRACE_DEPTH = 5;
    private static final int MAX_TRACE_NODES = 500;

    private final Supplier<LocalFailoverManager> failoverSupplier;
    private final Supplier<Economy> economySupplier;
    private final Supplier<TransactionFirewall> firewallSupplier;
    private final Function<UUID, OfflinePlayer> offlinePlayerResolver;
    private final ExecutorService asyncExecutor;

    public AntiDupeRollbackService(ExecutorService asyncExecutor) {
        this(
                Vault::getFailoverManager,
                Vault::getPrimaryEconomy,
                Vault::getFirewall,
                Bukkit::getOfflinePlayer,
                asyncExecutor
        );
    }

    public AntiDupeRollbackService(
            Supplier<LocalFailoverManager> failoverSupplier,
            Supplier<Economy> economySupplier,
            Supplier<TransactionFirewall> firewallSupplier,
            Function<UUID, OfflinePlayer> offlinePlayerResolver,
            ExecutorService asyncExecutor) {
        this.failoverSupplier = failoverSupplier;
        this.economySupplier = economySupplier;
        this.firewallSupplier = firewallSupplier;
        this.offlinePlayerResolver = offlinePlayerResolver;
        this.asyncExecutor = asyncExecutor;
    }

    /**
     * Parses human-readable duration strings such as "30s", "15m", "2h", "1d", "1h30m", "2w".
     *
     * @param input Duration string
     * @return Duration in milliseconds, or -1 if invalid
     */
    public static long parseDurationMillis(String input) {
        if (input == null || input.trim().isEmpty()) {
            return -1L;
        }
        String trimmed = input.trim();
        Matcher matcher = DURATION_PART.matcher(trimmed);
        long totalMs = 0L;
        int matchedLength = 0;
        while (matcher.find()) {
            if (matcher.start() != matchedLength) {
                return -1L;
            }
            matchedLength = matcher.end();
            long value;
            try {
                value = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException e) {
                return -1L;
            }
            if (value <= 0) {
                return -1L;
            }
            char unit = Character.toLowerCase(matcher.group(2).charAt(0));
            long multiplier = switch (unit) {
                case 's' -> 1_000L;
                case 'm' -> 60_000L;
                case 'h' -> 3_600_000L;
                case 'd' -> 86_400_000L;
                case 'w' -> 604_800_000L;
                default -> -1L;
            };
            if (multiplier < 0) return -1L;
            totalMs += value * multiplier;
        }
        if (matchedLength != trimmed.length() || totalMs <= 0L) {
            return -1L;
        }
        return totalMs;
    }

    @Override
    public CompletableFuture<TraceResult> traceMoneyFlowAsync(UUID originUuid, long durationMs, int maxDepth, boolean freezeTainted) {
        return CompletableFuture.supplyAsync(() -> traceMoneyFlowSync(originUuid, durationMs, maxDepth, freezeTainted), asyncExecutor);
    }

    private TraceResult traceMoneyFlowSync(UUID originUuid, long durationMs, int maxDepth, boolean freezeTainted) {
        int clampedDepth = Math.max(1, Math.min(10, maxDepth));
        long since = System.currentTimeMillis() - Math.max(1_000L, durationMs);
        LocalFailoverManager fm = failoverSupplier.get();
        if (originUuid == null || fm == null) {
            return new TraceResult(originUuid, since, clampedDepth, Collections.emptyList(), Collections.emptyList(), 0.0, 0);
        }

        Map<UUID, Integer> depthMap = new LinkedHashMap<>();
        Map<UUID, Double> receivedMap = new HashMap<>();
        Map<UUID, Double> sentMap = new HashMap<>();
        Map<UUID, List<TransferEdge>> incomingMap = new HashMap<>();
        List<TransferEdge> allEdges = new ArrayList<>();

        depthMap.put(originUuid, 0);
        Set<UUID> currentFrontier = new LinkedHashSet<>();
        currentFrontier.add(originUuid);

        for (int depth = 1; depth <= clampedDepth && !currentFrontier.isEmpty() && depthMap.size() < MAX_TRACE_NODES; depth++) {
            List<TransferEdge> hopEdges = fm.getOutgoingTransfersBatchSince(currentFrontier, since);
            if (hopEdges == null || hopEdges.isEmpty()) {
                break;
            }
            Set<UUID> nextFrontier = new LinkedHashSet<>();
            for (TransferEdge edge : hopEdges) {
                if (edge.senderUuid() == null || edge.receiverUuid() == null || edge.amount() <= 0) {
                    continue;
                }
                allEdges.add(edge);
                sentMap.merge(edge.senderUuid(), edge.amount(), Double::sum);
                receivedMap.merge(edge.receiverUuid(), edge.amount(), Double::sum);
                incomingMap.computeIfAbsent(edge.receiverUuid(), k -> new ArrayList<>()).add(edge);

                if (!depthMap.containsKey(edge.receiverUuid()) && depthMap.size() < MAX_TRACE_NODES) {
                    depthMap.put(edge.receiverUuid(), depth);
                    nextFrontier.add(edge.receiverUuid());
                }
            }
            currentFrontier = nextFrontier;
        }

        List<TraceNode> taintedNodes = new ArrayList<>();
        double totalTaintedVolume = 0.0;
        for (Map.Entry<UUID, Integer> entry : depthMap.entrySet()) {
            UUID uuid = entry.getKey();
            int depth = entry.getValue();
            if (depth == 0) continue; // Exclude origin from downstream tainted list
            double received = receivedMap.getOrDefault(uuid, 0.0);
            double sent = sentMap.getOrDefault(uuid, 0.0);
            List<TransferEdge> incoming = Collections.unmodifiableList(
                    incomingMap.getOrDefault(uuid, Collections.emptyList())
            );
            taintedNodes.add(new TraceNode(uuid, depth, received, sent, incoming));
            totalTaintedVolume = MoneyMath.add(totalTaintedVolume, received);
        }

        int frozenCount = 0;
        if (freezeTainted && !taintedNodes.isEmpty()) {
            TransactionFirewall firewall = firewallSupplier.get();
            if (firewall != null) {
                String reason = "Tainted money-flow chain traced from " + originUuid;
                for (TraceNode node : taintedNodes) {
                    OfflinePlayer op = offlinePlayerResolver.apply(node.playerUuid());
                    if (op != null && !firewall.isFrozen(op)) {
                        firewall.freezePlayer(op, reason);
                        if (firewall.isFrozen(op)) {
                            frozenCount++;
                        }
                    }
                }
            }
        }

        return new TraceResult(
                originUuid,
                since,
                clampedDepth,
                Collections.unmodifiableList(taintedNodes),
                Collections.unmodifiableList(allEdges),
                totalTaintedVolume,
                frozenCount
        );
    }

    @Override
    public CompletableFuture<RollbackResult> rollbackPlayerAsync(
            UUID originUuid,
            long durationMs,
            String currencyFilter,
            boolean dryRun,
            boolean includeChain,
            String actorName) {
        return CompletableFuture.supplyAsync(() ->
                rollbackPlayerSync(originUuid, durationMs, currencyFilter, dryRun, includeChain, actorName), asyncExecutor);
    }

    private RollbackResult rollbackPlayerSync(
            UUID originUuid,
            long durationMs,
            String currencyFilter,
            boolean dryRun,
            boolean includeChain,
            String actorName) {
        long since = System.currentTimeMillis() - Math.max(1_000L, durationMs);
        LocalFailoverManager fm = failoverSupplier.get();
        Economy econ = economySupplier.get();
        if (originUuid == null || fm == null || econ == null) {
            return new RollbackResult(originUuid, since, dryRun, includeChain, Collections.emptyList(), 0, 0,
                    "Rollback unavailable: economy or database service is offline.");
        }

        String normalizedFilter = (currencyFilter == null || currencyFilter.isEmpty() || currencyFilter.equalsIgnoreCase("all"))
                ? null : currencyFilter.toLowerCase(Locale.ROOT);

        // Key: playerUuid -> (currency -> [delta, txCount])
        Map<UUID, Map<String, double[]>> planned = new LinkedHashMap<>();
        int totalTxs = 0;

        // 1. Recompute inverse delta from origin player's transaction log
        List<PlayerTransactionRecord> txs = fm.getPlayerTransactionsSince(originUuid, since, normalizedFilter);
        for (PlayerTransactionRecord tx : txs) {
            if (tx == null || tx.type == null || tx.amount <= 0) continue;
            String upperType = tx.type.toUpperCase(Locale.ROOT);
            // Skip informational or already-reverted entries
            if (upperType.startsWith("ROLLBACK") || upperType.equals("CLAIMED_CHECK")) {
                continue;
            }
            String curr = (tx.currency == null || tx.currency.isEmpty()) ? "default" : tx.currency.toLowerCase(Locale.ROOT);
            double delta = 0.0;
            if (upperType.startsWith("DEPOSIT")) {
                delta = -tx.amount;
            } else if (upperType.startsWith("WITHDRAW")) {
                delta = tx.amount;
            } else {
                continue;
            }
            double[] acc = planned
                    .computeIfAbsent(originUuid, k -> new LinkedHashMap<>())
                    .computeIfAbsent(curr, k -> new double[]{0.0, 0.0});
            acc[0] += delta;
            acc[1] += 1.0;
            totalTxs++;
        }

        // 2. If --chain is requested, trace downstream recipients and claw back received tainted funds
        if (includeChain) {
            TraceResult trace = traceMoneyFlowSync(originUuid, durationMs, DEFAULT_CHAIN_TRACE_DEPTH, false);
            for (TraceNode node : trace.taintedNodes()) {
                for (TransferEdge edge : node.incomingEdges()) {
                    String curr = (edge.currency() == null || edge.currency().isEmpty())
                            ? "default" : edge.currency().toLowerCase(Locale.ROOT);
                    if (normalizedFilter != null && !normalizedFilter.equals(curr)) {
                        continue;
                    }
                    double[] acc = planned
                            .computeIfAbsent(node.playerUuid(), k -> new LinkedHashMap<>())
                            .computeIfAbsent(curr, k -> new double[]{0.0, 0.0});
                    acc[0] -= edge.amount();
                    acc[1] += 1.0;
                    totalTxs++;
                }
            }
        }

        // 3. Build adjustments & apply if not dry-run
        List<CurrencyAdjustment> adjustments = new ArrayList<>();
        Set<UUID> affectedPlayers = new LinkedHashSet<>();
        String actor = (actorName == null || actorName.isEmpty()) ? "SYSTEM" : actorName;

        for (Map.Entry<UUID, Map<String, double[]>> playerEntry : planned.entrySet()) {
            UUID targetUuid = playerEntry.getKey();
            OfflinePlayer target = offlinePlayerResolver.apply(targetUuid);
            if (target == null) continue;

            for (Map.Entry<String, double[]> currEntry : playerEntry.getValue().entrySet()) {
                String curr = currEntry.getKey();
                double rawDelta = MoneyMath.round(currEntry.getValue()[0]);
                int txCount = (int) currEntry.getValue()[1];
                if (Math.abs(rawDelta) < 0.005) {
                    continue;
                }

                double currentBal = getBalance(econ, target, curr);
                double projectedBal = Math.max(0.0, MoneyMath.round(currentBal + rawDelta));
                double effectiveDelta = MoneyMath.round(projectedBal - currentBal);

                if (!dryRun && Math.abs(effectiveDelta) >= 0.005) {
                    EconomyResponse res;
                    if (effectiveDelta < 0) {
                        res = withdraw(econ, target, curr, -effectiveDelta);
                    } else {
                        res = deposit(econ, target, curr, effectiveDelta);
                    }
                    if (res != null && res.transactionSuccess()) {
                        projectedBal = res.balance;
                        fm.saveSecurityAudit(
                                targetUuid,
                                target.getName() != null ? target.getName() : targetUuid.toString(),
                                Math.abs(effectiveDelta),
                                "ROLLBACK",
                                "By " + actor + " | currency=" + curr + " | delta=" + effectiveDelta + " | txs=" + txCount
                                        + (includeChain && !targetUuid.equals(originUuid) ? " (chain from " + originUuid + ")" : "")
                        );
                    }
                }

                adjustments.add(new CurrencyAdjustment(targetUuid, curr, currentBal, effectiveDelta, projectedBal, txCount));
                affectedPlayers.add(targetUuid);
            }
        }

        String summary = dryRun
                ? String.format(Locale.US, "Dry-run: %d adjustment(s) across %d player(s) (%d transactions analyzed).",
                        adjustments.size(), affectedPlayers.size(), totalTxs)
                : String.format(Locale.US, "Applied %d rollback adjustment(s) across %d player(s) (%d transactions reverted).",
                        adjustments.size(), affectedPlayers.size(), totalTxs);

        try {
            if (org.bukkit.Bukkit.getServer() != null && org.bukkit.Bukkit.getPluginManager() != null) {
                org.bukkit.Bukkit.getPluginManager().callEvent(
                        new net.milkbowl.vault.economy.events.VaultRollbackEvent(
                                originUuid, dryRun, includeChain, totalTxs, affectedPlayers.size(), summary));
            }
        } catch (Throwable ignored) {
        }

        return new RollbackResult(
                originUuid,
                since,
                dryRun,
                includeChain,
                Collections.unmodifiableList(adjustments),
                totalTxs,
                affectedPlayers.size(),
                summary
        );
    }

    private static double getBalance(Economy econ, OfflinePlayer player, String currency) {
        if ("default".equalsIgnoreCase(currency) || !(econ instanceof MultiCurrencyEconomy mc)) {
            return econ.getBalance(player);
        }
        return mc.getCurrencyBalance(player, currency);
    }

    private static EconomyResponse withdraw(Economy econ, OfflinePlayer player, String currency, double amount) {
        if ("default".equalsIgnoreCase(currency) || !(econ instanceof MultiCurrencyEconomy mc)) {
            return econ.withdrawPlayer(player, amount);
        }
        return mc.withdrawCurrencyPlayer(player, currency, amount);
    }

    private static EconomyResponse deposit(Economy econ, OfflinePlayer player, String currency, double amount) {
        if ("default".equalsIgnoreCase(currency) || !(econ instanceof MultiCurrencyEconomy mc)) {
            return econ.depositPlayer(player, amount);
        }
        return mc.depositCurrencyPlayer(player, currency, amount);
    }
}
