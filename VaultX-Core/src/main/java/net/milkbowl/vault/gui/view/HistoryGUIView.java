package net.milkbowl.vault.gui.view;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.redis.LocalFailoverManager.PlayerTransactionRecord;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.VaultXGUI;
import net.milkbowl.vault.util.VaultXGUI.GUIHistoryHolder;

import static net.milkbowl.vault.gui.view.GUIHelper.*;

public class HistoryGUIView {

    private static final int PAGE_SIZE = 14;
    private static final int PREV_SLOT = 29;
    private static final int NEXT_SLOT = 33;

    private final Plugin plugin;
    private final Map<UUID, Integer> playerPages = new ConcurrentHashMap<>();

    public HistoryGUIView(Plugin plugin) {
        this.plugin = plugin;
    }

    public void clearPlayer(UUID uuid) {
        playerPages.remove(uuid);
    }

    public void clearAll() {
        playerPages.clear();
    }

    public void openHistory(Player player) {
        openHistory(player, 1);
    }

    public void openHistory(Player player, int page) {
        int safePage = Math.max(1, page);
        playerPages.put(player.getUniqueId(), safePage);

        String baseTitle = getGuiTitle("history", "§8Transaction History");
        String title = safePage > 1 ? (baseTitle + " §7(p." + safePage + ")") : baseTitle;
        Inventory inv = Bukkit.createInventory(new GUIHistoryHolder(), 36, title);

        FoliaScheduler.runAsync(plugin, () -> {
            var fm = Vault.getFailoverManager();
            if (fm == null) return;
            // Fetch PAGE_SIZE + 1 to detect whether a next page exists
            List<PlayerTransactionRecord> fetched = fm.getPlayerTransactions(player.getUniqueId(), safePage, PAGE_SIZE);
            List<PlayerTransactionRecord> nextPeek = fetched.size() == PAGE_SIZE
                    ? fm.getPlayerTransactions(player.getUniqueId(), safePage + 1, 1)
                    : Collections.emptyList();
            boolean hasNext = !nextPeek.isEmpty();

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                if (!player.isOnline()) return;
                int slot = 10;
                for (PlayerTransactionRecord tx : fetched) {
                    if (slot > 16 && slot < 19) slot = 19;
                    if (slot > 25) break;

                    String color = tx.type.startsWith("DEPOSIT") ? "§a" : "§c";
                    String prefix = tx.type.startsWith("DEPOSIT") ? "+" : "-";
                    String party = tx.otherParty != null ? tx.otherParty : "System";

                    Date date = new Date(tx.timestamp);
                    SimpleDateFormat sdf = new SimpleDateFormat("dd/MM HH:mm");

                    Map<String, String> reps = new HashMap<>();
                    reps.put("%color%", color);
                    reps.put("%prefix%", prefix);
                    String cleanType = tx.type.replace("DEPOSIT_", "").replace("WITHDRAW_", "").toUpperCase();
                    reps.put("%type%", cleanType);
                    reps.put("%amount%", String.format("%.2f", tx.amount));
                    reps.put("%currency%", tx.currency.toUpperCase());
                    reps.put("%party%", party);
                    reps.put("%category%", tx.category);
                    reps.put("%date%", sdf.format(date));

                    String defaultName = color + "§l" + cleanType;
                    String[] defaultLore = new String[] {
                        "§fAmount: " + color + prefix + String.format("%.2f", tx.amount) + " " + tx.currency.toUpperCase(),
                        "§fParty: §7" + party,
                        "§fCategory: §7" + tx.category,
                        "§fDate: §7" + sdf.format(date)
                    };

                    Material defaultMat = tx.type.startsWith("DEPOSIT") ? EMERALD : PAPER;
                    Material mat = defaultMat;
                    YamlConfiguration guiCfg = Vault.getGuiConfig();
                    if (guiCfg != null) {
                        String configMatKey = tx.type.startsWith("DEPOSIT") ? "deposit-material" : "withdraw-material";
                        String matStr = guiCfg.getString("history.items.history-entry." + configMatKey);
                        if (matStr != null) {
                            try {
                                mat = Material.valueOf(matStr.toUpperCase());
                            } catch (Exception ignored) {}
                        }
                    }

                    inv.setItem(slot++, loadItem("history.items.history-entry", mat, 0, defaultName, defaultLore, reps));
                }

                if (safePage > 1) {
                    inv.setItem(PREV_SLOT, createGuiItem(ARROW, 1, (short) 0,
                            Vault.getMessage("gui.previous-page", "&e◀ Previous Page"),
                            "§7Page " + (safePage - 1)));
                }
                if (hasNext) {
                    inv.setItem(NEXT_SLOT, createGuiItem(ARROW, 1, (short) 0,
                            Vault.getMessage("gui.next-page", "&eNext Page ▶"),
                            "§7Page " + (safePage + 1)));
                }

                inv.setItem(getSlot("back-item", 31), loadItem("back-item", BARRIER, 0,
                        Vault.getMessage("gui.back", "&cBack"),
                        new String[]{Vault.getMessage("gui.back-lore", "&7Return to the dashboard")}, null));
                fillBorder(inv);
                player.openInventory(inv);
            });
        });
    }

    public void handleClick(Player player, int slot, VaultXGUI gui) {
        if (slot == getSlot("back-item", 31)) {
            playerPages.remove(player.getUniqueId());
            gui.openDashboard(player);
            return;
        }
        int currentPage = playerPages.getOrDefault(player.getUniqueId(), 1);
        if (slot == PREV_SLOT && currentPage > 1) {
            openHistory(player, currentPage - 1);
        } else if (slot == NEXT_SLOT) {
            openHistory(player, currentPage + 1);
        }
    }
}
