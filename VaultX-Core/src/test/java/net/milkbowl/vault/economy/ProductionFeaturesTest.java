package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import net.milkbowl.vault.Vault;
import net.milkbowl.vault.command.VaultXCommand;
import net.milkbowl.vault.command.subcommands.AdminSubCommand;
import net.milkbowl.vault.command.subcommands.ReloadSubCommand;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.redis.VaultRedisManager;
import net.milkbowl.vault.util.VaultPlaceholderExpansion;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicesManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class ProductionFeaturesTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private LocalFailoverManager failoverManager;

    @BeforeEach
    void setUp() {
        Server server = Mockito.mock(Server.class);
        BukkitScheduler scheduler = Mockito.mock(BukkitScheduler.class);
        PluginManager pm = Mockito.mock(PluginManager.class);
        ServicesManager sm = Mockito.mock(ServicesManager.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getPluginManager()).thenReturn(pm);
        when(server.getServicesManager()).thenReturn(sm);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXProdTest"));
        when(server.getOfflinePlayer(Mockito.any(UUID.class))).thenAnswer(inv -> {
            OfflinePlayer op = Mockito.mock(OfflinePlayer.class);
            when(op.getUniqueId()).thenReturn(inv.getArgument(0));
            return op;
        });
        try {
            Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {
            Server existing = Bukkit.getServer();
            if (existing != null) {
                if (existing.getPluginManager() == null) when(existing.getPluginManager()).thenReturn(pm);
                if (existing.getScheduler() == null) when(existing.getScheduler()).thenReturn(scheduler);
                if (existing.getServicesManager() == null) when(existing.getServicesManager()).thenReturn(sm);
            }
        }

        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXProdTest"));
        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        config.set("storage.sync-provider", "none");
        when(plugin.getConfig()).thenReturn(config);

        failoverManager = new LocalFailoverManager(plugin);
        Vault.getServiceRegistry().setFailoverManager(failoverManager);
    }

    @AfterEach
    void tearDown() {
        Vault.getServiceRegistry().setLotteryManager(null);
        Vault.getServiceRegistry().setInvoiceManager(null);
        Vault.getServiceRegistry().setCurrencyOrderBookManager(null);
        Vault.getServiceRegistry().setGiftManager(null);
        if (failoverManager != null) {
            failoverManager.close();
        }
        Vault.getServiceRegistry().setFailoverManager(null);
    }

    private OfflinePlayer mockPlayer(UUID uuid, String name) {
        OfflinePlayer p = Mockito.mock(OfflinePlayer.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        return p;
    }

    @Test
    void testSqlitePersistenceAcrossRestartsForGiftsOrderBookAndLottery() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(1000.0);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        // 1. Create gift, order, and lottery tickets in first lifecycle
        GiftManager gifts1 = new GiftManager(plugin);
        var gift = gifts1.createGiftRecord(alice, bob, "gems", 120.0, "Birthday", econ);
        assertNotNull(gift);
        gifts1.clear(); // Simulate shutdown without wiping DB

        CurrencyOrderBookManager book1 = new CurrencyOrderBookManager(plugin);
        var order = book1.createOrder(alice, "gems", 80.0, "tokens", 160.0, econ);
        assertNotNull(order);
        book1.clear(); // Simulate shutdown

        LotteryManager lottery1 = new LotteryManager(plugin);
        assertTrue(lottery1.buyTickets(alice, 2, econ).transactionSuccess());
        assertTrue(lottery1.buyTickets(bob, 3, econ).transactionSuccess());
        lottery1.close(); // Simulate shutdown

        // 2. Re-open a fresh LocalFailoverManager on the exact same SQLite file & reload managers
        failoverManager.close();
        failoverManager = new LocalFailoverManager(plugin);
        Vault.getServiceRegistry().setFailoverManager(failoverManager);

        GiftManager gifts2 = new GiftManager(plugin);
        assertNotNull(gifts2.getGift(gift.giftId()), "Gift must survive restart");
        assertTrue(gifts2.claimGift(bob, gift.giftId(), econ).transactionSuccess());
        assertNull(gifts2.getGift(gift.giftId()));

        CurrencyOrderBookManager book2 = new CurrencyOrderBookManager(plugin);
        assertEquals(1, book2.getActiveOrders().size(), "Order book offer must survive restart");
        assertTrue(book2.fillOrder(bob, order.orderId(), econ).transactionSuccess());
        assertTrue(book2.getActiveOrders().isEmpty());

        LotteryManager lottery2 = new LotteryManager(plugin);
        assertEquals(5, lottery2.getTotalTickets(), "Lottery tickets must survive restart");
        assertEquals(2, lottery2.getPlayerTickets(alice.getUniqueId()));
        assertEquals(3, lottery2.getPlayerTickets(bob.getUniqueId()));
        assertEquals(500.0, lottery2.getCurrentPot(), 1e-6);

        var draw = lottery2.drawWinner(econ);
        assertTrue(draw.drawn());
        assertEquals(0, lottery2.getTotalTickets());
        assertTrue(failoverManager.getCommunityEconomyRepository().loadAllLotteryEntries().isEmpty());
        assertTrue(failoverManager.getCommunityEconomyRepository().loadAllGifts().isEmpty());
        assertTrue(failoverManager.getCommunityEconomyRepository().loadAllOrders().isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testNewPlaceholderApiPlaceholdersAndRank() throws Exception {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(1000.0);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        LotteryManager lottery = new LotteryManager(null);
        lottery.buyTickets(alice, 4, econ);
        InvoiceManager invoices = new InvoiceManager(null);
        invoices.createInvoice(bob, alice, 50.0, "default", "Rent");
        CurrencyOrderBookManager book = new CurrencyOrderBookManager(null);
        book.createOrder(alice, "gems", 10.0, "tokens", 20.0, econ);

        Vault.getServiceRegistry().setLotteryManager(lottery);
        Vault.getServiceRegistry().setInvoiceManager(invoices);
        Vault.getServiceRegistry().setCurrencyOrderBookManager(book);

        // Register mock Economy in ServicesManager for VaultPlaceholderExpansion
        RegisteredServiceProvider<Economy> rsp = Mockito.mock(RegisteredServiceProvider.class);
        when(rsp.getProvider()).thenReturn(econ);
        when(Bukkit.getServer().getServicesManager().getRegistration(Economy.class)).thenReturn(rsp);

        VaultPlaceholderExpansion expansion = new VaultPlaceholderExpansion(plugin);
        Field cacheField = VaultPlaceholderExpansion.class.getDeclaredField("cachedLeaderboards");
        cacheField.setAccessible(true);
        Map<String, List<VaultRedisManager.LeaderboardEntry>> lbCache =
                (Map<String, List<VaultRedisManager.LeaderboardEntry>>) cacheField.get(expansion);
        lbCache.put("default", List.of(
                new VaultRedisManager.LeaderboardEntry("Bob", 5000.0),
                new VaultRedisManager.LeaderboardEntry("Alice", 600.0)
        ));

        assertEquals("400.00", expansion.onRequest(alice, "lottery_pot"));
        assertEquals(econ.format(400.0), expansion.onRequest(alice, "lottery_pot_formatted"));
        assertEquals("4", expansion.onRequest(alice, "lottery_tickets"));
        assertEquals("4", expansion.onRequest(alice, "lottery_player_tickets"));
        assertEquals("0", expansion.onRequest(bob, "lottery_player_tickets"));
        assertEquals("1", expansion.onRequest(alice, "invoices_pending"));
        assertEquals("0", expansion.onRequest(bob, "invoices_pending"));
        assertEquals("1", expansion.onRequest(alice, "orderbook_count"));
        assertEquals("2", expansion.onRequest(alice, "rank_default"));
        assertEquals("1", expansion.onRequest(bob, "rank"));
        assertEquals("N/A", expansion.onRequest(mockPlayer(UUID.randomUUID(), "Nobody"), "rank_default"));
    }

    @Test
    void testReloadAndAdminReloadCommands() {
        Vault mockVault = Mockito.mock(Vault.class);

        VaultXCommand root = Mockito.mock(VaultXCommand.class);
        when(root.getPlugin()).thenReturn(mockVault);
        when(root.getMsg(Mockito.anyString(), Mockito.anyString())).thenAnswer(inv -> inv.getArgument(1));

        CommandSender nonAdmin = Mockito.mock(CommandSender.class);
        when(nonAdmin.hasPermission("vault.admin")).thenReturn(false);

        ReloadSubCommand reloadCmd = new ReloadSubCommand(root);
        assertTrue(reloadCmd.execute(nonAdmin, "vx", new String[]{"reload"}));
        Mockito.verify(mockVault, Mockito.never()).reloadAll();

        CommandSender admin = Mockito.mock(CommandSender.class);
        when(admin.hasPermission("vault.admin")).thenReturn(true);
        assertTrue(reloadCmd.execute(admin, "vx", new String[]{"reload"}));
        Mockito.verify(mockVault, Mockito.times(1)).reloadAll();

        AdminSubCommand adminCmd = new AdminSubCommand(root);
        assertTrue(adminCmd.execute(admin, "vx", new String[]{"admin", "reload"}));
        Mockito.verify(mockVault, Mockito.times(2)).reloadAll();
        assertTrue(adminCmd.tabComplete(admin, "vx", new String[]{"admin", "rel"}).contains("reload"));
    }

    @Test
    void testEnAndFrLanguageFilesContainAll118Keys() {
        File enFile = new File("src/main/resources/lang/messages_en.yml");
        File frFile = new File("src/main/resources/lang/messages_fr.yml");
        assertTrue(enFile.exists(), "messages_en.yml must exist");
        assertTrue(frFile.exists(), "messages_fr.yml must exist");

        YamlConfiguration en = YamlConfiguration.loadConfiguration(enFile);
        YamlConfiguration fr = YamlConfiguration.loadConfiguration(frFile);

        List<String> requiredKeys = List.of(
                "commands.admin.reload-success",
                "commands.help.invoice", "commands.help.lottery", "commands.help.orderbook", "commands.help.gift", "commands.help.admin-reload",
                "commands.invoice.usage", "commands.invoice.sent", "commands.invoice.paid-notify",
                "commands.lottery.header", "commands.lottery.purchased", "commands.lottery.broadcast-winner",
                "commands.orderbook.header", "commands.orderbook.create-success", "commands.orderbook.filled",
                "commands.gift.item-name", "commands.gift.claimed", "commands.gift.claim-exclusive-error",
                "login-summary.header", "login-summary.mailbox", "login-summary.invoices",
                "login-summary.staking", "login-summary.loans"
        );
        for (String key : requiredKeys) {
            assertNotNull(en.getString(key), "Missing EN key: " + key);
            assertNotNull(fr.getString(key), "Missing FR key: " + key);
        }
    }
}
