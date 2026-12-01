package net.milkbowl.vault.gui.view;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.MailboxManager;
import net.milkbowl.vault.redis.LocalFailoverManager.MailRecord;
import net.milkbowl.vault.util.FoliaScheduler;
import net.milkbowl.vault.util.VaultXGUI;
import net.milkbowl.vault.util.VaultXGUI.GUIMailboxHolder;

import static net.milkbowl.vault.gui.view.GUIHelper.*;

public class MailboxGUIView {

    private static final int PAGE_SIZE = 14;
    private static final int PREV_SLOT = 29;
    private static final int NEXT_SLOT = 33;

    private final Plugin plugin;
    private final Map<UUID, Integer> playerPages = new ConcurrentHashMap<>();

    public MailboxGUIView(Plugin plugin) {
        this.plugin = plugin;
    }

    public void clearPlayer(UUID uuid) {
        playerPages.remove(uuid);
    }

    public void clearAll() {
        playerPages.clear();
    }

    public void openMailbox(Player player) {
        openMailbox(player, 1);
    }

    public void openMailbox(Player player, int page) {
        MailboxManager mailboxManager = Vault.getMailboxManager();
        if (mailboxManager == null) return;

        FoliaScheduler.runAsync(plugin, () -> {
            List<MailRecord> mails = mailboxManager.getPendingMail(player.getUniqueId());
            int totalPages = Math.max(1, (int) Math.ceil(mails.size() / (double) PAGE_SIZE));
            int safePage = Math.max(1, Math.min(page, totalPages));
            playerPages.put(player.getUniqueId(), safePage);

            int startIdx = (safePage - 1) * PAGE_SIZE;
            int endIdx = Math.min(mails.size(), startIdx + PAGE_SIZE);
            List<MailRecord> pageSlice = startIdx < mails.size() ? mails.subList(startIdx, endIdx) : Collections.emptyList();

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                if (!player.isOnline()) return;
                String baseTitle = getGuiTitle("mailbox", "§dEconomic Mailbox");
                String title = totalPages > 1 ? (baseTitle + " §7(" + safePage + "/" + totalPages + ")") : baseTitle;
                Inventory inv = Bukkit.createInventory(new GUIMailboxHolder(), 36, title);

                int slot = 10;
                for (MailRecord mail : pageSlice) {
                    if (slot > 16 && slot < 19) slot = 19;
                    if (slot > 25) break;

                    Date date = new Date(mail.timestamp);
                    SimpleDateFormat sdf = new SimpleDateFormat("dd/MM HH:mm");

                    Map<String, String> reps = new HashMap<>();
                    reps.put("%sender%", mail.senderName);
                    reps.put("%amount%", String.format("%.2f", mail.amount));
                    reps.put("%currency%", mail.currency.toUpperCase());
                    reps.put("%message%", mail.message);
                    reps.put("%date%", sdf.format(date));

                    String defaultName = "§dPayment from: §f" + mail.senderName;
                    String[] defaultLore = new String[] {
                        "§fAmount: §e" + String.format("%.2f", mail.amount) + " " + mail.currency.toUpperCase(),
                        "§fMessage: §7" + mail.message,
                        "§fReceived on: §7" + sdf.format(date),
                        "",
                        "§e▶ Click to claim these funds"
                    };

                    inv.setItem(slot++, loadItem("mailbox.items.mail-entry", CHEST, 0, defaultName, defaultLore, reps));
                }

                if (safePage > 1) {
                    inv.setItem(PREV_SLOT, createGuiItem(ARROW, 1, (short) 0,
                            Vault.getMessage("gui.previous-page", "&e◀ Previous Page"),
                            "§7Page " + (safePage - 1) + "/" + totalPages));
                }
                if (safePage < totalPages) {
                    inv.setItem(NEXT_SLOT, createGuiItem(ARROW, 1, (short) 0,
                            Vault.getMessage("gui.next-page", "&eNext Page ▶"),
                            "§7Page " + (safePage + 1) + "/" + totalPages));
                }

                inv.setItem(getSlot("back-item", 31), loadItem("back-item", BARRIER, 0,
                        Vault.getMessage("gui.back", "&cBack"),
                        new String[]{Vault.getMessage("gui.back-lore", "&7Return to the dashboard")}, null));
                if (!mails.isEmpty()) {
                    inv.setItem(getSlot("mailbox.items.claim-all", 32), loadItem("mailbox.items.claim-all", GOLD_NUGGET, 0, "§a§lCLAIM ALL",
                            new String[]{"§7Claim all pending funds"}, null));
                }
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
            openMailbox(player, currentPage - 1);
            return;
        }
        if (slot == NEXT_SLOT) {
            openMailbox(player, currentPage + 1);
            return;
        }

        MailboxManager mailboxManager = Vault.getMailboxManager();
        if (mailboxManager == null) return;

        if (slot == getSlot("mailbox.items.claim-all", 32)) {
            mailboxManager.claimAllMail(player);
            FoliaScheduler.runLater(plugin, () -> openMailbox(player, 1), 10L);
            return;
        }

        FoliaScheduler.runAsync(plugin, () -> {
            List<MailRecord> mails = mailboxManager.getPendingMail(player.getUniqueId());
            int startIdx = (currentPage - 1) * PAGE_SIZE;
            int endIdx = Math.min(mails.size(), startIdx + PAGE_SIZE);
            List<MailRecord> pageSlice = startIdx < mails.size() ? mails.subList(startIdx, endIdx) : Collections.emptyList();

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                int listSlot = 10;
                for (MailRecord mail : pageSlice) {
                    if (listSlot > 16 && listSlot < 19) listSlot = 19;
                    if (listSlot > 25) break;

                    if (listSlot == slot) {
                        mailboxManager.claimMailRecord(player, mail);
                        FoliaScheduler.runLater(plugin, () -> openMailbox(player, currentPage), 5L);
                        break;
                    }
                    listSlot++;
                }
            });
        });
    }
}
