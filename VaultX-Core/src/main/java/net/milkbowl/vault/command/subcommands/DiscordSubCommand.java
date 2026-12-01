package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.List;

public class DiscordSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public DiscordSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "discord";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.command.discord";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
            return true;
        }

        net.milkbowl.vault.discord.DiscordManager dm = Vault.getDiscordManager();
        if (dm == null) {
            sender.sendMessage(parent.getMsg("discord.disabled", "§cDiscord integration is disabled."));
            return true;
        }

        if (args.length >= 2 && args[1].equalsIgnoreCase("status")) {
            if (dm.isLinked(player.getUniqueId())) {
                String tag = dm.getLinkedDiscordTag(player.getUniqueId());
                player.sendMessage(parent.getMsg("discord.already-linked", "§a§l[Discord] §fYour account is linked to tag: §e%tag%")
                        .replace("%tag%", tag != null ? tag : "Unknown"));
            } else {
                player.sendMessage(parent.getMsg("discord.not-linked", "§cYour account is not linked to Discord yet. Use /vx discord link."));
            }
            return true;
        }

        String code = dm.generateLinkCode(player.getUniqueId());
        if (code == null) {
            player.sendMessage(parent.getMsg("discord.link-code-ratelimit", "§c[Discord] §fPlease wait 1 minute before generating a new code."));
            return true;
        }
        long expire = parent.getPlugin().getConfig().getLong("discord.account-linking.link-code-expire-minutes", 10);
        player.sendMessage(parent.getMsg("discord.link-code-generated",
                "§a§l[Discord] §fYour verification code is: §e§l%code% §7(expires in %expire% minutes).")
                .replace("%code%", code)
                .replace("%expire%", String.valueOf(expire)));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        if (args.length == 2) {
            return java.util.Arrays.asList("link", "status").stream()
                    .filter(s -> s.startsWith(args[1].toLowerCase()))
                    .collect(java.util.stream.Collectors.toList());
        }
        return Collections.emptyList();
    }
}
