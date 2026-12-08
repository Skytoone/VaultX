package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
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

    private static final Sound LEVELUP_SOUND;
    private static final boolean PDC_AVAILABLE;
    private static final Constructor<?> NAMESPACED_KEY_CTOR;
    private static final Object PDC_STRING_TYPE;
    private static final Method GET_PDC_METHOD;
    private static final Method PDC_SET_METHOD;
    private static final Method PDC_GET_METHOD;

    static {
        Sound s = null;
        try {
            s = Sound.valueOf("ENTITY_PLAYER_LEVELUP");
        } catch (Throwable ignored) {
        }
        LEVELUP_SOUND = s;

        Constructor<?> nkCtor = null;
        Object strType = null;
        Method getPdc = null;
        Method pdcSet = null;
        Method pdcGet = null;
        boolean ok = false;
        try {
            Class<?> nkClass = Class.forName("org.bukkit.NamespacedKey");
            Class<?> pdtClass = Class.forName("org.bukkit.persistence.PersistentDataType");
            Class<?> pdcClass = Class.forName("org.bukkit.persistence.PersistentDataContainer");
            nkCtor = nkClass.getConstructor(Plugin.class, String.class);
            strType = pdtClass.getField("STRING").get(null);
            getPdc = ItemMeta.class.getMethod("getPersistentDataContainer");
            pdcSet = pdcClass.getMethod("set", nkClass, pdtClass, Object.class);
            pdcGet = pdcClass.getMethod("get", nkClass, pdtClass);
            ok = true;
        } catch (Throwable ignored) {
        }
        PDC_AVAILABLE = ok;
        NAMESPACED_KEY_CTOR = nkCtor;
        PDC_STRING_TYPE = strType;
        GET_PDC_METHOD = getPdc;
        PDC_SET_METHOD = pdcSet;
        PDC_GET_METHOD = pdcGet;
    }

    private final Plugin plugin;
    private final Object pdcKey;
    private final Map<String, GiftRecord> gifts = new ConcurrentHashMap<>();

    public GiftManager(Plugin plugin) {
        this.plugin = plugin;
        Object key = null;
        if (plugin != null && PDC_AVAILABLE) {
            try {
                key = NAMESPACED_KEY_CTOR.newInstance(plugin, "vaultx_gift_id");
            } catch (Throwable ignored) {
            }
        }
        this.pdcKey = key;
        var repo = getRepo();
        if (repo != null) {
            try {
                gifts.putAll(repo.loadAllGifts());
            } catch (Exception ignored) {
            }
        }
    }

    private net.milkbowl.vault.persistence.repository.CommunityEconomyRepository getRepo() {
        var fm = net.milkbowl.vault.redis.LocalFailoverManager.getInstance();
        return fm != null ? fm.getCommunityEconomyRepository() : null;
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
        var repo = getRepo();
        if (repo != null) {
            repo.saveGift(record);
        }
        return record;
    }

    public ItemStack buildGiftItem(GiftRecord record) {
        if (record == null) return null;
        ItemStack item = new ItemStack(Material.CHEST, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Vault.getMessage("commands.gift.item-name", "§d§lVaultX Gift Packet"));
            List<String> lore = new ArrayList<>();
            lore.add(Vault.getMessage("commands.gift.item-lore-value", "§7Value: §e%amount% %currency%")
                    .replace("%amount%", String.format("%.2f", record.amount()))
                    .replace("%currency%", record.currency()));
            lore.add(Vault.getMessage("commands.gift.item-lore-from", "§7From: §f%sender%")
                    .replace("%sender%", record.senderName()));
            if (record.recipientName() != null) {
                lore.add(Vault.getMessage("commands.gift.item-lore-for-exclusive", "§7For: §b%recipient% §8(Exclusive)")
                        .replace("%recipient%", record.recipientName()));
            } else {
                lore.add(Vault.getMessage("commands.gift.item-lore-for-anyone", "§7For: §aAnyone"));
            }
            lore.add(Vault.getMessage("commands.gift.item-lore-note", "§7Note: §o%note%")
                    .replace("%note%", record.note()));
            lore.add(Vault.getMessage("commands.gift.item-lore-open", "§eRight-click to open!"));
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
        if (pdcKey == null || !PDC_AVAILABLE) return;
        try {
            Object pdc = GET_PDC_METHOD.invoke(meta);
            PDC_SET_METHOD.invoke(pdc, pdcKey, PDC_STRING_TYPE, giftId);
        } catch (Throwable ignored) {
        }
    }

    private String readPdcGiftId(ItemMeta meta) {
        if (pdcKey == null || !PDC_AVAILABLE) return null;
        try {
            Object pdc = GET_PDC_METHOD.invoke(meta);
            Object val = PDC_GET_METHOD.invoke(pdc, pdcKey, PDC_STRING_TYPE);
            return val instanceof String s && !s.isBlank() ? s : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public String extractGiftId(ItemStack item) {
        if (item == null || item.getType() != Material.CHEST || !item.hasItemMeta()) return null;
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
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.gift.claim-invalid", "Gift already claimed or invalid"));
        }
        if (record.recipientUuid() != null && !record.recipientUuid().equals(opener.getUniqueId())) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.gift.claim-exclusive-error", "This nominative gift is reserved for %player%")
                            .replace("%player%", record.recipientName() != null ? record.recipientName() : "another player"));
        }
        if (!gifts.remove(giftId, record)) {
            return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE,
                    Vault.getMessage("commands.gift.claim-already", "Gift already claimed"));
        }

        EconomyResponse dRes = "default".equals(record.currency())
                ? economy.depositPlayer(opener, record.amount())
                : economy.depositCurrencyPlayer(opener, record.currency(), record.amount());
        if (!dRes.transactionSuccess()) {
            gifts.putIfAbsent(giftId, record);
            return dRes;
        }
        var repo = getRepo();
        if (repo != null) {
            repo.deleteGift(giftId);
        }
        return new EconomyResponse(record.amount(), dRes.balance, EconomyResponse.ResponseType.SUCCESS, record.note());
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (gifts.isEmpty()) {
            return;
        }
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null || item.getType() != Material.CHEST) {
            return;
        }
        String giftId = extractGiftId(item);
        if (giftId == null) {
            return;
        }
        event.setCancelled(true);

        Player player = event.getPlayer();
        MultiCurrencyEconomy econ = Vault.getPrimaryEconomy();
        if (econ == null) {
            player.sendMessage(Vault.getMessage("general.economy-not-found", "§cEconomy service is unavailable."));
            return;
        }

        GiftRecord preview = gifts.get(giftId);
        String currency = preview != null ? preview.currency() : "default";
        EconomyResponse res = claimGift(player, giftId, econ);
        if (res.transactionSuccess()) {
            if (item.getAmount() > 1) {
                item.setAmount(item.getAmount() - 1);
            } else {
                item.setAmount(0);
            }
            player.sendMessage(Vault.getMessage("commands.gift.claimed", "§d[VaultX Gift] §aYou opened a gift worth §e%amount% %currency%§a! §7(%note%)")
                    .replace("%amount%", String.format("%.2f", res.amount))
                    .replace("%currency%", currency)
                    .replace("%note%", res.errorMessage != null ? res.errorMessage : ""));
            if (LEVELUP_SOUND != null) {
                try {
                    player.playSound(player.getLocation(), LEVELUP_SOUND, 1.0f, 1.4f);
                } catch (Throwable ignored) {
                }
            }
        } else {
            player.sendMessage("§c[VaultX Gift] " + res.errorMessage);
        }
    }

    public GiftRecord getGift(String giftId) {
        return giftId == null ? null : gifts.get(giftId);
    }

    public void clear() {
        gifts.clear();
    }
}
