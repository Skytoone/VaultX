package net.milkbowl.vault.economy;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Thread-safe transaction locking API to prevent duplicate transactions or double-spending race conditions.
 */
public interface VaultLockAPI {

    /**
     * Executes an operation while acquiring an exclusive lock on the player's account.
     * @param player OfflinePlayer
     * @param action Runnable action to execute under lock
     */
    void executeWithLock(OfflinePlayer player, Runnable action);

    /**
     * Executes an operation while acquiring an exclusive lock on the player's account by UUID.
     * @param playerUuid Player UUID
     * @param action Runnable action to execute under lock
     */
    default void executeWithLock(UUID playerUuid, Runnable action) {
        if (playerUuid == null || action == null) return;
        executeWithLock(Bukkit.getOfflinePlayer(playerUuid), action);
    }

    /**
     * Executes a supplier function while acquiring an exclusive lock on the player's account.
     * @param player OfflinePlayer
     * @param supplier Supplier returning a result under lock
     * @param <T> Result type
     * @return Result of the supplier
     */
    <T> T computeWithLock(OfflinePlayer player, Supplier<T> supplier);

    /**
     * Executes a supplier function while acquiring an exclusive lock on the player's account by UUID.
     * @param playerUuid Player UUID
     * @param supplier Supplier returning a result under lock
     * @param <T> Result type
     * @return Result of the supplier (or null if playerUuid is null)
     */
    default <T> T computeWithLock(UUID playerUuid, Supplier<T> supplier) {
        if (playerUuid == null || supplier == null) return null;
        return computeWithLock(Bukkit.getOfflinePlayer(playerUuid), supplier);
    }
}
