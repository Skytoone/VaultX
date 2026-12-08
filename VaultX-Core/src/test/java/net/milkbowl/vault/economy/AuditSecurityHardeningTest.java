package net.milkbowl.vault.economy;

import net.milkbowl.vault.Vault;
import net.milkbowl.vault.discord.DiscordManager;
import net.milkbowl.vault.economy.service.BankEconomyService;
import net.milkbowl.vault.model.BankShareholderRecord;
import net.milkbowl.vault.model.MailRecord;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.util.VaultXGUI;
import net.milkbowl.vault.util.VaultXVisuals;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

class AuditSecurityHardeningTest {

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
        when(inlineScheduler.runTaskTimerAsynchronously(any(Plugin.class), any(Runnable.class), Mockito.anyLong(), Mockito.anyLong()))
                .thenReturn(Mockito.mock(BukkitTask.class));

        when(server.getScheduler()).thenReturn(inlineScheduler);
        when(server.getPluginManager()).thenReturn(pm);
        when(server.getServicesManager()).thenReturn(sm);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXAuditTest"));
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
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXAuditTest"));
        config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        config.set("storage.sync-provider", "none");
        config.set("visuals.sounds.enabled", false);
        config.set("visuals.actionbar.enabled", false);
        config.set("stocks.dividends.pool-percent", 10.0);
        when(plugin.getConfig()).thenReturn(config);
        VaultXVisuals.refreshConfig(config);

        failoverManager = new LocalFailoverManager(plugin);
        Vault.getServiceRegistry().setFailoverManager(failoverManager);
    }

    @AfterEach
    void tearDown() {
        if (failoverManager != null) {
            failoverManager.close();
        }
        Vault.getServiceRegistry().setFailoverManager(null);
        if (Bukkit.getServer() != null) {
            when(Bukkit.getServer().getScheduler()).thenReturn(previousScheduler);
        }
    }

    @Test
    void testAtomicEscrowTransitionPreventsDoubleRelease() {
        UUID sender = UUID.randomUUID();
        UUID receiver = UUID.randomUUID();
        String escrowId = "esc_atomic_1";
        long timeoutAt = System.currentTimeMillis() + 60_000L;

        failoverManager.saveLocalEscrow(escrowId, sender, receiver, 500.0, "default", "PENDING", timeoutAt);

        assertTrue(failoverManager.transitionEscrowStatusAtomic(escrowId, "PENDING", "COMPLETED"));
        assertFalse(failoverManager.transitionEscrowStatusAtomic(escrowId, "PENDING", "COMPLETED"));
        assertFalse(failoverManager.transitionEscrowStatusAtomic(escrowId, "PENDING", "REFUNDED"));

        var loaded = failoverManager.getLocalEscrow(escrowId);
        assertNotNull(loaded);
        assertEquals("COMPLETED", loaded.status);
    }

    @Test
    void testAtomicStockShareAddAndDeductPreventOverdraftAndLostUpdates() {
        UUID playerUuid = UUID.randomUUID();

        failoverManager.addPlayerStockSharesAtomic(playerUuid, "gold", 3.0);
        failoverManager.addPlayerStockSharesAtomic(playerUuid, "gold", 2.0);
        assertEquals(5.0, failoverManager.getPlayerStockShares(playerUuid, "gold"), 1e-6);

        assertFalse(failoverManager.deductPlayerStockSharesAtomic(playerUuid, "gold", 6.0));
        assertEquals(5.0, failoverManager.getPlayerStockShares(playerUuid, "gold"), 1e-6);

        assertTrue(failoverManager.deductPlayerStockSharesAtomic(playerUuid, "gold", 4.0));
        assertEquals(1.0, failoverManager.getPlayerStockShares(playerUuid, "gold"), 1e-6);
    }

    @Test
    void testPayDividendsDoesNotCreateMoneyWhenBankWithdrawFails() {
        UUID shareholderUuid = UUID.randomUUID();
        failoverManager.createBankAccount("GuildBank", shareholderUuid);
        failoverManager.addBankMember("GuildBank", shareholderUuid, "OWNER");
        failoverManager.saveBankBalance("GuildBank", 1000.0);
        failoverManager.updatePlayerStockShares(shareholderUuid, "bank:guildbank", 50.0);

        List<BankShareholderRecord> holders = failoverManager.getBankShareholders();
        assertFalse(holders.isEmpty(), "Bank shareholder must exist");

        Economy mockEcon = Mockito.mock(Economy.class);
        when(mockEcon.bankBalance("guildbank")).thenReturn(new EconomyResponse(0, 1000.0, EconomyResponse.ResponseType.SUCCESS, ""));
        when(mockEcon.bankWithdraw(anyString(), anyDouble()))
                .thenReturn(new EconomyResponse(0, 1000.0, EconomyResponse.ResponseType.FAILURE, "Insufficient bank funds"));

        RegisteredServiceProvider<Economy> rsp = Mockito.mock(RegisteredServiceProvider.class);
        when(rsp.getProvider()).thenReturn(mockEcon);
        when(Bukkit.getServer().getServicesManager().getRegistration(Economy.class)).thenReturn(rsp);

        StockExchangeManager sem = new StockExchangeManager(plugin);
        try {
            sem.payDividends();
            Mockito.verify(mockEcon, Mockito.never()).depositPlayer(any(OfflinePlayer.class), anyDouble());
        } finally {
            sem.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testDiscordLinkAccountConsumesCodeAtomicallyAndFallsBackToSql() throws Exception {
        DiscordManager dm = new DiscordManager(plugin);
        UUID playerUuid = UUID.randomUUID();
        String code = dm.generateLinkCode(playerUuid);
        assertNotNull(code);

        assertTrue(dm.linkAccount(code, "User#1234"));
        assertFalse(dm.linkAccount(code, "Attacker#9999"));
        assertEquals("User#1234", dm.getLinkedDiscordTag(playerUuid));

        // Simulate cache eviction from RAM: SQL fallback must still resolve the tag
        Field cacheField = DiscordManager.class.getDeclaredField("linkedAccounts");
        cacheField.setAccessible(true);
        ((Map<UUID, String>) cacheField.get(dm)).clear();
        assertEquals("User#1234", dm.getLinkedDiscordTag(playerUuid));
    }

    @Test
    void testVaultXGuiSlotBindingsPriorityAndCooldown() throws NoSuchMethodException {
        Method clickMethod = VaultXGUI.class.getMethod("onInventoryClick", InventoryClickEvent.class);
        EventHandler handlerAnn = clickMethod.getAnnotation(EventHandler.class);
        assertNotNull(handlerAnn);
        assertEquals(EventPriority.HIGHEST, handlerAnn.priority());

        var mailHolder = new VaultXGUI.GUIMailboxHolder();
        assertTrue(mailHolder instanceof VaultXGUI.VaultXGuiHolder);
        MailRecord mail = new MailRecord(42, UUID.randomUUID(), "Alice", "Gift", 150.0, "default", "PENDING", System.currentTimeMillis());
        mailHolder.putMail(10, mail);
        assertSame(mail, mailHolder.getMail(10));

        var escrowHolder = new VaultXGUI.GUIEscrowHolder();
        assertTrue(escrowHolder instanceof VaultXGUI.VaultXGuiHolder);
        escrowHolder.putEscrowId(11, "esc_123");
        assertEquals("esc_123", escrowHolder.getEscrowId(11));

        var loanHolder = new VaultXGUI.GUILoansHolder();
        assertTrue(loanHolder instanceof VaultXGUI.VaultXGuiHolder);
        loanHolder.putLoanId(12, "loan_abc");
        assertEquals("loan_abc", loanHolder.getLoanId(12));

        VaultXGUI gui = new VaultXGUI(plugin);
        try {
            Player player = Mockito.mock(Player.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());

            Inventory inv = Mockito.mock(Inventory.class);
            when(inv.getHolder()).thenReturn(new VaultXGUI.GUIAdminStatsHolder());
            when(inv.getSize()).thenReturn(36);

            ItemStack item = Mockito.mock(ItemStack.class);
            when(item.getType()).thenReturn(Material.BARRIER);

            InventoryClickEvent click = Mockito.mock(InventoryClickEvent.class);
            when(click.getInventory()).thenReturn(inv);
            when(click.getRawSlot()).thenReturn(31);
            when(click.getWhoClicked()).thenReturn(player);
            when(click.getCurrentItem()).thenReturn(item);

            // First click cancels event and triggers openDashboard (-> ServicesManager lookup once);
            // second immediate click cancels event but is debounced by the 200ms cooldown.
            gui.onInventoryClick(click);
            gui.onInventoryClick(click);
            Mockito.verify(click, Mockito.times(2)).setCancelled(true);
            Mockito.verify(Bukkit.getServer().getServicesManager(), Mockito.times(1)).getRegistration(Economy.class);
        } finally {
            gui.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBankEconomyServiceDoesNotCacheMissingZeroBalanceBanks() throws Exception {
        BankEconomyService bankService = new BankEconomyService(plugin, true);
        for (int i = 0; i < 50; i++) {
            assertEquals(0.0, bankService.getBankBalanceNative("nonexistent_bank_" + i), 1e-6);
        }
        Field field = BankEconomyService.class.getDeclaredField("bankBalances");
        field.setAccessible(true);
        Map<String, Double> map = (Map<String, Double>) field.get(bankService);
        assertEquals(0, map.size(), "Non-existent banks with 0.0 balance must not be retained in RAM cache");
    }

    @Test
    void testEscrowNullIdGuardAndPlaceholderCacheClearer() throws Exception {
        var escrowManager = new net.milkbowl.vault.redis.EscrowManager(plugin);
        try {
            var resNull = escrowManager.releaseEscrow(null, null).get();
            assertFalse(resNull.success);
            var resBlank = escrowManager.refundEscrow("  ", null).get();
            assertFalse(resBlank.success);
        } finally {
            escrowManager.close();
        }

        int[] cleared = {0};
        Vault.getServiceRegistry().setPlaceholderCacheClearer(() -> cleared[0]++);
        Vault.getServiceRegistry().clearPlaceholderCaches();
        assertEquals(1, cleared[0]);
        Vault.getServiceRegistry().setPlaceholderCacheClearer(null);
    }
}
