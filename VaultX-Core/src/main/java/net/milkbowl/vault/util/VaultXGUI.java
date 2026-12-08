package net.milkbowl.vault.util;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.gui.view.AdminStatsGUIView;
import net.milkbowl.vault.gui.view.BlackMarketGUIView;
import net.milkbowl.vault.gui.view.DashboardGUIView;
import net.milkbowl.vault.gui.view.EscrowGUIView;
import net.milkbowl.vault.gui.view.ExchangeGUIView;
import net.milkbowl.vault.gui.view.HistoryGUIView;
import net.milkbowl.vault.gui.view.LoansGUIView;
import net.milkbowl.vault.gui.view.MailboxGUIView;
import net.milkbowl.vault.gui.view.StocksGUIView;

/**
 * Facade entrypoint and Bukkit Listener for all VaultX GUI View interfaces.
 */
public class VaultXGUI implements Listener {

    private static final Sound CLICK_SOUND = resolveClickSound();

    private static Sound resolveClickSound() {
        for (String name : new String[]{"BLOCK_WOODEN_BUTTON_CLICK_ON", "UI_BUTTON_CLICK", "WOOD_CLICK"}) {
            try {
                return Sound.valueOf(name);
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private final Plugin plugin;

    // View components
    private final DashboardGUIView dashboardView;
    private final BlackMarketGUIView blackMarketView;
    private final StocksGUIView stocksView;
    private final LoansGUIView loansView;
    private final AdminStatsGUIView adminStatsView;
    private final HistoryGUIView historyView;
    private final ExchangeGUIView exchangeView;
    private final EscrowGUIView escrowView;
    private final MailboxGUIView mailboxView;
    private final Map<UUID, Long> lastClickMs = new ConcurrentHashMap<>();
    private static final long CLICK_COOLDOWN_MS = 200L;

    public VaultXGUI(Plugin plugin) {
        this.plugin = plugin;
        this.dashboardView = new DashboardGUIView(plugin);
        this.blackMarketView = new BlackMarketGUIView(plugin);
        this.stocksView = new StocksGUIView(plugin);
        this.loansView = new LoansGUIView(plugin);
        this.adminStatsView = new AdminStatsGUIView(plugin);
        this.historyView = new HistoryGUIView(plugin);
        this.exchangeView = new ExchangeGUIView(plugin);
        this.escrowView = new EscrowGUIView(plugin);
        this.mailboxView = new MailboxGUIView(plugin);

        if (plugin != null && Bukkit.getServer() != null && Bukkit.getPluginManager() != null) {
            Bukkit.getPluginManager().registerEvents(this, plugin);
        }
    }

    public void close() {
        exchangeView.clearAll();
        historyView.clearAll();
        mailboxView.clearAll();
        escrowView.clearAll();
        loansView.clearAll();
        stocksView.clearAll();
        lastClickMs.clear();
        org.bukkit.event.HandlerList.unregisterAll(this);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        if (event.getPlayer() != null) {
            UUID uuid = event.getPlayer().getUniqueId();
            exchangeView.clearPlayer(uuid);
            historyView.clearPlayer(uuid);
            mailboxView.clearPlayer(uuid);
            escrowView.clearPlayer(uuid);
            loansView.clearPlayer(uuid);
            stocksView.clearPlayer(uuid);
            lastClickMs.remove(uuid);
        }
    }

    // --- CUSTOM HOLDERS FOR INVENTORY SECURITY ---
    public interface VaultXGuiHolder extends InventoryHolder {
        @Override
        default Inventory getInventory() {
            return null;
        }
    }

    public static class GUIDashboardHolder implements VaultXGuiHolder {}

    public static class GUIHistoryHolder implements VaultXGuiHolder {}

    public static class GUIExchangeHolder implements VaultXGuiHolder {}

    public static class GUIEscrowHolder implements VaultXGuiHolder {
        private final Map<Integer, String> slotEscrowIds = new HashMap<>();

        public void putEscrowId(int slot, String escrowId) {
            if (escrowId != null) slotEscrowIds.put(slot, escrowId);
        }

        public String getEscrowId(int slot) {
            return slotEscrowIds.get(slot);
        }
    }

    public static class GUIMailboxHolder implements VaultXGuiHolder {
        private final Map<Integer, net.milkbowl.vault.model.MailRecord> slotMails = new HashMap<>();

        public void putMail(int slot, net.milkbowl.vault.model.MailRecord mail) {
            if (mail != null) slotMails.put(slot, mail);
        }

        public net.milkbowl.vault.model.MailRecord getMail(int slot) {
            return slotMails.get(slot);
        }
    }

    public static class GUIStocksHolder implements VaultXGuiHolder {}

    public static class GUILoansHolder implements VaultXGuiHolder {
        private final Map<Integer, String> slotLoanIds = new HashMap<>();

        public void putLoanId(int slot, String loanId) {
            if (loanId != null) slotLoanIds.put(slot, loanId);
        }

        public String getLoanId(int slot) {
            return slotLoanIds.get(slot);
        }
    }

    public static class GUIAdminStatsHolder implements VaultXGuiHolder {}

    public static class GUIBlackMarketHolder implements VaultXGuiHolder {}

    private boolean ensureModule(Player player, String moduleKey) {
        if (net.milkbowl.vault.Vault.isModuleEnabled(moduleKey)) {
            return true;
        }
        if (player != null) {
            player.sendMessage(net.milkbowl.vault.Vault.getMessage("commands.module-disabled",
                    "§cThe module §e%module% §cis currently disabled.").replace("%module%", moduleKey));
        }
        return false;
    }

    // --- DELEGATED OPEN METHODS ---
    public void openDashboard(Player player) {
        if (!ensureModule(player, "gui")) return;
        dashboardView.openDashboard(player);
    }

    public void openBlackMarket(Player player) {
        if (!ensureModule(player, "blackmarket")) return;
        blackMarketView.openBlackMarket(player);
    }

    public void openStocks(Player player) {
        if (!ensureModule(player, "stocks")) return;
        stocksView.openStocks(player);
    }

    public void openLoans(Player player) {
        if (!ensureModule(player, "loans")) return;
        loansView.openLoans(player);
    }

    public void openAdminStats(Player player) {
        if (!ensureModule(player, "stats")) return;
        adminStatsView.openAdminStats(player);
    }

    public void openHistory(Player player) {
        if (!ensureModule(player, "transactions")) return;
        historyView.openHistory(player);
    }

    public void openExchange(Player player) {
        if (!ensureModule(player, "exchange")) return;
        exchangeView.openExchange(player);
    }

    public void openEscrow(Player player) {
        if (!ensureModule(player, "escrow")) return;
        escrowView.openEscrow(player);
    }

    public void openMailbox(Player player) {
        if (!ensureModule(player, "mailbox")) return;
        mailboxView.openMailbox(player);
    }

    // --- INVENTORY DRAG EVENT HANDLER ---
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getInventory() != null && event.getInventory().getHolder() instanceof VaultXGuiHolder) {
            event.setCancelled(true);
        }
    }

    // --- INVENTORY CLICK EVENT HANDLER ---
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory inv = event.getInventory();
        if (inv == null) return;
        InventoryHolder holder = inv.getHolder();
        if (!(holder instanceof VaultXGuiHolder)) {
            return;
        }

        event.setCancelled(true); // Complete exploit protection!

        // Ignore clicks outside or in the player's bottom inventory (avoids InventoryView 1.21 interface binary incompatibility)
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= inv.getSize())
            return;

        if (!(event.getWhoClicked() instanceof Player player))
            return;

        if (event.getCurrentItem() == null || event.getCurrentItem().getType() == Material.AIR)
            return;

        long now = System.currentTimeMillis();
        Long lastClick = lastClickMs.get(player.getUniqueId());
        if (lastClick != null && (now - lastClick) < CLICK_COOLDOWN_MS) {
            return;
        }
        if (lastClickMs.size() > 2048) {
            lastClickMs.entrySet().removeIf(e -> (now - e.getValue()) > CLICK_COOLDOWN_MS * 10);
        }
        lastClickMs.put(player.getUniqueId(), now);

        // Sound feedback (cached Sound enum)
        if (CLICK_SOUND != null) {
            try {
                player.playSound(player.getLocation(), CLICK_SOUND, 0.5f, 1.0f);
            } catch (Exception ignored) {
            }
        }

        if (holder instanceof GUIAdminStatsHolder) {
            adminStatsView.handleClick(player, slot, this);
        } else if (holder instanceof GUIDashboardHolder) {
            dashboardView.handleClick(player, slot, this);
        } else if (holder instanceof GUIBlackMarketHolder) {
            blackMarketView.handleClick(player, slot, this);
        } else if (holder instanceof GUIHistoryHolder) {
            historyView.handleClick(player, slot, this);
        } else if (holder instanceof GUIExchangeHolder) {
            exchangeView.handleClick(player, slot, event, this);
        } else if (holder instanceof GUIEscrowHolder escrowHolder) {
            escrowView.handleClick(player, slot, event, escrowHolder, this);
        } else if (holder instanceof GUIMailboxHolder mailboxHolder) {
            mailboxView.handleClick(player, slot, mailboxHolder, this);
        } else if (holder instanceof GUIStocksHolder) {
            stocksView.handleClick(player, slot, event, this);
        } else if (holder instanceof GUILoansHolder loansHolder) {
            loansView.handleClick(player, slot, event, loansHolder, this);
        }
    }
}
