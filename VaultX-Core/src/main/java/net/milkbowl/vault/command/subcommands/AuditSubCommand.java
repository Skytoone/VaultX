package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

import java.util.Collections;
import java.util.List;

public class AuditSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public AuditSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "audit";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("logs");
    }

    @Override
    public String getPermission() {
        return "vault.admin.audit";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin.audit") && !sender.hasPermission("vault.admin")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        if (Vault.getAuditAPI() == null) {
            sender.sendMessage(parent.getMsg("commands.audit.disabled", "§cAudit module is unavailable."));
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(parent.getMsg("commands.audit.usage", "§cUsage: /vaultx audit <player> [limit]"));
            return true;
        }
        OfflinePlayer target = parent.resolvePlayerFast(args[1]);
        if (target == null || (target.getName() == null && !target.hasPlayedBefore())) {
            sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
            return true;
        }
        int limit = 15;
        if (args.length > 2) {
            try {
                limit = Integer.parseInt(args[2]);
                if (limit <= 0) limit = 15;
                if (limit > 100) limit = 100;
            } catch (NumberFormatException e) {
                sender.sendMessage(parent.getMsg("commands.audit.invalid-limit", "§cInvalid limit number!"));
                return true;
            }
        }
        String targetName = target.getName() != null ? target.getName() : args[1];
        Vault.getAuditAPI().getPlayerTransactionHistoryAsync(target, limit).thenAccept(logs -> {
            parent.runSync(() -> {
                sender.sendMessage("§8§m--------------------------------------------------");
                sender.sendMessage(parent.getMsg("commands.audit.header", "§6§lVaultX Audit Log §7(%player%)")
                        .replace("%player%", targetName));
                if (logs.isEmpty()) {
                    sender.sendMessage(parent.getMsg("commands.audit.empty", "§7No transaction logs found."));
                } else {
                    for (var log : logs) {
                        sender.sendMessage("§8[" + new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date(log.timestamp()))
                                + "] §7" + log.type() + " §a" + log.amount() + " " + log.currency() + " §7("
                                + log.callerPlugin() + ")");
                    }
                }
                sender.sendMessage("§8§m--------------------------------------------------");
            });
        });
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return org.bukkit.Bukkit.getOnlinePlayers().stream()
                    .map(org.bukkit.entity.Player::getName)
                    .filter(n -> n.toLowerCase().startsWith(args[1].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        } else if (args.length == 3) {
            return java.util.Arrays.asList("10", "25", "50");
        }
        return Collections.emptyList();
    }
}
