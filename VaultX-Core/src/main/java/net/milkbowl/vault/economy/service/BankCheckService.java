package net.milkbowl.vault.economy.service;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.VaultCheckAPI;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.model.LocalCheckRecord;
import net.milkbowl.vault.util.UUIDCache;

/**
 * Service encapsulating secure, database-backed bank check creation, PDC/lore tagging,
 * details lookup, and atomic redemption.
 */
public class BankCheckService implements VaultCheckAPI {

    private static final String PDC_KEY_NAME = "vaultx_check_id";

    // Cached reflection handles for 1.14+ PersistentDataContainer (remains 1.8-compatible)
    private static final boolean PDC_SUPPORTED;
    private static final Constructor<?> NAMESPACED_KEY_CTOR;
    private static final Method GET_PDC_METHOD;
    private static final Method PDC_SET_METHOD;
    private static final Method PDC_GET_METHOD;
    private static final Object STRING_DATA_TYPE;

    static {
        boolean supported = false;
        Constructor<?> keyCtor = null;
        Method getPdc = null;
        Method pdcSet = null;
        Method pdcGet = null;
        Object stringType = null;
        try {
            Class<?> nsKeyClass = Class.forName("org.bukkit.NamespacedKey");
            Class<?> pdcClass = Class.forName("org.bukkit.persistence.PersistentDataContainer");
            Class<?> pdtClass = Class.forName("org.bukkit.persistence.PersistentDataType");
            keyCtor = nsKeyClass.getConstructor(Plugin.class, String.class);
            getPdc = ItemMeta.class.getMethod("getPersistentDataContainer");
            pdcSet = pdcClass.getMethod("set", nsKeyClass, pdtClass, Object.class);
            pdcGet = pdcClass.getMethod("get", nsKeyClass, pdtClass);
            Field stringField = pdtClass.getField("STRING");
            stringType = stringField.get(null);
            supported = true;
        } catch (Throwable ignored) {
        }
        PDC_SUPPORTED = supported;
        NAMESPACED_KEY_CTOR = keyCtor;
        GET_PDC_METHOD = getPdc;
        PDC_SET_METHOD = pdcSet;
        PDC_GET_METHOD = pdcGet;
        STRING_DATA_TYPE = stringType;
    }

    private final Plugin plugin;
    private final ExecutorService asyncExecutor;
    private final MultiCurrencyEconomy economy;

    public BankCheckService(Plugin plugin, ExecutorService asyncExecutor, MultiCurrencyEconomy economy) {
        this.plugin = plugin;
        this.asyncExecutor = asyncExecutor;
        this.economy = economy;
    }

    public static void writeCheckIdToPdc(Plugin plugin, ItemMeta meta, String checkId) {
        if (!PDC_SUPPORTED || plugin == null || meta == null || checkId == null) return;
        try {
            Object key = NAMESPACED_KEY_CTOR.newInstance(plugin, PDC_KEY_NAME);
            Object pdc = GET_PDC_METHOD.invoke(meta);
            PDC_SET_METHOD.invoke(pdc, key, STRING_DATA_TYPE, checkId);
        } catch (Throwable ignored) {
        }
    }

    public static String readCheckIdFromPdc(Plugin plugin, ItemMeta meta) {
        if (!PDC_SUPPORTED || plugin == null || meta == null) return null;
        try {
            Object key = NAMESPACED_KEY_CTOR.newInstance(plugin, PDC_KEY_NAME);
            Object pdc = GET_PDC_METHOD.invoke(meta);
            Object val = PDC_GET_METHOD.invoke(pdc, key, STRING_DATA_TYPE);
            return val instanceof String s && !s.isEmpty() ? s : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String extractCheckId(Plugin plugin, ItemStack item) {
        if (item == null || item.getType() != Material.PAPER || !item.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;

        // 1. Tamper-proof PersistentDataContainer (MC 1.14+)
        String pdcId = readCheckIdFromPdc(plugin, meta);
        if (pdcId != null) {
            return pdcId;
        }

        // 2. Legacy lore fallback (MC 1.8-1.13 & pre-existing checks)
        if (!meta.hasDisplayName() || !meta.hasLore()) return null;
        String displayName = meta.getDisplayName();
        boolean validTitle = displayName.equals("§6§lEconomic Check")
                || displayName.equals("§6§lChèque Économique")
                || displayName.startsWith("§6§lBank Check");
        if (!validTitle) return null;

        List<String> lore = meta.getLore();
        if (lore != null) {
            for (String line : lore) {
                String stripped = ChatColor.stripColor(line);
                if (stripped != null && stripped.startsWith("ID: ")) {
                    String id = stripped.substring(4).trim();
                    if (!id.isEmpty()) return id;
                }
            }
        }
        return null;
    }

    @Override
    public CompletableFuture<ItemStack> createCheckAsync(OfflinePlayer issuer, String currency, double amount) {
        if (!plugin.getConfig().getBoolean("checks.enabled", true)) {
            return CompletableFuture.completedFuture(null);
        }
        if (Double.isNaN(amount) || Double.isInfinite(amount) || amount <= 0) {
            return CompletableFuture.completedFuture(null);
        }
        final String curr = (currency == null || currency.isEmpty()) ? "default" : currency.toLowerCase();
        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) {
                return null;
            }

            // Withdraw funds from issuer so checks cannot mint free money
            if (issuer != null) {
                EconomyResponse wRes = "default".equals(curr)
                        ? economy.withdrawPlayer(issuer, amount)
                        : economy.withdrawCurrencyPlayer(issuer, curr, amount);
                if (wRes == null || !wRes.transactionSuccess()) {
                    return null;
                }
            }

            String checkId = UUID.randomUUID().toString();
            UUID creatorUuid = issuer != null ? issuer.getUniqueId() : new UUID(0L, 0L);
            fm.saveCheck(checkId, amount, curr, creatorUuid);
            fireCheckEvent(issuer, checkId, amount, curr, net.milkbowl.vault.economy.events.VaultCheckEvent.Action.ISSUED);

            ItemStack check = new ItemStack(Material.PAPER, 1);
            ItemMeta meta = check.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(Vault.getMessage("checks.item-title", "&6&lEconomic Check"));
                List<String> lore = new ArrayList<>();
                String displayVal = "default".equals(curr)
                        ? economy.format(amount)
                        : String.format("%.2f %s", amount, curr);
                lore.add(Vault.getMessage("checks.item-lore-value", "&7Value: &e%amount%").replace("%amount%", displayVal));
                lore.add(Vault.getMessage("checks.item-lore-signer", "&7Signed by: &f%signer%")
                        .replace("%signer%", issuer != null && issuer.getName() != null ? issuer.getName() : "Server Bank"));
                lore.add("§7Currency: §e" + curr);
                lore.add(Vault.getMessage("checks.item-lore-network", "&7Network: &d&lVaultX Verified Check"));
                lore.add("§8ID: " + checkId);
                meta.setLore(lore);
                writeCheckIdToPdc(plugin, meta, checkId);
                check.setItemMeta(meta);
            }
            return check;
        }, asyncExecutor);
    }

    @Override
    public boolean isCheck(ItemStack item) {
        if (!plugin.getConfig().getBoolean("checks.enabled", true)) {
            return false;
        }
        return extractCheckId(plugin, item) != null;
    }

    @Override
    public VaultCheckAPI.CheckDetails getCheckDetails(ItemStack item) {
        if (!plugin.getConfig().getBoolean("checks.enabled", true)) {
            return null;
        }
        String checkId = extractCheckId(plugin, item);
        if (checkId == null) {
            return null;
        }
        LocalFailoverManager fm = Vault.getFailoverManager();
        if (fm == null) {
            return null;
        }
        LocalCheckRecord record = fm.getCheck(checkId);
        if (record == null) {
            return null;
        }
        String issuerName = record.creatorUuid != null ? UUIDCache.getName(record.creatorUuid) : "Server Bank";
        if (issuerName == null || issuerName.isEmpty()) {
            issuerName = "Server Bank";
        }
        return new VaultCheckAPI.CheckDetails(
                record.id,
                issuerName,
                record.currency,
                record.amount,
                record.createdAt
        );
    }

    @Override
    public CompletableFuture<EconomyResponse> redeemCheckAsync(OfflinePlayer player, ItemStack item) {
        if (!plugin.getConfig().getBoolean("checks.enabled", true)) {
            return CompletableFuture.completedFuture(new EconomyResponse(0, 0,
                    EconomyResponse.ResponseType.FAILURE, "Checks feature is disabled in config.yml"));
        }
        if (player == null || item == null) {
            return CompletableFuture.completedFuture(
                    new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid player or check item"));
        }
        String checkId = extractCheckId(plugin, item);
        if (checkId == null) {
            return CompletableFuture.completedFuture(
                    new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Invalid bank check"));
        }

        return CompletableFuture.supplyAsync(() -> {
            LocalFailoverManager fm = Vault.getFailoverManager();
            if (fm == null) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Database unavailable");
            }
            LocalCheckRecord check = fm.getCheck(checkId);
            if (check == null || !"ACTIVE".equalsIgnoreCase(check.status)) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Check is invalid or already redeemed");
            }

            int expDays = plugin.getConfig().getInt("checks.expiration-days", 30);
            if (expDays > 0 && check.createdAt > 0 && System.currentTimeMillis() > (check.createdAt + expDays * 86400000L)) {
                fm.updateCheckStatus(checkId, "EXPIRED");
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Check has expired");
            }

            // Atomically claim the check in DB to prevent concurrent/multi-server double-spend
            if (!fm.claimCheckAtomic(checkId)) {
                return new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Check has already been redeemed");
            }

            EconomyResponse depRes = "default".equalsIgnoreCase(check.currency)
                    ? economy.depositPlayer(player, check.amount)
                    : economy.depositCurrencyPlayer(player, check.currency, check.amount);

            if (depRes == null || !depRes.transactionSuccess()) {
                // Revert check status if deposit failed
                fm.updateCheckStatus(checkId, "ACTIVE");
                return depRes != null ? depRes
                        : new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Deposit failed");
            }

            // Consume 1 check from the passed ItemStack
            if (item.getAmount() > 1) {
                item.setAmount(item.getAmount() - 1);
            } else {
                item.setAmount(0);
            }
            fireCheckEvent(player, checkId, check.amount, check.currency, net.milkbowl.vault.economy.events.VaultCheckEvent.Action.REDEEMED);
            return depRes;
        }, asyncExecutor);
    }

    private void fireCheckEvent(OfflinePlayer actor, String checkId, double amount, String currency,
                                net.milkbowl.vault.economy.events.VaultCheckEvent.Action action) {
        try {
            if (org.bukkit.Bukkit.getServer() != null && org.bukkit.Bukkit.getPluginManager() != null) {
                org.bukkit.Bukkit.getPluginManager().callEvent(
                        new net.milkbowl.vault.economy.events.VaultCheckEvent(actor, checkId, amount, currency, action));
            }
        } catch (Throwable ignored) {
        }
    }
}
