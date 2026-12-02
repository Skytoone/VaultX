package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.VaultRollbackAPI;
import net.milkbowl.vault.economy.service.AntiDupeRollbackService;
import net.milkbowl.vault.util.UUIDCache;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Admin command: /vaultx rollback <player> <duration> [currency|all] [--dry-run] [--chain]
 */
public class RollbackSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public RollbackSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "rollback";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("rb");
    }

    @Override
    public String getPermission() {
        return "vault.admin.rollback";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission(getPermission()) && !sender.hasPermission("vault.admin")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        VaultRollbackAPI api = Vault.getRollbackAPI();
        if (api == null) {
            sender.sendMessage("§cRollback module is unavailable.");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§cUsage: /" + label + " rollback <player> <duration> [currency|all] [--dry-run] [--chain]");
            sender.sendMessage("§7Example: /" + label + " rollback Steve 2h --dry-run --chain");
            return true;
        }

        OfflinePlayer target = parent.resolvePlayerFast(args[1]);
        if (target == null || (target.getName() == null && !target.hasPlayedBefore())) {
            sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
            return true;
        }

        long durationMs = AntiDupeRollbackService.parseDurationMillis(args[2]);
        if (durationMs <= 0) {
            sender.sendMessage("§cInvalid duration '§e" + args[2] + "§c'. Use formats like 15m, 2h, 1d, 1h30m.");
            return true;
        }

        String currencyFilter = null;
        boolean dryRun = false;
        boolean includeChain = false;

        for (int i = 3; i < args.length; i++) {
            String token = args[i];
            if (token.equalsIgnoreCase("--dry-run") || token.equalsIgnoreCase("-d") || token.equalsIgnoreCase("dryrun")) {
                dryRun = true;
            } else if (token.equalsIgnoreCase("--chain") || token.equalsIgnoreCase("-c") || token.equalsIgnoreCase("chain")) {
                includeChain = true;
            } else if (!token.startsWith("-") && currencyFilter == null) {
                currencyFilter = token.equalsIgnoreCase("all") ? null : token.toLowerCase(Locale.ROOT);
            }
        }

        final String targetName = target.getName() != null ? target.getName() : args[1];
        final String durationLabel = args[2];
        final boolean finalDryRun = dryRun;
        final boolean finalChain = includeChain;

        sender.sendMessage("§7[VaultX] Analyzing rollback for §e" + targetName + " §7(last §e" + durationLabel + "§7"
                + (finalDryRun ? " §bDRY-RUN" : " §cLIVE")
                + (finalChain ? " §6+CHAIN" : "") + "§7)...");

        api.rollbackPlayerAsync(target.getUniqueId(), durationMs, currencyFilter, finalDryRun, finalChain, sender.getName())
                .thenAccept(result -> parent.runSync(() -> {
                    sender.sendMessage("§8§m--------------------------------------------------");
                    sender.sendMessage((finalDryRun ? "§b§lVaultX Rollback Preview" : "§c§lVaultX Rollback Executed")
                            + " §7(" + targetName + " / " + durationLabel + ")");
                    if (result == null || result.adjustments().isEmpty()) {
                        sender.sendMessage("§7No reversible transactions found in this time window.");
                    } else {
                        int shown = 0;
                        for (VaultRollbackAPI.CurrencyAdjustment adj : result.adjustments()) {
                            if (shown >= 20) {
                                sender.sendMessage("§7... and " + (result.adjustments().size() - shown) + " more adjustment(s).");
                                break;
                            }
                            String pName = UUIDCache.getName(adj.playerUuid());
                            if (pName == null) pName = adj.playerUuid().toString().substring(0, 8);
                            String sign = adj.delta() >= 0 ? "§a+" : "§c";
                            sender.sendMessage(String.format(Locale.US,
                                    "§8• §e%s §7[%s] §f%.2f §7→ §f%.2f (%s%.2f§7, %d tx)",
                                    pName, adj.currency(), adj.currentBalance(), adj.projectedBalance(),
                                    sign, adj.delta(), adj.transactionCount()));
                            shown++;
                        }
                        sender.sendMessage("§7" + result.summary());
                        if (finalDryRun) {
                            sender.sendMessage("§eRe-run without §b--dry-run §eto apply these changes.");
                        }
                    }
                    sender.sendMessage("§8§m--------------------------------------------------");
                }));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        } else if (args.length == 3) {
            return Arrays.asList("15m", "1h", "6h", "24h", "7d").stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        } else if (args.length >= 4) {
            List<String> suggestions = new ArrayList<>(Arrays.asList("all", "--dry-run", "--chain"));
            if (parent.getEconomy() != null) {
                suggestions.addAll(parent.getCurrencies(parent.getEconomy()));
            }
            String cur = args[args.length - 1].toLowerCase(Locale.ROOT);
            return suggestions.stream()
                    .filter(s -> s.toLowerCase(Locale.ROOT).startsWith(cur))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
