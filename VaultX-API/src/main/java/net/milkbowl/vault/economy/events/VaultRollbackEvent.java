package net.milkbowl.vault.economy.events;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Event dispatched when an anti-dupe economy rollback is executed via VaultRollbackAPI.
 */
public class VaultRollbackEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    private final UUID originUuid;
    private final boolean dryRun;
    private final boolean includeChain;
    private final int totalTransactionsReverted;
    private final int playersAffected;
    private final String summary;

    public VaultRollbackEvent(UUID originUuid, boolean dryRun, boolean includeChain,
                              int totalTransactionsReverted, int playersAffected, String summary) {
        super(isAsyncThread());
        this.originUuid = originUuid;
        this.dryRun = dryRun;
        this.includeChain = includeChain;
        this.totalTransactionsReverted = totalTransactionsReverted;
        this.playersAffected = playersAffected;
        this.summary = summary;
    }

    private static boolean isAsyncThread() {
        try {
            return Bukkit.getServer() != null && !Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public UUID getOriginUuid() {
        return originUuid;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public boolean isIncludeChain() {
        return includeChain;
    }

    public int getTotalTransactionsReverted() {
        return totalTransactionsReverted;
    }

    public int getPlayersAffected() {
        return playersAffected;
    }

    public String getSummary() {
        return summary;
    }

    @Override
    public HandlerList getHandlers() {
        return handlers;
    }

    public static HandlerList getHandlerList() {
        return handlers;
    }
}
