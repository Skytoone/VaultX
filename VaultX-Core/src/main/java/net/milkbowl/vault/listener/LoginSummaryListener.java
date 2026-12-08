package net.milkbowl.vault.listener;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.bootstrap.ServiceRegistry;
import net.milkbowl.vault.economy.VaultStakingAPI;
import net.milkbowl.vault.util.FoliaScheduler;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Displays a concise financial summary to players shortly after login when they have
 * pending invoices, mailbox payments, matured stakes, or active loans.
 */
public class LoginSummaryListener implements Listener {

    private final Plugin plugin;
    private final ServiceRegistry registry;

    public LoginSummaryListener(Plugin plugin, ServiceRegistry registry) {
        this.plugin = plugin;
        this.registry = registry;
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (plugin == null || registry == null) return;
        if (!plugin.getConfig().getBoolean("economy.login-summary", true)) return;

        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        FoliaScheduler.runLaterAsync(plugin, () -> {
            if (!player.isOnline()) return;

            List<String> lines = new ArrayList<>();

            if (registry.getMailboxManager() != null) {
                int mailCount = registry.getMailboxManager().getPendingMail(uuid).size();
                if (mailCount > 0) {
                    lines.add(Vault.getMessage("login-summary.mailbox",
                                    "§e• §fMailbox: §a%count% §7pending offline payment(s) (§e/mailbox§7)")
                            .replace("%count%", String.valueOf(mailCount)));
                }
            }

            if (registry.getInvoiceManager() != null) {
                int invCount = registry.getInvoiceManager().getPendingInvoices(uuid).size();
                if (invCount > 0) {
                    lines.add(Vault.getMessage("login-summary.invoices",
                                    "§e• §fInvoices: §c%count% §7pending payment request(s) (§e/invoice list§7)")
                            .replace("%count%", String.valueOf(invCount)));
                }
            }

            if (registry.getStakingManager() != null) {
                try {
                    List<VaultStakingAPI.StakeDeposit> stakes = registry.getStakingManager().getActiveStakesAsync(player).join();
                    long now = System.currentTimeMillis();
                    long matured = stakes.stream()
                            .filter(s -> !s.isClaimed() && now >= s.stakedAtMs() + s.lockPeriodMs())
                            .count();
                    if (matured > 0) {
                        lines.add(Vault.getMessage("login-summary.staking",
                                        "§e• §fStaking: §a%count% §7matured deposit(s) ready to claim (§e/staking§7)")
                                .replace("%count%", String.valueOf(matured)));
                    }
                } catch (Throwable ignored) {
                }
            }

            if (registry.getFailoverManager() != null) {
                try {
                    var loans = registry.getFailoverManager().getLoansForPlayer(uuid);
                    long activeLoans = loans.stream().filter(l -> "ACTIVE".equalsIgnoreCase(l.status)).count();
                    if (activeLoans > 0) {
                        lines.add(Vault.getMessage("login-summary.loans",
                                        "§e• §fLoans: §6%count% §7active loan(s) (§e/loan§7)")
                                .replace("%count%", String.valueOf(activeLoans)));
                    }
                } catch (Throwable ignored) {
                }
            }

            if (lines.isEmpty()) return;

            FoliaScheduler.runEntitySync(plugin, player, () -> {
                if (!player.isOnline()) return;
                player.sendMessage(Vault.getMessage("login-summary.header", "§6§m───────§r §6§lVaultX Financial Summary §6§m───────"));
                for (String line : lines) {
                    player.sendMessage(line);
                }
                player.sendMessage(Vault.getMessage("login-summary.footer", "§6§m────────────────────────────────────"));
            });
        }, 60L);
    }
}
