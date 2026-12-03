package net.milkbowl.vault.economy.events;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Event dispatched when a player stakes, unstakes, or claims staking rewards via VaultStakingAPI.
 */
public class VaultStakingEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    public enum Action {
        STAKED,
        UNSTAKED,
        REWARD_CLAIMED
    }

    private final UUID playerUuid;
    private final String stakeId;
    private final double amount;
    private final String currency;
    private final Action action;

    public VaultStakingEvent(UUID playerUuid, String stakeId, double amount, String currency, Action action) {
        super(isAsyncThread());
        this.playerUuid = playerUuid;
        this.stakeId = stakeId;
        this.amount = amount;
        this.currency = currency != null ? currency : "default";
        this.action = action;
    }

    private static boolean isAsyncThread() {
        try {
            return Bukkit.getServer() != null && !Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public UUID getPlayerUuid() {
        return playerUuid;
    }

    public String getStakeId() {
        return stakeId;
    }

    public double getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public Action getAction() {
        return action;
    }

    @Override
    public HandlerList getHandlers() {
        return handlers;
    }

    public static HandlerList getHandlerList() {
        return handlers;
    }
}
