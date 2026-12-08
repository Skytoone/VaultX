package net.milkbowl.vault.command.subcommands;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.economy.PaySettingsManager;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Collections;
import java.util.List;

/**
 * Allows players to toggle accepting incoming /pay transfers (/paytoggle).
 */
public class PayToggleSubCommand implements SubCommand {

    private final VaultXCommand parent;

    public PayToggleSubCommand(VaultXCommand parent) {
        this.parent = parent;
    }

    @Override
    public String getName() {
        return "paytoggle";
    }

    @Override
    public List<String> getAliases() {
        return Collections.singletonList("togglepay");
    }

    @Override
    public String getPermission() {
        return "vault.command.paytoggle";
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(parent.getMsg("general.only-players", "§cOnly players can execute this command."));
            return true;
        }
        PaySettingsManager paySettings = Vault.getPaySettingsManager();
        if (paySettings == null) {
            sender.sendMessage(parent.getMsg("commands.paytoggle.unavailable",
                    "§cPay settings manager is not available."));
            return true;
        }
        boolean nowDisabled = paySettings.togglePay(player.getUniqueId());
        if (nowDisabled) {
            sender.sendMessage(parent.getMsg("commands.paytoggle.disabled",
                    "&c&l✖ &cIncoming player payments are now &lDISABLED&c. Other players cannot /pay you."));
        } else {
            sender.sendMessage(parent.getMsg("commands.paytoggle.enabled",
                    "&a&l✔ &aIncoming player payments are now &lENABLED&a. Players can /pay you again."));
        }
        return true;
    }

    @Override
    public List<String> tabComplete(CommandSender sender, String label, String[] args) {
        return Collections.emptyList();
    }
}
