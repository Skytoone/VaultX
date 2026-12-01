package net.milkbowl.vault.economy;

import net.milkbowl.vault.economy.events.VaultCryptoMineEvent;
import net.milkbowl.vault.redis.LocalFailoverManager;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;

public class CryptoManager implements VaultCryptoAPI {

    private final Plugin plugin;
    private final Map<UUID, Map<String, Double>> cryptoWallets = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastMineTimestamps = new ConcurrentHashMap<>();

    public CryptoManager(Plugin plugin) {
        this.plugin = plugin;
        // Wallets are lazy-loaded per player on demand to avoid loading all offline accounts into RAM at boot
    }

    public void loadAllFromDb() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            Map<UUID, Map<String, Double>> loaded = failover.loadAllCryptoWallets();
            for (Map.Entry<UUID, Map<String, Double>> entry : loaded.entrySet()) {
                cryptoWallets.put(entry.getKey(), new ConcurrentHashMap<>(entry.getValue()));
            }
        }
    }

    private UUID resolveUuid(String input) {
        if (input == null) return null;
        if (input.startsWith("vx_") && input.length() >= 11) {
            String prefix = input.substring(3);
            for (UUID uuid : cryptoWallets.keySet()) {
                if (uuid.toString().startsWith(prefix)) return uuid;
            }
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                Map<UUID, Map<String, Double>> loaded = failover.loadAllCryptoWallets();
                for (Map.Entry<UUID, Map<String, Double>> entry : loaded.entrySet()) {
                    cryptoWallets.putIfAbsent(entry.getKey(), new ConcurrentHashMap<>(entry.getValue()));
                    if (entry.getKey().toString().startsWith(prefix)) {
                        return entry.getKey();
                    }
                }
            }
            for (OfflinePlayer op : Bukkit.getOfflinePlayers()) {
                if (op != null && op.getUniqueId() != null && op.getUniqueId().toString().startsWith(prefix)) {
                    return op.getUniqueId();
                }
            }
        }
        try {
            return UUID.fromString(input);
        } catch (IllegalArgumentException e) {
            OfflinePlayer op = net.milkbowl.vault.util.UUIDCache.getOfflinePlayerFast(input);
            return op != null ? op.getUniqueId() : null;
        }
    }

    private Map<String, Double> getOrLoadPlayerWallets(UUID uuid) {
        return cryptoWallets.computeIfAbsent(uuid, k -> {
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            Map<String, Double> loaded = failover != null ? failover.loadCryptoWalletForPlayer(k) : null;
            return new ConcurrentHashMap<>(loaded != null ? loaded : new java.util.HashMap<>());
        });
    }

    /**
     * Non-blocking synchronous lookup from the in-memory wallet cache (ideal for PlaceholderAPI).
     */
    public double getCachedBalance(UUID uuid, String cryptoName) {
        if (uuid == null || cryptoName == null || cryptoName.trim().isEmpty()) {
            return 0.0;
        }
        String safeCrypto = cryptoName.trim().toUpperCase();
        Map<String, Double> wallet = cryptoWallets.get(uuid);
        if (wallet == null) {
            return 0.0;
        }
        return wallet.getOrDefault(safeCrypto, 0.0);
    }

    public CompletableFuture<VaultCryptoAPI.CryptoWallet> getWalletAsync(OfflinePlayer player, String cryptoName, ExecutorService executor) {
        java.util.function.Supplier<VaultCryptoAPI.CryptoWallet> supplier = () -> {
            if (player == null) {
                return new VaultCryptoAPI.CryptoWallet("vx_00000000", cryptoName, 0.0);
            }
            String safeCrypto = (cryptoName == null || cryptoName.trim().isEmpty()) ? "BTC" : cryptoName.trim().toUpperCase();
            UUID uuid = player.getUniqueId();
            double bal = getOrLoadPlayerWallets(uuid).getOrDefault(safeCrypto, 0.0);
            return new VaultCryptoAPI.CryptoWallet("vx_" + uuid.toString().substring(0, 8), safeCrypto, bal);
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public UUID resolveWalletOwner(String input) {
        return resolveUuid(input);
    }

    public long getRemainingMineCooldownSeconds(UUID uuid) {
        if (uuid == null || plugin == null) return 0L;
        long cooldownSec = plugin.getConfig().getLong("crypto.mining-cooldown-seconds", 60L);
        if (cooldownSec <= 0L) return 0L;
        Long last = lastMineTimestamps.get(uuid);
        if (last == null) return 0L;
        long elapsedMs = System.currentTimeMillis() - last;
        long cooldownMs = cooldownSec * 1000L;
        return elapsedMs >= cooldownMs ? 0L : ((cooldownMs - elapsedMs) + 999L) / 1000L;
    }

    public CompletableFuture<EconomyResponse> mineTokensAsync(OfflinePlayer player, String cryptoName, double amount, ExecutorService executor) {
        if (plugin != null && (!plugin.getConfig().getBoolean("crypto.enabled", true) || !plugin.getConfig().getBoolean("crypto.mining-enabled", true))) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Crypto mining is disabled in config.yml"));
        }
        if (player == null || cryptoName == null || cryptoName.trim().isEmpty()
                || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount)) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid player or amount"));
        }
        final String safeCrypto = cryptoName.trim().toUpperCase();
        java.util.function.Supplier<EconomyResponse> supplier = () -> {
            UUID uuid = player.getUniqueId();
            Map<String, Double> playerWallets = getOrLoadPlayerWallets(uuid);
            double newBal;
            synchronized (playerWallets) {
                double current = playerWallets.getOrDefault(safeCrypto, 0.0);
                newBal = net.milkbowl.vault.util.MoneyMath.add(current, amount);
                playerWallets.put(safeCrypto, newBal);
            }
            lastMineTimestamps.put(uuid, System.currentTimeMillis());

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.saveCryptoWallet(uuid, safeCrypto, newBal);
            }
            double difficulty = plugin != null ? plugin.getConfig().getDouble("crypto.difficulty", 1.0) : 1.0;
            if (plugin != null) {
                net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
                    Bukkit.getPluginManager().callEvent(new VaultCryptoMineEvent(player, safeCrypto, amount, difficulty));
                });
            }
            return new EconomyResponse(amount, newBal, EconomyResponse.ResponseType.SUCCESS, "Mined " + amount + " " + safeCrypto);
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public CompletableFuture<Boolean> transferCryptoAsync(String fromAddress, String toAddress, String cryptoName, double amount, ExecutorService executor) {
        if ((plugin != null && !plugin.getConfig().getBoolean("crypto.enabled", true))
                || cryptoName == null || cryptoName.trim().isEmpty()
                || !net.milkbowl.vault.util.MoneyMath.isValidPositive(amount)) {
            return CompletableFuture.completedFuture(false);
        }
        final String safeCrypto = cryptoName.trim().toUpperCase();
        java.util.function.Supplier<Boolean> supplier = () -> {
            UUID fromUuid = resolveUuid(fromAddress);
            UUID toUuid = resolveUuid(toAddress);
            if (fromUuid == null || toUuid == null || fromUuid.equals(toUuid)) return false;

            Map<String, Double> fromWallet = getOrLoadPlayerWallets(fromUuid);
            Map<String, Double> toWallet = getOrLoadPlayerWallets(toUuid);

            double fromBal;
            double toBal;
            double feePercent = plugin != null ? plugin.getConfig().getDouble("crypto.transfer-fee-percent", 0.1) : 0.0;
            double fee = (feePercent > 0) ? net.milkbowl.vault.util.MoneyMath.percent(amount, feePercent) : 0.0;
            double netTransfer = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(amount, fee);

            Map<String, Double> firstLock = fromUuid.compareTo(toUuid) < 0 ? fromWallet : toWallet;
            Map<String, Double> secondLock = fromUuid.compareTo(toUuid) < 0 ? toWallet : fromWallet;

            synchronized (firstLock) {
                synchronized (secondLock) {
                    fromBal = fromWallet.getOrDefault(safeCrypto, 0.0);
                    if (net.milkbowl.vault.util.MoneyMath.compare(fromBal, amount) < 0) return false;
                    fromBal = net.milkbowl.vault.util.MoneyMath.subtractNonNegative(fromBal, amount);
                    fromWallet.put(safeCrypto, fromBal);

                    toBal = net.milkbowl.vault.util.MoneyMath.add(toWallet.getOrDefault(safeCrypto, 0.0), netTransfer);
                    toWallet.put(safeCrypto, toBal);
                }
            }

            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                failover.saveCryptoWallet(fromUuid, safeCrypto, fromBal);
                failover.saveCryptoWallet(toUuid, safeCrypto, toBal);
            }
            return true;
        };
        return executor != null ? CompletableFuture.supplyAsync(supplier, executor) : CompletableFuture.supplyAsync(supplier);
    }

    public void savePlayerWallet(UUID uuid) {
        Map<String, Double> playerWallets = cryptoWallets.get(uuid);
        if (playerWallets != null) {
            LocalFailoverManager failover = LocalFailoverManager.getInstance();
            if (failover != null) {
                for (Map.Entry<String, Double> e : playerWallets.entrySet()) {
                    failover.saveCryptoWallet(uuid, e.getKey(), e.getValue());
                }
            }
        }
    }

    public void warmPlayer(UUID uuid) {
        if (uuid != null) {
            getOrLoadPlayerWallets(uuid);
        }
    }

    public void invalidatePlayer(UUID uuid) {
        if (uuid == null) return;
        savePlayerWallet(uuid);
        cryptoWallets.remove(uuid);
        long cooldownMs = (plugin != null ? plugin.getConfig().getLong("crypto.mining-cooldown-seconds", 60L) : 60L) * 1000L;
        Long lastMine = lastMineTimestamps.get(uuid);
        if (lastMine != null && (System.currentTimeMillis() - lastMine) >= cooldownMs) {
            lastMineTimestamps.remove(uuid);
        }
    }

    public void saveAllAndClear() {
        LocalFailoverManager failover = LocalFailoverManager.getInstance();
        if (failover != null) {
            for (Map.Entry<UUID, Map<String, Double>> entry : cryptoWallets.entrySet()) {
                UUID uuid = entry.getKey();
                for (Map.Entry<String, Double> sub : entry.getValue().entrySet()) {
                    failover.saveCryptoWallet(uuid, sub.getKey(), sub.getValue());
                }
            }
        }
        cryptoWallets.clear();
        lastMineTimestamps.clear();
    }

    @Override
    public CompletableFuture<VaultCryptoAPI.CryptoWallet> getWalletAsync(OfflinePlayer player, String cryptoName) {
        return getWalletAsync(player, cryptoName, null);
    }

    @Override
    public CompletableFuture<EconomyResponse> mineTokensAsync(OfflinePlayer player, String cryptoName, double amount) {
        return mineTokensAsync(player, cryptoName, amount, null);
    }

    @Override
    public CompletableFuture<Boolean> transferCryptoAsync(String fromAddress, String toAddress, String cryptoName, double amount) {
        return transferCryptoAsync(fromAddress, toAddress, cryptoName, amount, null);
    }
}
