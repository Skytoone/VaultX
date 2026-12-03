package net.milkbowl.vault.economy.events;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Event dispatched when a custom or native currency is dynamically registered or unregistered
 * via {@link net.milkbowl.vault.economy.VaultCurrencyRegistry}.
 */
public class VaultCurrencyRegisterEvent extends Event {

    private static final HandlerList handlers = new HandlerList();

    public enum Action {
        REGISTERED,
        UNREGISTERED
    }

    private final String currency;
    private final String symbol;
    private final Action action;
    private final boolean customProvider;

    public VaultCurrencyRegisterEvent(String currency, String symbol, Action action, boolean customProvider) {
        super(!isPrimaryThreadSafe());
        this.currency = currency;
        this.symbol = symbol;
        this.action = action;
        this.customProvider = customProvider;
    }

    private static boolean isPrimaryThreadSafe() {
        try {
            return org.bukkit.Bukkit.isPrimaryThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String getCurrency() {
        return currency;
    }

    public String getSymbol() {
        return symbol;
    }

    public Action getAction() {
        return action;
    }

    public boolean isCustomProvider() {
        return customProvider;
    }

    @Override
    public HandlerList getHandlers() {
        return handlers;
    }

    public static HandlerList getHandlerList() {
        return handlers;
    }
}
