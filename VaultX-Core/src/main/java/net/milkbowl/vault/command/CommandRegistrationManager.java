package net.milkbowl.vault.command;

import net.milkbowl.vault.Vault;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.SimpleCommandMap;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public class CommandRegistrationManager {

    private static final String[] ECONOMY_COMMANDS = {
            "money", "pay", "paytoggle", "baltop", "bank", "loan",
            "mailbox", "escrow", "stocks", "exchange", "eco", "check",
            "payday", "transactions", "subscribe", "dynamicpricing",
            "blackmarket", "discord", "invoice", "lottery", "orderbook", "gift"
    };

    private static final java.util.Set<String> ESSENTIALS_CONFLICTING_COMMANDS = java.util.Set.of(
            "money", "pay", "paytoggle", "baltop", "eco"
    );

    private static String moduleForCommand(String commandName) {
        return switch (commandName) {
            case "money" -> "balance";
            case "pay" -> "pay";
            case "paytoggle" -> "paytoggle";
            case "baltop" -> "baltop";
            case "transactions" -> "transactions";
            case "bank" -> "banks";
            case "loan" -> "loans";
            case "mailbox" -> "mailbox";
            case "escrow" -> "escrow";
            case "stocks" -> "stocks";
            case "exchange" -> "exchange";
            case "check" -> "checks";
            case "payday" -> "paydays";
            case "subscribe" -> "subscriptions";
            case "dynamicpricing" -> "dynamic-pricing";
            case "blackmarket" -> "blackmarket";
            case "discord" -> "discord";
            case "invoice" -> "invoices";
            case "lottery" -> "lottery";
            case "orderbook" -> "orderbook";
            case "gift" -> "gifts";
            default -> null;
        };
    }

    private static boolean hasExistingEconomyPlugin(Plugin plugin) {
        var pm = plugin.getServer().getPluginManager();
        if (pm == null) return false;
        return pm.getPlugin("Essentials") != null
                || pm.getPlugin("EssentialsX") != null
                || pm.getPlugin("CMI") != null;
    }

    private static SimpleCommandMap resolveCommandMap(Plugin plugin) throws Exception {
        // 1. Paper 1.19+/1.20.6+/1.21+ native Server#getCommandMap()
        try {
            java.lang.reflect.Method getCommandMapMethod = plugin.getServer().getClass().getMethod("getCommandMap");
            Object map = getCommandMapMethod.invoke(plugin.getServer());
            if (map instanceof SimpleCommandMap scm) {
                return scm;
            }
        } catch (NoSuchMethodException ignored) {
        }
        // 2. Spigot CraftServer#commandMap or PluginManager#commandMap
        try {
            Field serverMapField = plugin.getServer().getClass().getDeclaredField("commandMap");
            serverMapField.setAccessible(true);
            Object map = serverMapField.get(plugin.getServer());
            if (map instanceof SimpleCommandMap scm) {
                return scm;
            }
        } catch (NoSuchFieldException ignored) {
        }
        Field commandMapField = plugin.getServer().getPluginManager().getClass().getDeclaredField("commandMap");
        commandMapField.setAccessible(true);
        return (SimpleCommandMap) commandMapField.get(plugin.getServer().getPluginManager());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Command> resolveKnownCommands(SimpleCommandMap commandMap) throws Exception {
        try {
            java.lang.reflect.Method getKnown = SimpleCommandMap.class.getMethod("getKnownCommands");
            Object result = getKnown.invoke(commandMap);
            if (result instanceof Map) {
                return (Map<String, Command>) result;
            }
        } catch (NoSuchMethodException ignored) {
        }
        Field knownCommandsField = SimpleCommandMap.class.getDeclaredField("knownCommands");
        knownCommandsField.setAccessible(true);
        return (Map<String, Command>) knownCommandsField.get(commandMap);
    }

    private static void syncServerCommands(Plugin plugin) {
        try {
            java.lang.reflect.Method syncMethod = plugin.getServer().getClass().getMethod("syncCommands");
            syncMethod.invoke(plugin.getServer());
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    public static void registerCommands(Plugin plugin, CommandExecutor executor, TabCompleter tabCompleter) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("commands");
        if (section == null) {
            plugin.getLogger()
                    .warning("No 'commands' section found in config.yml. Default static commands will remain.");
            return;
        }

        SimpleCommandMap commandMap;
        Map<String, Command> knownCommands;
        try {
            commandMap = resolveCommandMap(plugin);
            knownCommands = resolveKnownCommands(commandMap);
        } catch (Exception e) {
            plugin.getLogger().severe("Failed to access Bukkit commandMap via reflection: " + e.getMessage());
            return;
        }

        String fallbackPrefix = plugin.getName().toLowerCase();

        // 1. Collect all original commands mapped to their original names
        Map<String, Command> originalCommandsToReplace = new java.util.HashMap<>();
        for (String originalName : ECONOMY_COMMANDS) {
            Command cmd = knownCommands.get(originalName);
            if (cmd == null) {
                cmd = knownCommands.get(fallbackPrefix + ":" + originalName);
            }
            if (cmd != null) {
                originalCommandsToReplace.put(originalName, cmd);
            }
        }

        // 2. Identify all keys pointing to original commands or old dynamic commands in one pass
        List<String> keysToRemove = new ArrayList<>();
        List<Command> commandsToUnregister = new ArrayList<>();

        for (Map.Entry<String, Command> entry : knownCommands.entrySet()) {
            Command cmd = entry.getValue();
            if (cmd instanceof VaultXDynamicCommand) {
                keysToRemove.add(entry.getKey());
                if (!commandsToUnregister.contains(cmd)) {
                    commandsToUnregister.add(cmd);
                }
            } else if (originalCommandsToReplace.containsValue(cmd)) {
                keysToRemove.add(entry.getKey());
                if (!commandsToUnregister.contains(cmd)) {
                    commandsToUnregister.add(cmd);
                }
            }
        }

        // 3. Clean up the map and unregister commands
        for (String key : keysToRemove) {
            knownCommands.remove(key);
        }
        for (Command cmd : commandsToUnregister) {
            cmd.unregister(commandMap);
        }

        boolean overrideExisting = section.getBoolean("override-existing", false);
        boolean externalEconPresent = hasExistingEconomyPlugin(plugin);
        if (externalEconPresent && !overrideExisting) {
            plugin.getLogger().info("[VaultX] Detected EssentialsX/CMI: skipping standalone /money, /pay, /baltop, /eco to avoid alias conflicts (set commands.override-existing: true to override; /vx commands remain active).");
        }

        // 4. Register new custom commands
        for (String originalName : ECONOMY_COMMANDS) {
            String requiredModule = moduleForCommand(originalName);
            if (requiredModule != null && !Vault.isModuleEnabled(requiredModule)) {
                continue;
            }
            if (externalEconPresent && !overrideExisting && ESSENTIALS_CONFLICTING_COMMANDS.contains(originalName)) {
                continue;
            }

            ConfigurationSection cmdSection = section.getConfigurationSection(originalName);
            if (cmdSection == null) {
                // If it's not configured, we keep it as it is
                continue;
            }

            boolean enabled = cmdSection.getBoolean("enabled", true);
            String customName = cmdSection.getString("name", originalName);
            String permission = cmdSection.getString("permission");
            List<String> aliases = cmdSection.getStringList("aliases");
            if (aliases == null) {
                aliases = Collections.emptyList();
            }

            // If enabled, register the new dynamic command
            if (enabled) {
                Command originalCmd = originalCommandsToReplace.get(originalName);
                String description = originalCmd != null ? originalCmd.getDescription() : "";
                String usage = originalCmd != null ? originalCmd.getUsage() : ("/" + customName);
                if (permission == null || permission.isEmpty()) {
                    permission = originalCmd != null ? originalCmd.getPermission() : null;
                }

                String permissionMessage = Vault.getMessage("general.no-permission",
                        "§cYou do not have permission to use that command!");

                VaultXDynamicCommand dynamicCmd = new VaultXDynamicCommand(
                        customName,
                        description,
                        usage,
                        aliases,
                        permission,
                        permissionMessage,
                        executor,
                        tabCompleter,
                        originalName);

                commandMap.register(fallbackPrefix, dynamicCmd);
            }
        }
        syncServerCommands(plugin);
    }
}
