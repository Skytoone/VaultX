package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.command.subcommands.AdminSubCommand;
import net.milkbowl.vault.command.subcommands.PaySubCommand;
import net.milkbowl.vault.command.subcommands.PayToggleSubCommand;
import net.milkbowl.vault.command.subcommands.TopSubCommand;
import net.milkbowl.vault.economy.service.EconomyLimitsConfig;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.util.MoneyMath;
import net.milkbowl.vault.util.VaultPlaceholderExpansion;
import net.milkbowl.vault.util.VaultXVisuals;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class EssentialFeaturesTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private YamlConfiguration config;
    private LocalFailoverManager failoverManager;
    private BukkitScheduler inlineScheduler;
    private BukkitScheduler previousScheduler;

    @BeforeEach
    void setUp() {
        Server server = Mockito.mock(Server.class);
        inlineScheduler = Mockito.mock(BukkitScheduler.class);
        PluginManager pm = Mockito.mock(PluginManager.class);
        ServicesManager sm = Mockito.mock(ServicesManager.class);

        when(inlineScheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            Runnable r = inv.getArgument(1);
            r.run();
            return Mockito.mock(BukkitTask.class);
        });
        when(inlineScheduler.runTask(any(Plugin.class), any(Runnable.class))).thenAnswer(inv -> {
            Runnable r = inv.getArgument(1);
            r.run();
            return Mockito.mock(BukkitTask.class);
        });

        when(server.getScheduler()).thenReturn(inlineScheduler);
        when(server.getPluginManager()).thenReturn(pm);
        when(server.getServicesManager()).thenReturn(sm);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXEssentialTest"));
        when(server.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> {
            OfflinePlayer op = Mockito.mock(OfflinePlayer.class);
            when(op.getUniqueId()).thenReturn(inv.getArgument(0));
            return op;
        });

        try {
            Bukkit.setServer(server);
            previousScheduler = Mockito.mock(BukkitScheduler.class);
        } catch (UnsupportedOperationException ignored) {
            Server existing = Bukkit.getServer();
            if (existing != null) {
                previousScheduler = existing.getScheduler();
                when(existing.getScheduler()).thenReturn(inlineScheduler);
                if (existing.getPluginManager() == null) when(existing.getPluginManager()).thenReturn(pm);
                if (existing.getServicesManager() == null) when(existing.getServicesManager()).thenReturn(sm);
                when(existing.getOfflinePlayer(any(UUID.class))).thenAnswer(inv -> {
                    OfflinePlayer op = Mockito.mock(OfflinePlayer.class);
                    when(op.getUniqueId()).thenReturn(inv.getArgument(0));
                    return op;
                });
            }
        }

        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXEssentialTest"));
        config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        config.set("storage.sync-provider", "none");
        config.set("visuals.sounds.enabled", false);
        config.set("visuals.actionbar.enabled", false);
        when(plugin.getConfig()).thenReturn(config);
        VaultXVisuals.refreshConfig(config);

        failoverManager = new LocalFailoverManager(plugin);
        Vault.getServiceRegistry().setFailoverManager(failoverManager);
    }

    @AfterEach
    void tearDown() {
        var paySettings = Vault.getServiceRegistry().getPaySettingsManager();
        if (paySettings != null) {
            paySettings.clear();
            Vault.getServiceRegistry().setPaySettingsManager(null);
        }
        if (failoverManager != null) {
            failoverManager.close();
        }
        Vault.getServiceRegistry().setFailoverManager(null);
        if (Bukkit.getServer() != null) {
            when(Bukkit.getServer().getScheduler()).thenReturn(previousScheduler);
        }
        Mockito.doReturn(Collections.emptyList()).when(Bukkit.getServer()).getOnlinePlayers();
    }

    private Player mockOnlinePlayer(UUID uuid, String name) {
        Player p = Mockito.mock(Player.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        when(p.isOnline()).thenReturn(true);
        when(p.hasPlayedBefore()).thenReturn(true);
        when(p.getPlayer()).thenReturn(p);
        when(p.hasPermission(any(String.class))).thenReturn(false);
        return p;
    }

    private OfflinePlayer mockOfflinePlayer(UUID uuid, String name) {
        OfflinePlayer p = Mockito.mock(OfflinePlayer.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        when(p.isOnline()).thenReturn(false);
        when(p.hasPlayedBefore()).thenReturn(true);
        return p;
    }

    @Test
    void testShorthandAmountParsing() {
        assertEquals(100.0, MoneyMath.parseAmount("100"), 1e-6);
        assertEquals(10_000.0, MoneyMath.parseAmount("10k"), 1e-6);
        assertEquals(10_000.0, MoneyMath.parseAmount("10K"), 1e-6);
        assertEquals(2_500_000.0, MoneyMath.parseAmount("2.5m"), 1e-6);
        assertEquals(1_000_000_000.0, MoneyMath.parseAmount("1B"), 1e-6);
        assertEquals(500_000_000_000.0, MoneyMath.parseAmount("0.5t"), 1e-6);
        assertEquals(1_000_000_000_000_000.0, MoneyMath.parseAmount("1q"), 1e-6);
        assertEquals(-500.0, MoneyMath.parseAmount("-500"), 1e-6);
        assertEquals(-1_500.0, MoneyMath.parseAmount("-1.5k"), 1e-6);
        assertEquals(1_000_000.0, MoneyMath.parseAmount("1_000_000"), 1e-6);
        assertEquals(500.0, MoneyMath.parseAmount(".5k"), 1e-6);

        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount(null));
        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount(""));
        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount("abc"));
        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount("10x"));
        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount("NaN"));
        assertThrows(NumberFormatException.class, () -> MoneyMath.parseAmount("1e500"));

        VaultXCommand cmd = new VaultXCommand(plugin);
        assertEquals(2500.0, cmd.parsePositiveDouble("2.5k"), 1e-6);
        assertEquals(0.0, cmd.parseNonNegativeDouble("0"), 1e-6);
        assertEquals(-250.0, cmd.parseSignedDouble("-0.25k"), 1e-6);
        assertThrows(NumberFormatException.class, () -> cmd.parsePositiveDouble("-1k"));
        assertThrows(NumberFormatException.class, () -> cmd.parseNonNegativeDouble("-1"));
    }

    @Test
    void testBaltopAndPlaceholdersWorkWithoutRedisAndFilterExcludedAccounts() throws Exception {
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        UUID treasuryId = UUID.randomUUID();

        failoverManager.saveUuidCache("Alice", aliceId);
        failoverManager.saveUuidCache("Bob", bobId);
        failoverManager.saveUuidCache("public_treasury", treasuryId);
        failoverManager.saveCustomCurrencyBalance(aliceId, "default", 5000.0);
        failoverManager.saveCustomCurrencyBalance(bobId, "default", 1500.0);
        failoverManager.saveCustomCurrencyBalance(treasuryId, "default", 999999.0);

        config.set("baltop.excluded-accounts", List.of("public_treasury"));
        config.set("baltop.hide-vanished-players", false);

        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(0.0);
        VaultXCommand root = new VaultXCommand(plugin) {
            @Override
            public Economy getEconomy() {
                return econ;
            }
        };

        List<String> sentMessages = new ArrayList<>();
        CommandSender sender = Mockito.mock(CommandSender.class);
        when(sender.hasPermission(any(String.class))).thenReturn(true);
        Mockito.doAnswer(inv -> {
            sentMessages.add(inv.getArgument(0));
            return null;
        }).when(sender).sendMessage(any(String.class));

        TopSubCommand topCmd = new TopSubCommand(root);
        assertTrue(topCmd.execute(sender, "baltop", new String[]{"top"}));

        String combined = String.join("\n", sentMessages);
        String combinedLower = combined.toLowerCase();
        assertTrue(combinedLower.contains("alice"), "Expected Alice in SQL baltop output: " + combined);
        assertTrue(combinedLower.contains("bob"), "Expected Bob in SQL baltop output: " + combined);
        assertFalse(combinedLower.contains("public_treasury"), "Excluded account must not appear in baltop");
        assertFalse(combinedLower.contains("redis is not enabled"));

        RegisteredServiceProvider<Economy> rsp = Mockito.mock(RegisteredServiceProvider.class);
        when(rsp.getProvider()).thenReturn(econ);
        when(Bukkit.getServer().getServicesManager().getRegistration(Economy.class)).thenReturn(rsp);

        VaultPlaceholderExpansion expansion = new VaultPlaceholderExpansion(plugin);
        assertTrue("Alice".equalsIgnoreCase(expansion.onRequest(mockOfflinePlayer(aliceId, "Alice"), "top_name_1")));
        assertEquals("5000.00", expansion.onRequest(mockOfflinePlayer(aliceId, "Alice"), "top_balance_1"));
        assertTrue("Bob".equalsIgnoreCase(expansion.onRequest(mockOfflinePlayer(bobId, "Bob"), "top_name_2")));
        assertEquals("1", expansion.onRequest(mockOfflinePlayer(aliceId, "Alice"), "rank"));
        assertEquals("2", expansion.onRequest(mockOfflinePlayer(bobId, "Bob"), "rank_default"));
    }

    @Test
    void testPayToggleSqlPersistenceCooldownMinMaxAndConfirmation() {
        config.set("pay.min-amount", 10.0);
        config.set("pay.max-amount", 5000.0);
        config.set("pay.cooldown-seconds", 30);
        config.set("pay.confirm-threshold", 1000.0);
        config.set("pay.confirm-timeout-seconds", 30);

        PaySettingsManager paySettings = new PaySettingsManager(plugin);
        Vault.getServiceRegistry().setPaySettingsManager(paySettings);

        UUID senderId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Player sender = mockOnlinePlayer(senderId, "Sender");
        Player target = mockOnlinePlayer(targetId, "Target");
        Mockito.doReturn(List.of(sender, target)).when(Bukkit.getServer()).getOnlinePlayers();
        when(Bukkit.getServer().getPlayerExact("Sender")).thenReturn(sender);
        when(Bukkit.getServer().getPlayerExact("Target")).thenReturn(target);

        List<String> senderMsgs = new ArrayList<>();
        Mockito.doAnswer(inv -> {
            senderMsgs.add(inv.getArgument(0));
            return null;
        }).when(sender).sendMessage(any(String.class));

        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(10000.0);
        VaultXCommand root = new VaultXCommand(plugin) {
            @Override
            public Economy getEconomy() {
                return econ;
            }

            @Override
            public OfflinePlayer resolvePlayerFast(String name) {
                if ("Target".equalsIgnoreCase(name)) return target;
                if ("Sender".equalsIgnoreCase(name)) return sender;
                return null;
            }
        };

        PayToggleSubCommand toggleCmd = new PayToggleSubCommand(root);
        PaySubCommand payCmd = new PaySubCommand(root);

        // 1. Target toggles off incoming /pay -> persisted in SQLite & reloads after restart
        assertTrue(toggleCmd.execute(target, "paytoggle", new String[]{"paytoggle"}));
        assertTrue(paySettings.isPayDisabled(targetId));

        paySettings.clear();
        failoverManager.close();
        failoverManager = new LocalFailoverManager(plugin);
        Vault.getServiceRegistry().setFailoverManager(failoverManager);
        paySettings = new PaySettingsManager(plugin);
        Vault.getServiceRegistry().setPaySettingsManager(paySettings);
        assertTrue(paySettings.isPayDisabled(targetId), "PayToggle state must persist in SQL across restarts");

        // Blocked when target disabled
        senderMsgs.clear();
        payCmd.execute(sender, "pay", new String[]{"pay", "Target", "100"});
        assertEquals(10000.0, econ.getBalance(sender), 1e-6);
        assertTrue(senderMsgs.get(0).toLowerCase().contains("disabled"));

        // Bypass permission ignores toggle
        when(sender.hasPermission("vault.pay.bypass-toggle")).thenReturn(true);
        senderMsgs.clear();
        payCmd.execute(sender, "pay", new String[]{"pay", "Target", "5"}); // below min 10
        assertEquals(10000.0, econ.getBalance(sender), 1e-6);
        assertTrue(senderMsgs.get(0).toLowerCase().contains("minimum"));

        // Above max 5000 (using shorthand 6k)
        senderMsgs.clear();
        payCmd.execute(sender, "pay", new String[]{"pay", "Target", "6k"});
        assertEquals(10000.0, econ.getBalance(sender), 1e-6);
        assertTrue(senderMsgs.get(0).toLowerCase().contains("maximum"));

        // Toggle back on for target & remove bypass toggle
        when(sender.hasPermission("vault.pay.bypass-toggle")).thenReturn(false);
        toggleCmd.execute(target, "paytoggle", new String[]{"paytoggle"});
        assertFalse(paySettings.isPayDisabled(targetId));

        // Large payment >= 1000 via /vx pay prompts /vx pay confirm; /pay cancel clears it
        senderMsgs.clear();
        payCmd.execute(sender, "vx", new String[]{"pay", "Target", "1.5k"});
        assertEquals(10000.0, econ.getBalance(sender), 1e-6);
        assertTrue(senderMsgs.get(0).contains("/vx pay confirm"), "Expected '/vx pay confirm' prompt: " + senderMsgs.get(0));
        assertFalse(senderMsgs.get(0).contains("/vx confirm"), "Prompt must not omit 'pay' subcommand: " + senderMsgs.get(0));

        // /pay toggle checks vault.command.paytoggle permission
        when(sender.hasPermission("vault.command.paytoggle")).thenReturn(false);
        assertFalse(paySettings.isPayDisabled(senderId));
        payCmd.execute(sender, "pay", new String[]{"pay", "toggle"});
        assertFalse(paySettings.isPayDisabled(senderId), "/pay toggle without permission must not toggle");
        when(sender.hasPermission("vault.command.paytoggle")).thenReturn(true);
        payCmd.execute(sender, "pay", new String[]{"pay", "toggle"});
        assertTrue(paySettings.isPayDisabled(senderId));
        payCmd.execute(sender, "pay", new String[]{"pay", "toggle"});
        assertFalse(paySettings.isPayDisabled(senderId));

        payCmd.execute(sender, "pay", new String[]{"pay", "cancel"});
        senderMsgs.clear();
        payCmd.execute(sender, "pay", new String[]{"pay", "confirm"});
        assertTrue(senderMsgs.get(0).toLowerCase().contains("no pending"));

        // Prompt again then confirm -> executes 1.5k transfer & records cooldown
        payCmd.execute(sender, "pay", new String[]{"pay", "Target", "1.5k"});
        payCmd.execute(sender, "pay", new String[]{"pay", "confirm"});
        assertEquals(8500.0, econ.getBalance(sender), 1e-6);
        assertEquals(11500.0, econ.getBalance(target), 1e-6);

        // Immediate second payment hits cooldown
        senderMsgs.clear();
        payCmd.execute(sender, "pay", new String[]{"pay", "Target", "100"});
        assertEquals(8500.0, econ.getBalance(sender), 1e-6);
        assertTrue(senderMsgs.get(0).toLowerCase().contains("wait"));
    }

    @Test
    void testEconomyLimitsMaxMinAndStartingBalance() throws Exception {
        config.set("economy.use-cache", false);
        config.set("economy.starting-balance.default", 250.0);
        config.set("economy.starting-balance.gems", 15.0);
        config.set("economy.max-balance", 1000.0);
        config.set("economy.min-balance", -500.0);

        OptimizedEconomy optEcon = new OptimizedEconomy(plugin, null, false, false, false, 20, 5, false);
        try {
            EconomyLimitsConfig limits = optEcon.getLimitsConfig();
            assertEquals(250.0, limits.getStartingBalance("default"), 1e-6);
            assertEquals(15.0, limits.getStartingBalance("gems"), 1e-6);
            assertEquals(1000.0, limits.getMaxBalance("default"), 1e-6);
            assertEquals(-500.0, limits.getMinBalance("default"), 1e-6);

            Player newbie = mockOnlinePlayer(UUID.randomUUID(), "Newbie");
            when(newbie.hasPlayedBefore()).thenReturn(false);

            // First join grants starting balances
            optEcon.applyStartingBalancesIfNew(newbie, true);
            TimeUnit.MILLISECONDS.sleep(50);
            assertEquals(250.0, optEcon.getBalance(newbie), 1e-6);
            assertEquals(15.0, optEcon.getCurrencyBalance(newbie, "gems"), 1e-6);

            // Re-calling with firstJoin=false does not double-grant
            optEcon.applyStartingBalancesIfNew(newbie, false);
            assertEquals(250.0, optEcon.getBalance(newbie), 1e-6);

            // Max-balance blocks deposit exceeding 1000
            EconomyResponse overCap = optEcon.depositPlayer(newbie, 800.0);
            assertFalse(overCap.transactionSuccess());
            assertEquals(250.0, optEcon.getBalance(newbie), 1e-6);

            // Within cap succeeds
            assertTrue(optEcon.depositPlayer(newbie, 750.0).transactionSuccess());
            assertEquals(1000.0, optEcon.getBalance(newbie), 1e-6);

            // Min-balance (-500) permits overdraft withdraw & has() check
            assertTrue(optEcon.has(newbie, 1400.0));
            assertFalse(optEcon.has(newbie, 1600.0));

            EconomyResponse overdraft = optEcon.withdrawPlayer(newbie, 1400.0);
            assertTrue(overdraft.transactionSuccess());
            assertEquals(-400.0, optEcon.getBalance(newbie), 1e-6);

            EconomyResponse tooDeep = optEcon.withdrawPlayer(newbie, 150.0);
            assertFalse(tooDeep.transactionSuccess());
            assertEquals(-400.0, optEcon.getBalance(newbie), 1e-6);

            // setCurrencyBalance respects min-balance / max-balance
            assertTrue(optEcon.setCurrencyBalance(newbie, "default", -250.0).transactionSuccess());
            assertEquals(-250.0, optEcon.getBalance(newbie), 1e-6);
            assertFalse(optEcon.setCurrencyBalance(newbie, "default", -600.0).transactionSuccess());
            assertFalse(optEcon.setCurrencyBalance(newbie, "default", 1200.0).transactionSuccess());
        } finally {
            optEcon.shutdown();
        }
    }

    @Test
    void testAdminOptionalCurrencyAndBulkCommands() {
        config.set("economy.use-cache", false);
        config.set("economy.starting-balance", 100.0);

        OptimizedEconomy optEcon = new OptimizedEconomy(plugin, null, false, false, false, 20, 5, false);
        try {
            UUID p1Id = UUID.randomUUID();
            UUID p2Id = UUID.randomUUID();
            Player p1 = mockOnlinePlayer(p1Id, "PlayerOne");
            Player p2 = mockOnlinePlayer(p2Id, "PlayerTwo");
            Mockito.doReturn(List.of(p1, p2)).when(Bukkit.getServer()).getOnlinePlayers();

            VaultXCommand root = new VaultXCommand(plugin) {
                @Override
                public Economy getEconomy() {
                    return optEcon;
                }

                @Override
                public OfflinePlayer resolvePlayerFast(String name) {
                    if ("PlayerOne".equalsIgnoreCase(name)) return p1;
                    if ("PlayerTwo".equalsIgnoreCase(name)) return p2;
                    return null;
                }
            };

            CommandSender admin = Mockito.mock(CommandSender.class);
            when(admin.hasPermission("vault.admin")).thenReturn(true);
            List<String> adminMsgs = new ArrayList<>();
            Mockito.doAnswer(inv -> {
                adminMsgs.add(inv.getArgument(0));
                return null;
            }).when(admin).sendMessage(any(String.class));

            AdminSubCommand adminCmd = new AdminSubCommand(root);

            // 1. /eco give PlayerOne 2.5k (4 args -> currency defaults to "default")
            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "give", "PlayerOne", "2.5k"}));
            assertEquals(2500.0, optEcon.getBalance(p1), 1e-6);

            // 2. /eco giveall 1k -> gives 1000 to both online players
            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "giveall", "1k"}));
            assertEquals(3500.0, optEcon.getBalance(p1), 1e-6);
            assertEquals(1000.0, optEcon.getBalance(p2), 1e-6);

            // 3. /eco takeall 1.5k -> p1 loses 1500 (-> 2000), p2 loses all 1000 (-> 0, clamped to min-balance 0)
            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "takeall", "1.5k"}));
            assertEquals(2000.0, optEcon.getBalance(p1), 1e-6);
            assertEquals(0.0, optEcon.getBalance(p2), 1e-6);

            // 4. /eco reset PlayerOne -> resets to starting-balance (100.0)
            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "reset", "PlayerOne"}));
            assertEquals(100.0, optEcon.getBalance(p1), 1e-6);

            // 5. /eco reset * requires confirm; once confirmed resets all accounts to 100.0
            optEcon.depositPlayer(p1, 400.0); // now 500
            optEcon.depositPlayer(p2, 200.0); // now 200
            adminMsgs.clear();
            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "reset", "*"}));
            assertEquals(500.0, optEcon.getBalance(p1), 1e-6);
            assertTrue(adminMsgs.get(0).contains("confirm"));

            assertTrue(adminCmd.execute(admin, "eco", new String[]{"admin", "reset", "*", "confirm"}));
            assertEquals(100.0, optEcon.getBalance(p1), 1e-6);
            assertEquals(100.0, optEcon.getBalance(p2), 1e-6);
        } finally {
            optEcon.shutdown();
        }
    }

    @Test
    void testPluginYmlAndLanguageFilesContainNewKeys() {
        java.io.File pluginYmlFile = new java.io.File("src/main/resources/plugin.yml");
        java.io.File enFile = new java.io.File("src/main/resources/lang/messages_en.yml");
        java.io.File frFile = new java.io.File("src/main/resources/lang/messages_fr.yml");
        assertTrue(pluginYmlFile.exists());
        assertTrue(enFile.exists());
        assertTrue(frFile.exists());

        YamlConfiguration pluginYml = YamlConfiguration.loadConfiguration(pluginYmlFile);
        for (String perm : List.of("vault.command.paytoggle", "vault.pay.bypass-toggle", "vault.pay.bypass-cooldown")) {
            assertNotNull(pluginYml.getConfigurationSection("permissions." + perm), "Missing permission in plugin.yml: " + perm);
        }
        assertEquals("true", String.valueOf(pluginYml.get("permissions.vault.command.paytoggle.default")));

        YamlConfiguration en = YamlConfiguration.loadConfiguration(enFile);
        YamlConfiguration fr = YamlConfiguration.loadConfiguration(frFile);
        for (String key : List.of(
                "commands.top.unavailable",
                "commands.pay.target-disabled", "commands.pay.cooldown", "commands.pay.below-min",
                "commands.pay.above-max", "commands.pay.confirm-prompt", "commands.pay.confirm-none", "commands.pay.confirm-cancelled",
                "commands.paytoggle.enabled", "commands.paytoggle.disabled", "commands.help.paytoggle",
                "commands.admin.giveall-usage", "commands.admin.giveall-received", "commands.admin.giveall-success",
                "commands.admin.takeall-usage", "commands.admin.takeall-success",
                "commands.admin.reset-usage", "commands.admin.reset-success",
                "commands.admin.reset-all-confirm", "commands.admin.reset-all-success",
                "commands.help.admin-giveall", "commands.help.admin-takeall", "commands.help.admin-reset"
        )) {
            assertNotNull(en.getString(key), "Missing EN key: " + key);
            assertNotNull(fr.getString(key), "Missing FR key: " + key);
        }
    }
}
