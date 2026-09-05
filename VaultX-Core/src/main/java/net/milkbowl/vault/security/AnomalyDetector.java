package net.milkbowl.vault.security;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

public class AnomalyDetector {

    private final Map<UUID, List<TransactionRecord>> transactionHistory = new ConcurrentHashMap<>();
    private final Queue<TransferEdge> activeTransfers = new ConcurrentLinkedQueue<>();
    private final Map<UUID, List<UUID>> adjacencyGraph = new HashMap<>();

    public static class TransactionRecord {
        public final long timestamp;
        public final double amount;

        public TransactionRecord(long timestamp, double amount) {
            this.timestamp = timestamp;
            this.amount = amount;
        }
    }

    public static class TransferEdge {
        public final UUID from;
        public final UUID to;
        public final long timestamp;

        public TransferEdge(UUID from, UUID to, long timestamp) {
            this.from = from;
            this.to = to;
            this.timestamp = timestamp;
        }
    }

    private final Object transferLock = new Object();

    public AnomalyDetector() {
    }

    public AnomalyDetector(Plugin plugin) {
        this();
    }

    public void clear() {
        transactionHistory.clear();
        synchronized (transferLock) {
            activeTransfers.clear();
            synchronized (adjacencyGraph) {
                adjacencyGraph.clear();
            }
        }
    }

    public void invalidateCache(OfflinePlayer player) {
        if (player != null) {
            purgePlayer(player.getUniqueId());
        }
    }

    public void purgePlayer(UUID uuid) {
        if (uuid != null) {
            transactionHistory.remove(uuid);
        }
    }

    private void addTransferEdge(UUID from, UUID to) {
        synchronized (adjacencyGraph) {
            adjacencyGraph.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
        }
    }

    private void removeTransferEdge(UUID from, UUID to) {
        synchronized (adjacencyGraph) {
            List<UUID> neighbors = adjacencyGraph.get(from);
            if (neighbors != null) {
                neighbors.remove(to);
                if (neighbors.isEmpty()) {
                    adjacencyGraph.remove(from);
                }
            }
        }
    }

    private void pruneTransferEdges(long cutoff) {
        synchronized (transferLock) {
            while (!activeTransfers.isEmpty()) {
                TransferEdge head = activeTransfers.peek();
                if (head == null || head.timestamp >= cutoff) {
                    break;
                }
                TransferEdge polled = activeTransfers.poll();
                if (polled != null) {
                    removeTransferEdge(polled.from, polled.to);
                }
            }
        }
    }

    public boolean isSpikeDetected(OfflinePlayer player, double amount, String type, double currentBalance, int timeWindowSeconds, double minimumThreshold, double spikeFactor) {
        if (player == null || !player.isOnline()) return false;
        long now = System.currentTimeMillis();
        List<TransactionRecord> history = transactionHistory.get(player.getUniqueId());

        if (history == null) {
            if (amount > minimumThreshold) {
                double checkBalance = Math.max(currentBalance, 100.0);
                return amount > checkBalance * spikeFactor;
            }
            return false;
        }

        synchronized (history) {
            if (history.isEmpty()) {
                if (amount > minimumThreshold) {
                    double checkBalance = Math.max(currentBalance, 100.0);
                    return amount > checkBalance * spikeFactor;
                }
                return false;
            }

            long cutoff = now - (timeWindowSeconds * 1000L);
            history.removeIf(record -> record.timestamp < cutoff);

            double sum = amount;
            for (TransactionRecord r : history) {
                sum += r.amount;
            }

            if (sum > minimumThreshold) {
                double checkBalance = Math.max(currentBalance, 100.0);
                if (sum > checkBalance * spikeFactor) {
                    return true;
                }
            }
        }
        return false;
    }

    public void recordTransaction(OfflinePlayer player, double amount, int timeWindowSeconds) {
        if (player == null || !player.isOnline()) return;
        long now = System.currentTimeMillis();
        List<TransactionRecord> history = transactionHistory.computeIfAbsent(player.getUniqueId(), k -> new ArrayList<>());
        synchronized (history) {
            long cutoff = now - (timeWindowSeconds * 1000L);
            history.removeIf(record -> record.timestamp < cutoff);
            history.add(new TransactionRecord(now, amount));
        }
    }

    public List<UUID> checkCircularTransfer(OfflinePlayer sender, OfflinePlayer receiver, double amount, int timeWindowSeconds, double minimumThreshold) {
        if (sender == null || receiver == null) return null;
        UUID from = sender.getUniqueId();
        UUID to = receiver.getUniqueId();
        long now = System.currentTimeMillis();

        long cutoff = now - (timeWindowSeconds * 1000L);
        pruneTransferEdges(cutoff);

        synchronized (transferLock) {
            activeTransfers.add(new TransferEdge(from, to, now));
            addTransferEdge(from, to);
        }

        if (amount >= minimumThreshold) {
            return findPath(to, from);
        }
        return null;
    }

    public List<UUID> findPath(UUID start, UUID target) {
        Map<UUID, List<UUID>> adjMap;
        synchronized (adjacencyGraph) {
            adjMap = new HashMap<>();
            for (Map.Entry<UUID, List<UUID>> entry : adjacencyGraph.entrySet()) {
                adjMap.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            }
        }

        Queue<UUID> queue = new LinkedList<>();
        Map<UUID, UUID> parentMap = new HashMap<>();
        Map<UUID, Integer> depthMap = new HashMap<>();
        Set<UUID> visited = new HashSet<>();

        queue.add(start);
        visited.add(start);
        depthMap.put(start, 0);

        boolean found = false;
        while (!queue.isEmpty()) {
            UUID curr = queue.poll();
            if (curr.equals(target)) {
                found = true;
                break;
            }
            int currentDepth = depthMap.getOrDefault(curr, 0);
            if (currentDepth >= 5) {
                continue;
            }

            List<UUID> neighbors = adjMap.get(curr);
            if (neighbors != null) {
                for (UUID neighbor : neighbors) {
                    if (!visited.contains(neighbor)) {
                        visited.add(neighbor);
                        parentMap.put(neighbor, curr);
                        depthMap.put(neighbor, currentDepth + 1);
                        queue.add(neighbor);
                    }
                }
            }
        }

        if (found) {
            List<UUID> path = new ArrayList<>();
            UUID curr = target;
            while (curr != null) {
                path.add(curr);
                curr = parentMap.get(curr);
            }
            Collections.reverse(path);
            return path;
        }
        return null;
    }

    public void pruneExpiredData(int timeWindowSeconds) {
        long cutoffTime = System.currentTimeMillis() - (timeWindowSeconds * 1000L);
        for (Map.Entry<UUID, List<TransactionRecord>> entry : transactionHistory.entrySet()) {
            UUID playerUuid = entry.getKey();
            List<TransactionRecord> history = entry.getValue();
            if (history != null) {
                synchronized (history) {
                    history.removeIf(record -> record.timestamp < cutoffTime);
                    if (history.isEmpty()) {
                        transactionHistory.remove(playerUuid, history);
                    }
                }
            }
        }

        long transferCutoff = System.currentTimeMillis() - (timeWindowSeconds * 1000L);
        pruneTransferEdges(transferCutoff);
    }
}
