package net.milkbowl.vault.listener;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.MultiCurrencyEconomy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.model.LocalCheckRecord;
import net.milkbowl.vault.util.VaultXVisuals;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class PhysicalEconomyListener implements Listener {

    private final Vault plugin;
    private static final Set<String> CLAIMING_CHECKS = ConcurrentHashMap.newKeySet();

    public static void cleanup() {
        CLAIMING_CHECKS.clear();
    }

    public PhysicalEconomyListener(Vault plugin) {
        this.plugin = plugin;
    }

    private Economy getEconomy() {
        RegisteredServiceProvider<Economy> rsp = Bukkit.getServicesManager().getRegistration(Economy.class);
        return rsp != null ? rsp.getProvider() : null;
    }

    private static boolean isSignMaterial(Material mat) {
        return mat != null && mat.name().contains("SIGN");
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        Action action = event.getAction();
        if (action != Action.RIGHT_CLICK_AIR && action != Action.RIGHT_CLICK_BLOCK) {
            return;
        }
        Player player = event.getPlayer();

        // 1. Check ATM Signs (Main-hand only to prevent double opening)
        if (action == Action.RIGHT_CLICK_BLOCK && plugin.getConfig().getBoolean("atms.enabled", true)) {
            Block block = event.getClickedBlock();
            if (block != null && isSignMaterial(block.getType())) {
                String handName = getEventHandName(event);
                if (!"OFF_HAND".equals(handName) && block.getState() instanceof Sign sign) {
                    if (isATMSign(sign.getLines())) {
                        event.setCancelled(true);
                        double fee = plugin.getConfig().getDouble("atms.transaction-fee", 0.0);
                        if (Vault.getVaultXGUI() == null) {
                            player.sendMessage(Vault.getMessage("commands.menu.gui-not-enabled", "§c§l[VaultX] §cThe GUI menu is not enabled."));
                            return;
                        }
                        if (fee > 0) {
                            Economy econ = getEconomy();
                            if (econ == null || econ.getBalance(player) < fee) {
                                String feeFormatted = econ != null ? econ.format(fee) : String.valueOf(fee);
                                player.sendMessage(Vault.getMessage("atms.insufficient-fee", "§cYou do not have enough funds to pay the ATM fee of §e%fee%§c.")
                                        .replace("%fee%", feeFormatted));
                                return;
                            }
                            EconomyResponse feeRes = econ.withdrawPlayer(player, fee);
                            if (feeRes == null || !feeRes.transactionSuccess()) {
                                player.sendMessage(Vault.getMessage("atms.fee-failed", "§cFailed to deduct ATM fee."));
                                return;
                            }
                            player.sendMessage(Vault.getMessage("atms.fee-deducted", "§7An ATM transaction fee of §e%fee% §7was deducted.")
                                    .replace("%fee%", econ.format(fee)));
                        }
                        Vault.getVaultXGUI().openDashboard(player);
                        return;
                    }
                }
            }
        }

        // 2. Check Check Redemption
        if (plugin.getConfig().getBoolean("checks.enabled", true)) {
            ItemStack item = event.getItem();
            if (item != null && item.getType() == Material.PAPER) {
                String checkId = net.milkbowl.vault.economy.service.BankCheckService.extractCheckId(plugin, item);
                if (checkId != null && !checkId.isEmpty()) {
                    event.setCancelled(true);

                    if (!CLAIMING_CHECKS.add(checkId)) {
                        player.sendMessage(Vault.getMessage("checks.already-processing", "§cThis check is already being processed."));
                        return;
                    }

                    String handName = getEventHandName(event);
                    final String finalCheckId = checkId;
                    final ItemStack itemToRestore = item.clone();
                    itemToRestore.setAmount(1);

                    // Consume 1 item from hand immediately
                    removeOneHandItem(player, handName, item);

                    // Run DB queries asynchronously, but execute the deposit on the entity thread
                    net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                        try {
                            LocalFailoverManager fm = Vault.getFailoverManager();
                            Economy econ = getEconomy();
                            if (fm == null || econ == null) {
                                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                    CLAIMING_CHECKS.remove(finalCheckId);
                                    restoreCheckItem(player, itemToRestore);
                                    if (player.isOnline()) {
                                        player.sendMessage(Vault.getMessage("commands.check.database-error", "§cDatabase communication error."));
                                    }
                                });
                                return;
                            }

                            LocalCheckRecord check = fm.getCheck(finalCheckId);

                            int expDays = plugin.getConfig().getInt("checks.expiration-days", 30);
                            boolean isExpired = expDays > 0 && check != null && check.createdAt > 0 && (System.currentTimeMillis() > (check.createdAt + expDays * 86400000L));

                            if (check == null || !check.status.equalsIgnoreCase("ACTIVE") || isExpired) {
                                if (isExpired) {
                                    fm.updateCheckStatus(finalCheckId, "EXPIRED");
                                }
                                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                    CLAIMING_CHECKS.remove(finalCheckId);
                                    restoreCheckItem(player, itemToRestore);
                                    if (player.isOnline()) {
                                        player.sendMessage(Vault.getMessage("checks.invalid-or-claimed", "§cThis check is no longer valid or has already been claimed."));
                                        VaultXVisuals.playFailureSound(player);
                                    }
                                });
                                return;
                            }

                            // Atomically claim check in database first to prevent cross-server race conditions
                            if (!fm.claimCheckAtomic(finalCheckId)) {
                                net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                    CLAIMING_CHECKS.remove(finalCheckId);
                                    if (player.isOnline()) {
                                        player.sendMessage(Vault.getMessage("checks.invalid-or-claimed", "§cThis check is no longer valid or has already been claimed."));
                                        VaultXVisuals.playFailureSound(player);
                                    }
                                });
                                return;
                            }

                            // Perform deposit on the player entity thread
                            net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                EconomyResponse depRes;
                                if (check.currency.equalsIgnoreCase("default")) {
                                    depRes = econ.depositPlayer(player, check.amount);
                                } else if (econ instanceof MultiCurrencyEconomy) {
                                    depRes = ((MultiCurrencyEconomy) econ).depositCurrencyPlayer(player, check.currency, check.amount);
                                } else {
                                    depRes = new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Currency not supported");
                                }

                                if (depRes.transactionSuccess()) {
                                    final double finalAmount = check.amount;
                                    final String finalCurrency = check.currency;
                                    net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                        UUID creatorUuid = check.creatorUuid;
                                        String creatorName = net.milkbowl.vault.util.UUIDCache.getName(creatorUuid);
                                        if (creatorName == null) creatorName = "Unknown";

                                        fm.savePlayerTransaction(player.getUniqueId(), "DEPOSIT_CHECK", finalCurrency, finalAmount, creatorName);
                                        fm.savePlayerTransaction(creatorUuid, "CLAIMED_CHECK", finalCurrency, finalAmount, player.getName());
                                        if (!creatorUuid.equals(player.getUniqueId())) {
                                            fm.savePlayerTransfer(creatorUuid, player.getUniqueId(), finalCurrency, finalAmount, "CHECK");
                                        }
                                    });

                                    CLAIMING_CHECKS.remove(finalCheckId);
                                    if (player.isOnline()) {
                                        String formatted = econ.format(finalAmount) + (finalCurrency.equalsIgnoreCase("default") ? "" : " (" + finalCurrency.toUpperCase() + ")");
                                        player.sendMessage(Vault.getMessage("checks.claim-success", "§a§l✔ §aYou claimed a check of §e%amount%§a!")
                                                .replace("%amount%", formatted));
                                        VaultXVisuals.sendTransactionNotification(player, finalCurrency, finalAmount, true);
                                    }
                                } else {
                                    // Revert check status if deposit failed
                                    final String errMsg = depRes.errorMessage;
                                    net.milkbowl.vault.util.FoliaScheduler.runAsync(plugin, () -> {
                                        fm.updateCheckStatus(finalCheckId, "ACTIVE");
                                        net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                            CLAIMING_CHECKS.remove(finalCheckId);
                                            restoreCheckItem(player, itemToRestore);
                                            if (player.isOnline()) {
                                                player.sendMessage(Vault.getMessage("commands.check.deposit-failed", "§cDeposit failed: %error%")
                                                        .replace("%error%", errMsg));
                                                VaultXVisuals.playFailureSound(player);
                                            }
                                        });
                                    });
                                }
                            });
                        } catch (Exception e) {
                            net.milkbowl.vault.util.FoliaScheduler.runEntitySync(plugin, player, () -> {
                                CLAIMING_CHECKS.remove(finalCheckId);
                                restoreCheckItem(player, itemToRestore);
                                if (player.isOnline()) {
                                    player.sendMessage(Vault.getMessage("commands.check.database-error", "§cDatabase communication error."));
                                }
                            });
                        }
                    });
                }
            }
        }
    }

    @EventHandler
    public void onSignChange(SignChangeEvent event) {
        if (!plugin.getConfig().getBoolean("atms.enabled", true)) {
            return;
        }
        Player player = event.getPlayer();
        String[] lines = event.getLines();

        if (isATMSign(lines)) {
            if (!player.hasPermission("vault.admin")) {
                player.sendMessage(Vault.getMessage("general.no-permission", "§cYou do not have permission to create an ATM."));
                event.setCancelled(true);
                return;
            }

            // Nicely format the sign lines from language config
            event.setLine(0, Vault.getMessage("atm.sign-line-0", "&6&l[VaultX ATM]"));
            event.setLine(1, Vault.getMessage("atm.sign-line-1", "&7Right-click"));
            event.setLine(2, Vault.getMessage("atm.sign-line-2", "&7to open"));
            event.setLine(3, Vault.getMessage("atm.sign-line-3", "&7the menu"));
            player.sendMessage(Vault.getMessage("atm.created", "§a§l✔ §aAutomatic Teller Machine (ATM) successfully created."));
        }
    }

    private boolean isATMSign(String[] lines) {
        if (lines == null) return false;
        String configuredHeader = plugin.getConfig().getString("atms.sign-header", "[ATM]").trim().toLowerCase();
        for (String line : lines) {
            if (line != null) {
                String stripped = ChatColor.stripColor(line).trim().toLowerCase();
                if (stripped.equals(configuredHeader) || stripped.equals("[vaultx atm]") || stripped.equals("[vx atm]") || stripped.equals("[atm]")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void restoreCheckItem(Player player, ItemStack itemToRestore) {
        if (player == null || !player.isOnline()) {
            return;
        }
        java.util.HashMap<Integer, ItemStack> leftover = player.getInventory().addItem(itemToRestore);
        if (leftover != null && !leftover.isEmpty()) {
            for (ItemStack leftoverItem : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), leftoverItem);
            }
        }
    }

    private static final java.lang.reflect.Method GET_HAND_METHOD;
    private static final java.lang.reflect.Method SET_MAIN_HAND_METHOD;
    private static final java.lang.reflect.Method SET_OFF_HAND_METHOD;

    static {
        java.lang.reflect.Method getHand = null;
        java.lang.reflect.Method setMain = null;
        java.lang.reflect.Method setOff = null;
        try {
            getHand = PlayerInteractEvent.class.getMethod("getHand");
        } catch (Throwable ignored) {}
        try {
            Class<?> invClass = org.bukkit.inventory.PlayerInventory.class;
            setMain = invClass.getMethod("setItemInMainHand", ItemStack.class);
            setOff = invClass.getMethod("setItemInOffHand", ItemStack.class);
        } catch (Throwable ignored) {}
        GET_HAND_METHOD = getHand;
        SET_MAIN_HAND_METHOD = setMain;
        SET_OFF_HAND_METHOD = setOff;
    }

    private String getEventHandName(PlayerInteractEvent event) {
        if (GET_HAND_METHOD != null) {
            try {
                Object res = GET_HAND_METHOD.invoke(event);
                return res != null ? res.toString() : null;
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private void removeOneHandItem(Player player, String handName, ItemStack item) {
        boolean isOffhand = "OFF_HAND".equals(handName);
        int amount = item.getAmount();
        ItemStack targetItem = amount > 1 ? item.clone() : null;
        if (targetItem != null) {
            targetItem.setAmount(amount - 1);
        }

        if (isOffhand && SET_OFF_HAND_METHOD != null) {
            try {
                SET_OFF_HAND_METHOD.invoke(player.getInventory(), targetItem);
                return;
            } catch (Throwable ignored) {}
        }

        if (SET_MAIN_HAND_METHOD != null) {
            try {
                SET_MAIN_HAND_METHOD.invoke(player.getInventory(), targetItem);
                return;
            } catch (Throwable ignored) {}
        }

        player.setItemInHand(targetItem);
    }
}

