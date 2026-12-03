package net.milkbowl.vault.economy.events;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Event dispatched when a physical bank check is issued, redeemed, or cancelled.
 */
public class VaultCheckEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    public enum Action {
        ISSUED,
        REDEEMED,
        CANCELLED
    }

    private final OfflinePlayer actor;
    private final String checkId;
    private final double amount;
    private final String currency;
    private final Action action;

    public VaultCheckEvent(OfflinePlayer actor, String checkId, double amount, String currency, Action action) {
        super(isAsyncThread());
        this.actor = actor;
        this.checkId = checkId;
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

    public OfflinePlayer getActor() {
        return actor;
    }

    public String getCheckId() {
        return checkId;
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
