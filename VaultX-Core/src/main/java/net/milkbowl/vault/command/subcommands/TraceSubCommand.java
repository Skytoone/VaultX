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
 * Admin command: /vaultx trace <player> [duration] [depth] [--freeze]
 */
public class TraceSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public TraceSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "trace";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("moneyflow");
    }

    @Override
    public String getPermission() {
        return "vault.admin.trace";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission(getPermission()) && !sender.hasPermission("vault.admin")) {
            sender.sendMessage(parent.getMsg("general.no-permission", "§cYou do not have permission to execute this command!"));
            return true;
        }
        VaultRollbackAPI api = Vault.getRollbackAPI();
        if (api == null) {
            sender.sendMessage("§cMoney-flow trace module is unavailable.");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§cUsage: /" + label + " trace <player> [duration=24h] [depth=3] [--freeze]");
            sender.sendMessage("§7Example: /" + label + " trace Steve 6h 4 --freeze");
            return true;
        }

        OfflinePlayer target = parent.resolvePlayerFast(args[1]);
        if (target == null || (target.getName() == null && !target.hasPlayedBefore())) {
            sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
            return true;
        }

        long durationMs = 24L * 3_600_000L;
        String durationLabel = "24h";
        int maxDepth = 3;
        boolean freezeTainted = false;

        for (int i = 2; i < args.length; i++) {
            String token = args[i];
            if (token.equalsIgnoreCase("--freeze") || token.equalsIgnoreCase("-f") || token.equalsIgnoreCase("freeze")) {
                freezeTainted = true;
            } else {
                long parsedDur = AntiDupeRollbackService.parseDurationMillis(token);
                if (parsedDur > 0) {
                    durationMs = parsedDur;
                    durationLabel = token;
                } else {
                    try {
                        int d = Integer.parseInt(token);
                        if (d >= 1 && d <= 10) {
                            maxDepth = d;
                        }
                    } catch (NumberFormatException ignored) {}
                }
            }
        }

        final String targetName = target.getName() != null ? target.getName() : args[1];
        final String finalDurationLabel = durationLabel;
        final int finalDepth = maxDepth;
        final boolean finalFreeze = freezeTainted;

        sender.sendMessage("§7[VaultX] Tracing outgoing money flows from §e" + targetName
                + " §7(last §e" + finalDurationLabel + "§7, depth §e" + finalDepth + "§7"
                + (finalFreeze ? " §c+FREEZE" : "") + "§7)...");

        api.traceMoneyFlowAsync(target.getUniqueId(), durationMs, finalDepth, finalFreeze)
                .thenAccept(result -> parent.runSync(() -> {
                    sender.sendMessage("§8§m--------------------------------------------------");
                    sender.sendMessage("§6§lVaultX Money-Flow Trace §7(" + targetName + " / " + finalDurationLabel + ", depth " + finalDepth + ")");
                    if (result == null || result.taintedNodes().isEmpty()) {
                        sender.sendMessage("§7No outgoing player transfers found in this window.");
                    } else {
                        int shown = 0;
                        for (VaultRollbackAPI.TraceNode node : result.taintedNodes()) {
                            if (shown >= 20) {
                                sender.sendMessage("§7... and " + (result.taintedNodes().size() - shown) + " more player(s).");
                                break;
                            }
                            String pName = UUIDCache.getName(node.playerUuid());
                            if (pName == null) pName = node.playerUuid().toString().substring(0, 8);
                            String indent = "  ".repeat(Math.min(node.depth(), 5));
                            sender.sendMessage(String.format(Locale.US,
                                    "§8%s↳ [Hop %d] §e%s §7received §c%.2f §7(%d transfer(s))%s",
                                    indent, node.depth(), pName, node.totalReceived(),
                                    node.incomingEdges().size(),
                                    node.totalSent() > 0 ? String.format(Locale.US, " §8| forwarded %.2f", node.totalSent()) : ""));
                            shown++;
                        }
                        sender.sendMessage(String.format(Locale.US,
                                "§7Summary: §e%d §7downstream player(s), §e%d §7transfer(s), total volume §c%.2f§7.",
                                result.taintedNodes().size(), result.edges().size(), result.totalTaintedVolume()));
                        if (finalFreeze) {
                            sender.sendMessage("§c§lFirewall: §cFrozen §e" + result.frozenCount() + " §cdownstream account(s).");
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
            return Arrays.asList("1h", "6h", "24h", "7d").stream()
                    .filter(s -> s.startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        } else if (args.length == 4) {
            return Arrays.asList("2", "3", "5", "--freeze");
        } else if (args.length == 5) {
            return Collections.singletonList("--freeze");
        }
        return Collections.emptyList();
    }
}
