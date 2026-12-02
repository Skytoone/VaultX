package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.VaultCorporationAPI;
import net.milkbowl.vault.util.UUIDCache;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.*;
import java.util.stream.Collectors;

/**
 * Player corporations command: /vaultx corp <create|disband|hire|fire|salary|deposit|withdraw|info|top>
 */
public class CorpSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public CorpSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "corp";
    }

    @Override
    public List<String> getAliases() {
        return Arrays.asList("corporation", "company");
    }

    @Override
    public String getPermission() {
        return "vault.command.corp";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        VaultCorporationAPI api = Vault.getCorporationAPI();
        if (api == null) {
            sender.sendMessage("§cCorporations module is disabled.");
            return true;
        }
        if (args.length < 2) {
            sendHelp(sender, label);
            return true;
        }
        String action = args[1].toLowerCase(Locale.ROOT);

        if (action.equals("top")) {
            api.getTopCorporationsAsync(10).thenAccept(list -> parent.runSync(() -> {
                sender.sendMessage("§8§m--------------------------------------------------");
                sender.sendMessage("§6§lTop Corporations");
                if (list.isEmpty()) {
                    sender.sendMessage("§7No corporations registered yet.");
                } else {
                    int rank = 1;
                    for (VaultCorporationAPI.CorporationInfo info : list) {
                        sender.sendMessage(String.format(Locale.US, "§e#%d §f%s §7- Treasury: §a%.2f %s §8(%d members)",
                                rank++, info.name(), info.treasuryBalance(), info.currency(), info.memberCount()));
                    }
                }
                sender.sendMessage("§8§m--------------------------------------------------");
            }));
            return true;
        }

        if (!(sender instanceof Player player)) {
            sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
            return true;
        }

        switch (action) {
            case "create": {
                if (args.length < 3) {
                    sender.sendMessage("§cUsage: /" + label + " corp create <name> [currency]");
                    return true;
                }
                String currency = args.length >= 4 ? args[3] : "default";
                api.createCorporationAsync(player.getUniqueId(), args[2], currency)
                        .thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                return true;
            }
            case "info": {
                if (args.length >= 3) {
                    api.getCorporationAsync(args[2]).thenAccept(info -> sendCorpInfo(sender, info));
                } else {
                    api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> sendCorpInfo(sender, info));
                }
                return true;
            }
            case "disband": {
                api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> {
                    if (info == null) {
                        parent.runSync(() -> sender.sendMessage("§cYou are not in a corporation."));
                        return;
                    }
                    api.disbandCorporationAsync(info.corpId(), player.getUniqueId())
                            .thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                });
                return true;
            }
            case "hire": {
                if (args.length < 4) {
                    sender.sendMessage("§cUsage: /" + label + " corp hire <player> <salary>");
                    return true;
                }
                OfflinePlayer target = parent.resolvePlayerFast(args[2]);
                if (target == null) {
                    sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                    return true;
                }
                double salary;
                try {
                    salary = parent.parseNonNegativeDouble(args[3]);
                } catch (NumberFormatException e) {
                    sender.sendMessage("§cInvalid salary.");
                    return true;
                }
                api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> {
                    if (info == null) {
                        parent.runSync(() -> sender.sendMessage("§cYou are not in a corporation."));
                        return;
                    }
                    api.hireEmployeeAsync(info.corpId(), player.getUniqueId(), target.getUniqueId(), salary)
                            .thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                });
                return true;
            }
            case "fire": {
                if (args.length < 3) {
                    sender.sendMessage("§cUsage: /" + label + " corp fire <player>");
                    return true;
                }
                OfflinePlayer target = parent.resolvePlayerFast(args[2]);
                if (target == null) {
                    sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                    return true;
                }
                api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> {
                    if (info == null) {
                        parent.runSync(() -> sender.sendMessage("§cYou are not in a corporation."));
                        return;
                    }
                    api.fireEmployeeAsync(info.corpId(), player.getUniqueId(), target.getUniqueId())
                            .thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                });
                return true;
            }
            case "salary": {
                if (args.length < 4) {
                    sender.sendMessage("§cUsage: /" + label + " corp salary <player> <amount>");
                    return true;
                }
                OfflinePlayer target = parent.resolvePlayerFast(args[2]);
                if (target == null) {
                    sender.sendMessage(parent.getMsg("general.player-not-found", "§cPlayer not found."));
                    return true;
                }
                double salary;
                try {
                    salary = parent.parseNonNegativeDouble(args[3]);
                } catch (NumberFormatException e) {
                    sender.sendMessage("§cInvalid salary.");
                    return true;
                }
                api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> {
                    if (info == null) {
                        parent.runSync(() -> sender.sendMessage("§cYou are not in a corporation."));
                        return;
                    }
                    api.setSalaryAsync(info.corpId(), player.getUniqueId(), target.getUniqueId(), salary)
                            .thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                });
                return true;
            }
            case "deposit":
            case "withdraw": {
                if (args.length < 3) {
                    sender.sendMessage("§cUsage: /" + label + " corp " + action + " <amount>");
                    return true;
                }
                double amount;
                try {
                    amount = parent.parsePositiveDouble(args[2]);
                } catch (NumberFormatException e) {
                    sender.sendMessage("§cInvalid amount.");
                    return true;
                }
                api.getPlayerCorporationAsync(player.getUniqueId()).thenAccept(info -> {
                    if (info == null) {
                        parent.runSync(() -> sender.sendMessage("§cYou are not in a corporation."));
                        return;
                    }
                    var future = action.equals("deposit")
                            ? api.depositTreasuryAsync(info.corpId(), player.getUniqueId(), amount)
                            : api.withdrawTreasuryAsync(info.corpId(), player.getUniqueId(), amount);
                    future.thenAccept(res -> parent.runSync(() -> sender.sendMessage((res.success() ? "§a✔ " : "§c") + res.message())));
                });
                return true;
            }
            default:
                sendHelp(sender, label);
                return true;
        }
    }

    private void sendCorpInfo(CommandSender sender, VaultCorporationAPI.CorporationInfo info) {
        parent.runSync(() -> {
            if (info == null) {
                sender.sendMessage("§cCorporation not found.");
                return;
            }
            String ceoName = UUIDCache.getName(info.ceoUuid());
            if (ceoName == null) ceoName = info.ceoUuid().toString().substring(0, 8);
            sender.sendMessage("§8§m--------------------------------------------------");
            sender.sendMessage("§6§lCorporation: §f" + info.name() + " §8(" + info.corpId() + ")");
            sender.sendMessage("§7CEO: §e" + ceoName);
            sender.sendMessage(String.format(Locale.US, "§7Treasury: §a%.2f %s §8| §7Payroll Tax: §e%.1f%%",
                    info.treasuryBalance(), info.currency(), info.taxRatePercent()));
            sender.sendMessage("§7Members: §f" + info.memberCount());
            sender.sendMessage("§8§m--------------------------------------------------");
        });
    }

    private static void sendHelp(CommandSender sender, String label) {
        sender.sendMessage("§6§lVaultX Corporations:");
        sender.sendMessage("§e/" + label + " corp create <name> [currency]");
        sender.sendMessage("§e/" + label + " corp info [name]");
        sender.sendMessage("§e/" + label + " corp hire <player> <salary>");
        sender.sendMessage("§e/" + label + " corp fire <player>");
        sender.sendMessage("§e/" + label + " corp salary <player> <amount>");
        sender.sendMessage("§e/" + label + " corp deposit|withdraw <amount>");
        sender.sendMessage("§e/" + label + " corp disband | top");
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return Arrays.asList("create", "info", "hire", "fire", "salary", "deposit", "withdraw", "disband", "top").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        } else if (args.length == 3 && Arrays.asList("hire", "fire", "salary").contains(args[1].toLowerCase(Locale.ROOT))) {
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[2].toLowerCase(Locale.ROOT)))
                    .collect(Collectors.toList());
        }
        return Collections.emptyList();
    }
}
