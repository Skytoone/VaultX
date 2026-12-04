package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages nominative & open physical gift packets (/gift).
 * Supports right-clicking the gift item to claim its currency reward with sound & visual feedback.
 */
public class GiftManager implements Listener {

    public record GiftRecord(
            String giftId,
            UUID senderUuid,
            String senderName,
            UUID recipientUuid,
            String recipientName,
            String currency,
            double amount,
            String note,
            long createdAtMs
    ) {}

    private final Plugin plugin;
    private final Map<String, GiftRecord> gifts = new ConcurrentHashMap<>();

    public GiftManager(Plugin plugin) {
        this.plugin = plugin;
    }

    public GiftRecord createGiftRecord(OfflinePlayer sender, OfflinePlayer recipientOrNull, String currency,
                                         double amount, String note, MultiCurrencyEconomy economy) {
        if (sender == null || economy == null || Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return null;
        }
        String curr = (currency == null || currency.isBlank()) ? "default" : currency.toLowerCase();
        EconomyResponse wRes = "default".equals(curr)
                ? economy.withdrawPlayer(sender, amount)
                : economy.withdrawCurrencyPlayer(sender, curr, amount);
        if (!wRes.transactionSuccess()) {
            return null;
        }

        String id = UUID.randomUUID().toString().substring(0, 8);
        GiftRecord record = new GiftRecord(
                id,
                sender.getUniqueId(),
                sender.getName() != null ? sender.getName() : "Server",
                recipientOrNull != null ? recipientOrNull.getUniqueId() : null,
                recipientOrNull != null ? recipientOrNull.getName() : null,
                curr,
                amount,
                (note == null || note.isBlank()) ? "Enjoy your gift!" : note.trim(),
                System.currentTimeMillis()
        );
        gifts.put(id, record);
        return record;
    }

    public ItemStack buildGiftItem(GiftRecord record) {
        if (record == null) return null;
        ItemStack item = new ItemStack(Material.CHEST, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName("§d§lVaultX Gift Packet");
            List<String> lore = new ArrayList<>();
            lore.add("§7Value: §e" + String.format("%.2f %s", record.amount(), record.currency()));
            lore.add("§7From: §f" + record.senderName());
            if (record.recipientName() != null) {
                lore.add("§7For: §b" + record.recipientName() + " §8(Exclusive)");
            } else {
                lore.add("§7For: §aAnyone");
            }
            lore.add("§7Note: §o" + record.note());
            lore.add("§eRight-click to open!");
            lore.add("§8Gift-ID: " + record.giftId());
            meta.setLore(lore);
            if (plugin != null) {
                writePdcGiftId(meta, record.giftId());
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    private void writePdcGiftId(ItemMeta meta, String giftId) {
        try {
            Class<?> nkClass = Class.forName("org.bukkit.NamespacedKey");
            Class<?> pdtClass = Class.forName("org.bukkit.persistence.PersistentDataType");
            Class<?> pdcClass = Class.forName("org.bukkit.persistence.PersistentDataContainer");
            Object key = nkClass.getConstructor(Plugin.class, String.class).newInstance(plugin, "vaultx_gift_id");
            Object stringType = pdtClass.getField("STRING").get(null);
            Object pdc = meta.getClass().getMethod("getPersistentDataContainer").invoke(meta);
            pdcClass.getMethod("set", nkClass, pdtClass, Object.class).invoke(pdc, key, stringType, giftId);
        } catch (Throwable ignored) {
        }
    }

    private String readPdcGiftId(ItemMeta meta) {
        if (plugin == null) return null;
        try {
            Class<?> nkClass = Class.forName("org.bukkit.NamespacedKey");
            Class<?> pdtClass = Class.forName("org.bukkit.persistence.PersistentDataType");
            Class<?> pdcClass = Class.forName("org.bukkit.persistence.PersistentDataContainer");
            Object key = nkClass.getConstructor(Plugin.class, String.class).newInstance(plugin, "vaultx_gift_id");
            Object stringType = pdtClass.getField("STRING").get(null);
            Object pdc = meta.getClass().getMethod("getPersistentDataContainer").invoke(meta);
            Object val = pdcClass.getMethod("get", nkClass, pdtClass).invoke(pdc, key, stringType);
            return val instanceof String s && !s.isBlank() ? s : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public String extractGiftId(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        String pdcId = readPdcGiftId(meta);
        if (pdcId != null) {
            return pdcId;
        }
        List<String> lore = meta.getLore();
        if (lore != null) {
            for (String line : lore) {
                if (line != null && line.contains("Gift-ID: ")) {
                    return line.substring(line.indexOf("Gift-ID: ") + 9).trim();
                }
            }
        }
        return null;
    }

    public EconomyResponse claimGift(OfflinePlayer opener, String giftId, MultiCurrencyEconomy economy) {
        if (opener == null || giftId == null || economy == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid gift");
        }
        GiftRecord record = gifts.get(giftId);
        if (record == null) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Gift already claimed or invalid");
        }
        if (record.recipientUuid() != null && !record.recipientUuid().equals(opener.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    "This nominative gift is reserved for " + (record.recipientName() != null ? record.recipientName() : "another player"));
        }
        if (!gifts.remove(giftId, record)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Gift already claimed");
        }

        EconomyResponse dRes = "default".equals(record.currency())
                ? economy.depositPlayer(opener, record.amount())
                : economy.depositCurrencyPlayer(opener, record.currency(), record.amount());
        if (!dRes.transactionSuccess()) {
            gifts.putIfAbsent(giftId, record);
            return dRes;
        }
        return new EconomyResponse(record.amount(), dRes.balance, EconomyResponse.ResponseType.SUCCESS, record.note());
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        String giftId = extractGiftId(item);
        if (giftId == null) {
            return;
        }
        event.setCancelled(true);

        Player player = event.getPlayer();
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (econ == null) {
            player.sendMessage("§cEconomy service is unavailable.");
            return;
        }

        EconomyResponse res = claimGift(player, giftId, econ);
        if (res.transactionSuccess()) {
            if (item.getAmount() > 1) {
                item.setAmount(item.getAmount() - 1);
            } else {
                item.setAmount(0);
            }
            player.sendMessage("§d[VaultX Gift] §aYou opened a gift worth §e" + String.format("%.2f", res.amount) + "§a! §7(" + res.errorMessage + ")");
            try {
                player.playSound(player.getLocation(), org.bukkit.Sound.valueOf("ENTITY_PLAYER_LEVELUP"), 1.0f, 1.4f);
            } catch (Throwable ignored) {
            }
        } else {
            player.sendMessage("§c[VaultX Gift] " + res.errorMessage);
        }
    }

    public GiftRecord getGift(String giftId) {
        return giftId == null ? null : gifts.get(giftId);
    }
}
