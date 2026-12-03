package net.milkbowl.vault.economy.events;

import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

/**
 * Event dispatched when an auction is created, bid on, won, or cancelled via VaultAuctionAPI.
 */
public class VaultAuctionEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    public enum Action {
        CREATED,
        BID,
        WON,
        CANCELLED
    }

    private final String auctionId;
    private final UUID actorUuid;
    private final double amount;
    private final String currency;
    private final Action action;

    public VaultAuctionEvent(String auctionId, UUID actorUuid, double amount, String currency, Action action) {
        super(isAsyncThread());
        this.auctionId = auctionId;
        this.actorUuid = actorUuid;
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

    public String getAuctionId() {
        return auctionId;
    }

    public UUID getActorUuid() {
        return actorUuid;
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
