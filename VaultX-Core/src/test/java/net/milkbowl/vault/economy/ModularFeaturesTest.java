package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.SubCommand;
import net.milkbowl.vault.command.VaultXCommand;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ModularFeaturesTest {

    private Vault mockVault;
    private Vault previousInstance;
    private YamlConfiguration config;
    private VaultXCommand commandExecutor;

    @BeforeEach
    void setUp() throws Exception {
        Server server = Mockito.mock(Server.class);
        ServicesManager sm = Mockito.mock(ServicesManager.class);
        Economy econ = Mockito.mock(Economy.class);
        @SuppressWarnings("unchecked")
        RegisteredServiceProvider<Economy> rsp = Mockito.mock(RegisteredServiceProvider.class);
        when(rsp.getProvider()).thenReturn(econ);
        when(sm.getRegistration(Economy.class)).thenReturn(rsp);
        when(server.getServicesManager()).thenReturn(sm);
        when(server.getLogger()).thenReturn(Logger.getLogger("ModularFeaturesTest"));

        try {
            Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {
            Server existing = Bukkit.getServer();
            if (existing != null) {
                when(existing.getServicesManager()).thenReturn(sm);
            }
        }

        config = new YamlConfiguration();
        mockVault = Mockito.mock(Vault.class);
        when(mockVault.getConfig()).thenReturn(config);
        when(mockVault.getServer()).thenReturn(Bukkit.getServer());
        when(mockVault.getLogger()).thenReturn(Logger.getLogger("ModularFeaturesTest"));

        Field instField = Vault.class.getDeclaredField("instance");
        instField.setAccessible(true);
        previousInstance = (Vault) instField.get(null);
        instField.set(null, mockVault);

        commandExecutor = new VaultXCommand(mockVault);
    }

    @AfterEach
    void tearDown() throws Exception {
        Field instField = Vault.class.getDeclaredField("instance");
        instField.setAccessible(true);
        instField.set(null, previousInstance);
    }

    @Test
    void supportsBothModulesAndFeaturesKeys() {
        assertTrue(Vault.isModuleEnabled("crypto"));

        config.set("modules.crypto", false);
        assertFalse(Vault.isModuleEnabled("crypto"));

        // features.<module>.enabled overrides modules.<module>
        config.set("features.crypto.enabled", true);
        assertTrue(Vault.isModuleEnabled("crypto"));

        config.set("features.stocks", false);
        assertFalse(Vault.isModuleEnabled("stocks"));
    }

    @Test
    void allNonCoreSubCommandsHaveModuleMapping() {
        Set<String> core = Set.of("admin", "reload");
        for (SubCommand sub : new ArrayList<>(commandExecutor.getSubCommands().values())) {
            String name = sub.getName().toLowerCase();
            if (!core.contains(name)) {
                assertNotNull(VaultXCommand.moduleForSubCommand(name),
                        "Missing module mapping for subcommand: " + name);
            }
        }
    }

    @Test
    void disabledModuleHidesFromTabCompleteAndSendsClearMessage() {
        config.set("modules.crypto", false);
        config.set("modules.baltop", false);

        CommandSender sender = Mockito.mock(CommandSender.class);
        when(sender.hasPermission(anyString())).thenReturn(true);
        List<String> sent = new ArrayList<>();
        doAnswer(inv -> {
            sent.add(inv.getArgument(0));
            return null;
        }).when(sender).sendMessage(anyString());

        Command vxCmd = Mockito.mock(Command.class);
        when(vxCmd.getName()).thenReturn("vaultx");

        // TabComplete must omit disabled modules
        List<String> rootCompletions = commandExecutor.onTabComplete(sender, vxCmd, "vx", new String[]{""});
        assertFalse(rootCompletions.contains("crypto"));
        assertFalse(rootCompletions.contains("baltop"));
        assertFalse(rootCompletions.contains("top"));
        assertTrue(rootCompletions.contains("bank"));

        // Subcommand args tab-completion must be empty when disabled
        List<String> subCompletions = commandExecutor.onTabComplete(sender, vxCmd, "vx", new String[]{"crypto", ""});
        assertTrue(subCompletions.isEmpty());

        // Executing via /vx crypto must send a clear disabled message
        commandExecutor.onCommand(sender, vxCmd, "vx", new String[]{"crypto"});
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).toLowerCase().contains("crypto") && sent.get(0).toLowerCase().contains("disabled"),
                "Expected clear disabled message, got: " + sent.get(0));

        // Executing standalone /baltop must also send a clear disabled message
        Command baltopCmd = Mockito.mock(Command.class);
        when(baltopCmd.getName()).thenReturn("baltop");
        sent.clear();
        commandExecutor.onCommand(sender, baltopCmd, "baltop", new String[0]);
        assertEquals(1, sent.size());
        assertTrue(sent.get(0).toLowerCase().contains("baltop") && sent.get(0).toLowerCase().contains("disabled"),
                "Expected clear disabled message for baltop, got: " + sent.get(0));
    }
}
