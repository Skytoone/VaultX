package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.model.MailRecord;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.List;
import java.util.UUID;

public class MailboxManager implements Listener {

    private final Plugin plugin;

    private final java.util.Set<Integer> claimingMailIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public MailboxManager(Plugin plugin) {
        this.plugin = plugin;
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    /**
     * Send an offline payment to a player's mailbox.
     * Falls back to direct deposit if mailbox is disabled or full so paid funds are never lost.
     */
    public void sendOfflineMail(UUID receiverUuid, String senderName, String message, double amount, String currency) {
        if (receiverUuid == null) {
            return;
        }
        String safeCurrency = (currency == null || currency.trim().isEmpty()) ? "default" : currency.trim().toLowerCase();
        if (!plugin.getConfig().getBoolean("mailbox.enabled", true)) {
            if (amount > 0.0) {
                depositDirectlyFallback(receiverUuid, amount, safeCurrency);
            }
            return;
        }
        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) {
                if (amount > 0.0) {
                    depositDirectlyFallback(receiverUuid, amount, safeCurrency);
                }
                return;
            }
            int maxMessages = plugin.getConfig().getInt("mailbox.max-messages-per-player", 50);
            List<MailRecord> existing = fm.getPendingMail(receiverUuid);
            if (maxMessages > 0 && existing != null && existing.size() >= maxMessages) {
                plugin.getLogger().warning("[VaultX Mailbox] Mailbox full for " + receiverUuid + " (" + maxMessages + "); falling back to direct deposit.");
                if (amount > 0.0) {
                    depositDirectlyFallback(receiverUuid, amount, safeCurrency);
                }
                return;
            }
            fm.addMail(receiverUuid, senderName, message, amount, safeCurrency);
            if (Vault.getDiscordManager() != null) {
                String receiverName = net.milkbowl.vault.util.UUIDCache.getName(receiverUuid);
                String webhookTemplate = Vault.getMessage("discord.webhook-mailbox", ":inbox_tray: **Offline Payment Received**\nUser **%receiver%** received **%amount%** from **%sender%**!");
                String content = webhookTemplate
                        .replace("%receiver%", receiverName != null ? receiverName : "Player")
                        .replace("%sender%", senderName != null ? senderName : "System")
                        .replace("%amount%", String.format("%.2f %s", amount, safeCurrency));
                Vault.getDiscordManager().sendWebhook("mailbox", content);
            }
        });
    }

    private void depositDirectlyFallback(UUID receiverUuid, double amount, String currency) {
        net.milkbowl.vault.util.FoliaScheduler.runSync(plugin, () -> {
            RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
            if (rsp == null) return;
            Economy econ = rsp.getProvider();
            org.bukkit.OfflinePlayer target = Bukkit.getOfflinePlayer(receiverUuid);
            if ("default".equalsIgnoreCase(currency)) {
                econ.depositPlayer(target, amount);
            } else if (econ instanceof MultiCurrencyEconomy mc) {
                mc.depositCurrencyPlayer(target, currency, amount);
            }
        });
    }

    /**
     * Get all pending mail for a player.
     * Must be called asynchronously or handles internally.
     */
    public List<MailRecord> getPendingMail(UUID uuid) {
        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        return fm != null ? fm.getPendingMail(uuid) : java.util.Collections.emptyList();
    }

    /**
     * Claim a specific mail record for a player.
     */
    public boolean claimMailRecord(Player player, MailRecord record) {
        if (record == null || player == null) return false;
        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) return false;
        if (!claimingMailIds.add(record.id)) {
            return false;
        }

        try {
            // Atomically claim in database FIRST to prevent cross-server / crash duplication
            if (!fm.claimMailAtomic(record.id)) {
                return false;
            }
            return depositClaimedMailSync(player, record, fm, false);
        } finally {
            claimingMailIds.remove(record.id);
        }
    }

    /**
     * Asynchronously reserves a mail record in SQL before depositing on the player entity thread.
     */
    public void claimMailRecordAsync(Player player, MailRecord record, Runnable onCompleteSync) {
        if (record == null || player == null) return;
        net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) return;
        if (!claimingMailIds.add(record.id)) {
            return;
        }
        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            boolean handedToSync = false;
            try {
                if (!fm.claimMailAtomic(record.id)) {
                    return;
                }
                handedToSync = true;
                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                    boolean rollbackAsync = false;
                    try {
                        if (!player.isOnline()) {
                            rollbackAsync = true;
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                try {
                                    fm.unclaimMail(record.id);
                                } finally {
                                    claimingMailIds.remove(record.id);
                                }
                            });
                            return;
                        }
                        boolean success = depositClaimedMailSync(player, record, fm, true);
                        if (!success) {
                            rollbackAsync = true;
                            net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                try {
                                    fm.unclaimMail(record.id);
                                } finally {
                                    claimingMailIds.remove(record.id);
                                }
                            });
                        }
                        if (onCompleteSync != null) {
                            onCompleteSync.run();
                        }
                    } finally {
                        if (!rollbackAsync) {
                            claimingMailIds.remove(record.id);
                        }
                    }
                });
            } finally {
                if (!handedToSync) {
                    claimingMailIds.remove(record.id);
                }
            }
        });
    }

    private boolean depositClaimedMailSync(Player player, MailRecord record, net.milkbowl.vault.redis.LocalFailoverManager fm, boolean deferUnclaim) {
        String currency = record.currency != null ? record.currency.toLowerCase() : "default";
        double amount = record.amount;

        if (amount <= 0.0 || Double.isNaN(amount) || Double.isInfinite(amount)) {
            player.sendMessage(Vault.getMessage("commands.mailbox.dismissed-info",
                    "&a&l[Mailbox] &7Message from &f%sender% &7marked as read.")
                    .replace("%sender%", record.senderName != null ? record.senderName : "System"));
            playSoundSafe(player, 1.0f, 1.0f, "ENTITY_EXPERIENCE_ORB_PICKUP", "ORB_PICKUP");
            return true;
        }

        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (rsp == null) {
            if (!deferUnclaim) fm.unclaimMail(record.id);
            return false;
        }
        Economy econ = rsp.getProvider();

        EconomyResponse response;
        if (currency.equals("default")) {
            response = econ.depositPlayer(player, amount);
        } else if (econ instanceof MultiCurrencyEconomy mc) {
            response = mc.depositCurrencyPlayer(player, currency, amount);
        } else {
            if (!deferUnclaim) fm.unclaimMail(record.id);
            player.sendMessage(Vault.getMessage("commands.mailbox.no-multicurrency", "&c&l[Mailbox] &cCannot claim this currency as multi-currency is not supported."));
            return false;
        }

        if (response != null && response.transactionSuccess()) {
            player.sendMessage(Vault.getMessage("commands.mailbox.claimed-one", "&a&l[Mailbox] &aYou claimed &e%amount% &7(%currency%) &asent by &f%sender%&a.")
                    .replace("%amount%", econ.format(amount))
                    .replace("%currency%", currency.toUpperCase())
                    .replace("%sender%", record.senderName != null ? record.senderName : "System"));
            playSoundSafe(player, 1.0f, 1.0f, "ENTITY_EXPERIENCE_ORB_PICKUP", "ORB_PICKUP");
            return true;
        } else {
            if (!deferUnclaim) fm.unclaimMail(record.id);
            player.sendMessage(Vault.getMessage("commands.mailbox.claim-failed", "&c&l[Mailbox] &cClaim deposit failed: %error%")
                    .replace("%error%", response != null && response.errorMessage != null ? response.errorMessage : "Unknown error"));
            return false;
        }
    }

    /**
     * Claim all pending mail for a player (reserves rows in async thread before depositing on entity thread).
     */
    public void claimAllMail(Player player) {
        if (player == null) return;
        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            net.milkbowl.vault.redis.LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) return;
            List<MailRecord> pending = getPendingMail(player.getUniqueId());
            if (pending.isEmpty()) {
                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                    if (player.isOnline()) {
                        player.sendMessage(Vault.getMessage("commands.mailbox.empty-box", "&c&l[Mailbox] &cYou have no pending messages."));
                    }
                });
                return;
            }

            List<MailRecord> reserved = new java.util.ArrayList<>(pending.size());
            for (MailRecord record : pending) {
                if (claimingMailIds.add(record.id)) {
                    if (fm.claimMailAtomic(record.id)) {
                        reserved.add(record);
                    } else {
                        claimingMailIds.remove(record.id);
                    }
                }
            }
            if (reserved.isEmpty()) {
                return;
            }

            net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                List<Integer> toUnclaim = new java.util.ArrayList<>();
                try {
                    if (!player.isOnline()) {
                        for (MailRecord rec : reserved) {
                            toUnclaim.add(rec.id);
                        }
                        return;
                    }
                    int count = 0;
                    for (MailRecord record : reserved) {
                        if (depositClaimedMailSync(player, record, fm, true)) {
                            count++;
                        } else {
                            toUnclaim.add(record.id);
                        }
                    }
                    if (count > 0) {
                        player.sendMessage(Vault.getMessage("commands.mailbox.claimed-all", "&a&l[Mailbox] &aSuccessfully claimed &e%count% &atransaction(s)!")
                                .replace("%count%", String.valueOf(count)));
                    }
                } finally {
                    if (!toUnclaim.isEmpty()) {
                        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                            try {
                                for (int id : toUnclaim) {
                                    fm.unclaimMail(id);
                                }
                            } finally {
                                for (MailRecord rec : reserved) {
                                    claimingMailIds.remove(rec.id);
                                }
                            }
                        });
                    } else {
                        for (MailRecord rec : reserved) {
                            claimingMailIds.remove(rec.id);
                        }
                    }
                }
            });
        });
    }

    @EventHandler
    @SuppressWarnings("deprecation")
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        // Check for pending mail asynchronously
        net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
            List<MailRecord> pending = getPendingMail(uuid);
            if (!pending.isEmpty()) {
                // Schedule reminder 2 seconds after join on entity thread
                net.milkbowl.vault.util.FoliaScheduler.runLaterAsync(plugin, () -> {
                    net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                        if (player.isOnline()) {
                            // Title Notification
                            try {
                                try {
                                    java.lang.reflect.Method sendTitleMethod = player.getClass().getMethod("sendTitle",
                                            String.class, String.class, int.class, int.class, int.class);
                                    sendTitleMethod.invoke(player,
                                            Vault.getMessage("commands.mailbox.title-mailbox", "&d&lMailbox"),
                                            Vault.getMessage("commands.mailbox.title-subtitle", "&fYou have &e%count% &fpending payment(s)!").replace("%count%", String.valueOf(pending.size())),
                                            10, 40, 10);
                                } catch (NoSuchMethodException e) {
                                    player.sendTitle(
                                            Vault.getMessage("commands.mailbox.title-mailbox", "&d&lMailbox"),
                                            Vault.getMessage("commands.mailbox.title-subtitle", "&fYou have &e%count% &fpending payment(s)!").replace("%count%", String.valueOf(pending.size())));
                                }
                                playSoundSafe(player, 1.0f, 1.5f, "BLOCK_NOTE_BLOCK_PLING", "NOTE_PLING", "NOTE_PIANO");
                            } catch (Throwable t) {
                                // Backward compatibility support for older Spigot versions
                                player.sendMessage(Vault.getMessage("commands.mailbox.chat-pending", "§d§l[Mailbox] §fYou have §e%count% §funclaimed transaction(s).")
                                        .replace("%count%", String.valueOf(pending.size())));
                            }

                            // Chat Notification
                            player.sendMessage("");
                            player.sendMessage(Vault.getMessage("commands.mailbox.chat-header", "§d§l📬 Economic Mailbox 📬"));
                            player.sendMessage(Vault.getMessage("commands.mailbox.chat-offline", "§7You were offline during some transactions."));
                            player.sendMessage(Vault.getMessage("commands.mailbox.chat-pending", "§fYou have §e%count% §funclaimed transaction(s).").replace("%count%", String.valueOf(pending.size())));
                            player.sendMessage(Vault.getMessage("commands.mailbox.chat-info", "§fType §e/vx mailbox §fto open your mailbox and claim your funds!"));
                            player.sendMessage("");
                        }
                    });
                }, 40L);
            }
        });
    }

    private void playSoundSafe(Player player, float volume, float pitch, String... names) {
        if (player == null)
            return;
        for (String name : names) {
            try {
                Sound sound = Sound.valueOf(name);
                player.playSound(player.getLocation(), sound, volume, pitch);
                return;
            } catch (IllegalArgumentException ignored) {
            }
        }
    }
}

