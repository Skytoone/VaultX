package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.command.CommandSender;

import java.util.Collections;
import java.util.List;

/**
 * Reloads VaultX configuration, language files, GUI config, visuals, firewall, and dynamic pricing (/vx reload).
 */
public class ReloadSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public ReloadSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "reload";
    }

    @Override
    public List<String> getAliases() {
        return Collections.emptyList();
    }

    @Override
    public String getPermission() {
        return "vault.admin";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!sender.hasPermission("vault.admin")) {
            sender.sendMessage(parent.getMsg("commands.admin.no-permission",
                    "§cYou do not have permission to execute admin commands."));
            return true;
        }
        if (parent.getPlugin() instanceof Vault vaultPlugin) {
            vaultPlugin.reloadAll();
        } else if (parent.getPlugin() != null) {
            parent.getPlugin().reloadConfig();
        }
        sender.sendMessage(parent.getMsg("commands.admin.reload-success",
                "§a§l✔ [VaultX] §aConfiguration, languages, GUI, and firewall reloaded!"));
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        return Collections.emptyList();
    }
}
