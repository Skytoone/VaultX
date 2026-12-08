package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import net.milkbowl.vault.Vault;
import net.milkbowl.vault.bootstrap.ServiceRegistry;
import net.milkbowl.vault.economy.events.VaultTransactionEvent;
import net.milkbowl.vault.economy.service.BalanceCacheManager;
import net.milkbowl.vault.economy.service.CurrencyService;
import net.milkbowl.vault.economy.service.TransactionExecutorService;
import net.milkbowl.vault.listener.PhysicalEconomyListener;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.redis.RedisPayloadEncryptor;
import net.milkbowl.vault.redis.service.RedisScriptService;
import net.milkbowl.vault.redis.service.RedisSyncQueueService;
import net.milkbowl.vault.util.StripedLock;
import net.milkbowl.vault.util.UUIDCache;
import net.milkbowl.vault.util.VaultPlaceholderExpansion;
import net.milkbowl.vault.util.VaultXVisuals;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class PerformanceOptimizationsTest {

    private Plugin plugin;

    @BeforeEach
    void setUp() {
        Server server = Mockito.mock(Server.class);
        BukkitScheduler scheduler = Mockito.mock(BukkitScheduler.class);
        PluginManager pm = Mockito.mock(PluginManager.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getPluginManager()).thenReturn(pm);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXPerfTest"));
        try {
            Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {
            Server existing = Bukkit.getServer();
            if (existing != null) {
                if (existing.getPluginManager() == null) when(existing.getPluginManager()).thenReturn(pm);
                if (existing.getScheduler() == null) when(existing.getScheduler()).thenReturn(scheduler);
            }
        }

        plugin = Mockito.mock(Plugin.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("visuals.sounds.enabled", false);
        config.set("visuals.actionbar.enabled", false);
        config.set("advanced.resolve-caller-plugin", false);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXPerfTest"));
        VaultXVisuals.refreshConfig(config);
    }

    private OfflinePlayer mockPlayer(UUID uuid, String name) {
        OfflinePlayer p = Mockito.mock(OfflinePlayer.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        when(p.getPlayer()).thenReturn(null);
        return p;
    }

    @Test
    void testVaultXVisualsNotificationShortCircuit() {
        YamlConfiguration disabledCfg = new YamlConfiguration();
        disabledCfg.set("visuals.sounds.enabled", false);
        disabledCfg.set("visuals.actionbar.enabled", false);
        VaultXVisuals.refreshConfig(disabledCfg);
        assertFalse(VaultXVisuals.areNotificationsEnabled());

        YamlConfiguration enabledCfg = new YamlConfiguration();
        enabledCfg.set("visuals.sounds.enabled", true);
        enabledCfg.set("visuals.actionbar.enabled", false);
        VaultXVisuals.refreshConfig(enabledCfg);
        assertTrue(VaultXVisuals.areNotificationsEnabled());

        // Restore disabled for subsequent tests
        VaultXVisuals.refreshConfig(disabledCfg);
    }

    @Test
    void testStripedLockOrderingPreventsDeadlockUnderBidirectionalTransfers() throws Exception {
        StripedLock lock = new StripedLock();
        UUID aId = UUID.randomUUID();
        UUID bId = UUID.randomUUID();
        int idxA = lock.getStripeIndex(aId);
        int idxB = lock.getStripeIndex(bId);
        assertTrue(idxA >= 0 && idxA < 256);
        assertTrue(idxB >= 0 && idxB < 256);
        assertSame(lock.getLock(aId), lock.getLockByIndex(idxA));
        assertSame(lock.getLock(bId), lock.getLockByIndex(idxB));

        // Find two UUIDs guaranteed to map to distinct stripes with opposite UUID vs stripe ordering if possible
        UUID u1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID u2 = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        while (lock.getStripeIndex(u1) == lock.getStripeIndex(u2)) {
            u2 = UUID.randomUUID();
        }

        OfflinePlayer p1 = mockPlayer(u1, "P1");
        OfflinePlayer p2 = mockPlayer(u2, "P2");
        BalanceCacheManager cache = new BalanceCacheManager(plugin, false, false, 100, 1);
        TransactionExecutorService exec = new TransactionExecutorService(plugin, cache, false);

        Map<UUID, Double> balances = new ConcurrentHashMap<>();
        balances.put(u1, 10_000.0);
        balances.put(u2, 10_000.0);

        int threads = 8;
        int opsPerThread = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger failures = new AtomicInteger(0);

        for (int t = 0; t < threads; t++) {
            final boolean forward = (t % 2 == 0);
            pool.submit(() -> {
                try {
                    start.await();
                    OfflinePlayer from = forward ? p1 : p2;
                    OfflinePlayer to = forward ? p2 : p1;
                    for (int i = 0; i < opsPerThread; i++) {
                        EconomyResponse res = exec.executeTransaction(
                                from, to, 1.0, null, "TRANSFER",
                                VaultTransactionEvent.TransactionType.TRANSFER,
                                p -> balances.getOrDefault(p.getUniqueId(), 0.0),
                                c -> 0.0,
                                () -> {
                                    double fromBal = balances.get(from.getUniqueId()) - 1.0;
                                    double toBal = balances.get(to.getUniqueId()) + 1.0;
                                    balances.put(from.getUniqueId(), fromBal);
                                    balances.put(to.getUniqueId(), toBal);
                                    return new EconomyResponse(1.0, fromBal, EconomyResponse.ResponseType.SUCCESS, "");
                                }
                        );
                        if (!res.transactionSuccess()) {
                            failures.incrementAndGet();
                        }
                    }
                } catch (Throwable ex) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS), "Bidirectional transfers timed out (possible deadlock)");
        pool.shutdownNow();
        cache.shutdown();

        assertEquals(0, failures.get());
        assertEquals(20_000.0, balances.get(u1) + balances.get(u2), 1e-6);
    }

    @Test
    void testBalanceCacheManagerBoundedOfflineEvictionPreservesFreshEntries() {
        BalanceCacheManager cache = new BalanceCacheManager(plugin, true, false, 100, 1);
        try {
            long now = System.currentTimeMillis();
            long expiredTs = now - 60_000L;

            // Populate 4990 expired entries and 10 fresh entries
            for (int i = 0; i < 4990; i++) {
                UUID id = UUID.randomUUID();
                Map<String, BalanceCacheManager.CacheEntry> map = new ConcurrentHashMap<>();
                map.put("default", new BalanceCacheManager.CacheEntry(10.0, expiredTs));
                cache.getOfflineBalanceCache().put(id, map);
            }
            UUID freshUuid = UUID.randomUUID();
            Map<String, BalanceCacheManager.CacheEntry> freshMap = new ConcurrentHashMap<>();
            freshMap.put("default", new BalanceCacheManager.CacheEntry(999.0, now));
            cache.getOfflineBalanceCache().put(freshUuid, freshMap);
            for (int i = 0; i < 9; i++) {
                UUID id = UUID.randomUUID();
                Map<String, BalanceCacheManager.CacheEntry> map = new ConcurrentHashMap<>();
                map.put("default", new BalanceCacheManager.CacheEntry(50.0, now));
                cache.getOfflineBalanceCache().put(id, map);
            }
            assertEquals(5000, cache.getOfflineBalanceCache().size());

            // Inserting a new offline entry via updateCache should evict expired ones without wiping fresh ones
            OfflinePlayer newcomer = mockPlayer(UUID.randomUUID(), "Newcomer");
            when(newcomer.isOnline()).thenReturn(false);
            cache.updateCache(newcomer, "default", 123.0);

            assertTrue(cache.getOfflineBalanceCache().containsKey(freshUuid),
                    "Fresh offline entry must not be wiped by full clear()");
            assertTrue(cache.getOfflineBalanceCache().containsKey(newcomer.getUniqueId()));
            assertEquals(11, cache.getOfflineBalanceCache().size());
        } finally {
            cache.shutdown();
        }
    }

    @Test
    void testLotteryZeroAllocationWeightedDraw() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(10_000.0);
        LotteryManager lottery = new LotteryManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        assertTrue(lottery.buyTickets(alice, 5, econ).transactionSuccess());
        assertTrue(lottery.buyTickets(bob, 15, econ).transactionSuccess());
        assertEquals(20, lottery.getTotalTickets());
        assertEquals(2000.0, lottery.getCurrentPot(), 1e-6);

        LotteryManager.DrawResult result = lottery.drawWinner(econ);
        assertTrue(result.drawn());
        assertTrue(result.winnerUuid().equals(alice.getUniqueId()) || result.winnerUuid().equals(bob.getUniqueId()));
        assertEquals(2000.0, result.grossPot(), 1e-6);
        assertEquals(200.0, result.burnedTax(), 1e-6);
        assertEquals(1800.0, result.netPayout(), 1e-6);
        assertEquals(0, lottery.getTotalTickets());
        assertEquals(0.0, lottery.getCurrentPot(), 1e-6);
    }

    @Test
    @SuppressWarnings("unchecked")
    void testInvoiceTargetIndexIsolationAndLazyExpiration() throws Exception {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(500.0);
        InvoiceManager invoices = new InvoiceManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");
        OfflinePlayer charlie = mockPlayer(UUID.randomUUID(), "Charlie");

        var invBob = invoices.createInvoice(alice, bob, 50.0, "default", "Rent");
        var invCharlie = invoices.createInvoice(alice, charlie, 75.0, "default", "Food");
        assertNotNull(invBob);
        assertNotNull(invCharlie);

        assertEquals(1, invoices.getPendingInvoices(bob.getUniqueId()).size());
        assertEquals(invBob.id(), invoices.getPendingInvoices(bob.getUniqueId()).get(0).id());
        assertEquals(1, invoices.getPendingInvoices(charlie.getUniqueId()).size());

        // Inject an already-expired invoice for Bob and verify lazy cleanup in getPendingInvoices
        Field invField = InvoiceManager.class.getDeclaredField("invoices");
        invField.setAccessible(true);
        Map<String, InvoiceManager.InvoiceRecord> invMap = (Map<String, InvoiceManager.InvoiceRecord>) invField.get(invoices);
        Field idxField = InvoiceManager.class.getDeclaredField("invoicesByTarget");
        idxField.setAccessible(true);
        Map<UUID, Set<String>> idxMap = (Map<UUID, Set<String>>) idxField.get(invoices);

        String expiredId = "exp00001";
        InvoiceManager.InvoiceRecord expired = new InvoiceManager.InvoiceRecord(
                expiredId, alice.getUniqueId(), "Alice", bob.getUniqueId(), "Bob",
                25.0, "default", "Expired", 1L, 2L);
        invMap.put(expiredId, expired);
        idxMap.get(bob.getUniqueId()).add(expiredId);

        List<InvoiceManager.InvoiceRecord> bobPending = invoices.getPendingInvoices(bob.getUniqueId());
        assertEquals(1, bobPending.size());
        assertEquals(invBob.id(), bobPending.get(0).id());
        assertFalse(invMap.containsKey(expiredId));

        assertTrue(invoices.payInvoice(bob, invBob.id(), econ).transactionSuccess());
        assertTrue(invoices.getPendingInvoices(bob.getUniqueId()).isEmpty());
        assertFalse(idxMap.containsKey(bob.getUniqueId()));
    }

    @Test
    void testGiftManagerFastPathSkipsNonChestItems() {
        GiftManager gifts = new GiftManager(null);
        ItemStack stone = Mockito.mock(ItemStack.class);
        when(stone.getType()).thenReturn(Material.STONE);
        assertNull(gifts.extractGiftId(stone));
        assertNull(gifts.extractGiftId(null));

        Player clicker = Mockito.mock(Player.class);
        PlayerInteractEvent event = Mockito.spy(new PlayerInteractEvent(clicker, Action.RIGHT_CLICK_AIR, stone, null, null));
        assertDoesNotThrow(() -> gifts.onPlayerInteract(event));
        Mockito.verify(event, Mockito.never()).setCancelled(true);
        Mockito.verify(stone, Mockito.never()).hasItemMeta();
    }

    @Test
    void testRedisSyncQueueNormalizesCurrencyCaseAndFlushesLowercase() {
        LocalFailoverManager failover = Mockito.mock(LocalFailoverManager.class);
        ScheduledExecutorService schedExec = Mockito.mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> mockFuture = Mockito.mock(ScheduledFuture.class);
        Mockito.doReturn(mockFuture).when(schedExec).schedule(
                Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.any(TimeUnit.class));

        RedisSyncQueueService queueSvc = new RedisSyncQueueService(
                null, "srv1", "vaultx:sync", Mockito.mock(RedisPayloadEncryptor.class),
                failover, schedExec, Mockito.mock(RedisScriptService.class));

        UUID playerUuid = UUID.randomUUID();
        queueSvc.queueBalancePublish(playerUuid, "GeMs", 100.0, false);
        queueSvc.queueBalancePublish(playerUuid, "gems", 250.0, false);
        queueSvc.flushAndClear(false);

        Mockito.verify(failover, Mockito.times(1)).queueBalanceSync(playerUuid, "gems", 250.0);
        Mockito.verify(failover, Mockito.never()).queueBalanceSync(Mockito.eq(playerUuid), Mockito.eq("GeMs"), Mockito.anyDouble());
    }

    @Test
    void testOptimizedEconomyHasUsesMoneyMathRounding() {
        MultiCurrencyEconomy delegate = VaultXTestKit.createMockEconomy(0.0);
        OfflinePlayer player = mockPlayer(UUID.randomUUID(), "PrecisionPlayer");
        delegate.depositPlayer(player, 9.999999999999998);
        delegate.depositCurrencyPlayer(player, "gems", 9.999999999999998);

        OptimizedEconomy econ = new OptimizedEconomy(plugin, delegate, false, false, false, 100, 1, false);
        try {
            assertTrue(econ.has(player, 10.0), "has() must align with MoneyMath.compare(9.999999999999998, 10.0) == 0");
            assertTrue(econ.hasCurrency(player, "gems", 10.0), "hasCurrency() must align with MoneyMath.compare");
            assertFalse(econ.has(player, 10.01));
        } finally {
            econ.shutdown();
        }
    }

    @Test
    void testUUIDCacheDeduplicatesInFlightAsyncLookups() {
        Server server = Bukkit.getServer();
        boolean prevPrimary = server.isPrimaryThread();
        when(server.isPrimaryThread()).thenReturn(true);
        PluginManager pm = server.getPluginManager();
        when(pm.getPlugin("Vault")).thenReturn(plugin);
        BukkitScheduler scheduler = server.getScheduler();

        UUID unknownUuid = UUID.randomUUID();
        String unknownName = "NonExistentPlayer_" + unknownUuid.toString().substring(0, 6);

        try {
            int beforeUuidCalls = (int) Mockito.mockingDetails(scheduler).getInvocations().stream()
                    .filter(inv -> inv.getMethod().getName().equals("runTaskAsynchronously")).count();

            for (int i = 0; i < 5; i++) {
                assertNull(UUIDCache.getName(unknownUuid));
                assertNull(UUIDCache.getOfflinePlayerFast(unknownName));
            }

            int afterUuidCalls = (int) Mockito.mockingDetails(scheduler).getInvocations().stream()
                    .filter(inv -> inv.getMethod().getName().equals("runTaskAsynchronously")).count();

            // At most 1 async task for the UUID lookup + 1 async task for the name lookup
            assertEquals(2, afterUuidCalls - beforeUuidCalls);
        } finally {
            when(server.isPrimaryThread()).thenReturn(prevPrimary);
            UUIDCache.cleanup();
        }
    }

    @Test
    void testVaultPlaceholderExpansionFormatsSignedPercent() throws Exception {
        var method = VaultPlaceholderExpansion.class.getDeclaredMethod("formatSignedPercent", double.class);
        method.setAccessible(true);
        assertEquals("+12.5%", method.invoke(null, 12.5));
        assertEquals("-5.0%", method.invoke(null, -5.0));
        assertEquals("+0.0%", method.invoke(null, -0.0001));
    }

    @Test
    void testServiceRegistryShutdownClearsAndNullsNewManagers() {
        Server server = Bukkit.getServer();
        org.bukkit.plugin.ServicesManager sm = Mockito.mock(org.bukkit.plugin.ServicesManager.class);
        when(server.getServicesManager()).thenReturn(sm);
        when(plugin.getServer()).thenReturn(server);

        ServiceRegistry reg = new ServiceRegistry();
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(500.0);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        InvoiceManager inv = new InvoiceManager(null);
        inv.createInvoice(alice, bob, 10.0, "default", "test");
        LotteryManager lot = new LotteryManager(null);
        lot.buyTickets(alice, 1, econ);
        CurrencyOrderBookManager book = new CurrencyOrderBookManager(null);
        book.createOrder(alice, "gems", 10.0, "tokens", 20.0, econ);
        GiftManager gift = new GiftManager(null);
        gift.createGiftRecord(alice, bob, "default", 10.0, "hi", econ);

        reg.setInvoiceManager(inv);
        reg.setLotteryManager(lot);
        reg.setCurrencyOrderBookManager(book);
        reg.setGiftManager(gift);

        reg.shutdownAll(plugin);

        assertNull(reg.getInvoiceManager());
        assertNull(reg.getLotteryManager());
        assertNull(reg.getCurrencyOrderBookManager());
        assertNull(reg.getGiftManager());
        assertTrue(inv.getPendingInvoices(bob.getUniqueId()).isEmpty());
        assertEquals(0, lot.getTotalTickets());
        assertEquals(0.0, lot.getCurrentPot(), 1e-6);
        assertTrue(book.getActiveOrders().isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testBlackMarketManagerBoundsOfflineDirtyBalances() throws Exception {
        BlackMarketManager bm = new BlackMarketManager(plugin);
        Field field = BlackMarketManager.class.getDeclaredField("dirtyBalances");
        field.setAccessible(true);
        Map<UUID, Double> map = (Map<UUID, Double>) field.get(bm);

        for (int i = 0; i < 5010; i++) {
            OfflinePlayer p = mockPlayer(UUID.randomUUID(), "Offline_" + i);
            bm.setDirtyBalance(p, 100.0);
        }

        assertTrue(map.size() < 5000, "dirtyBalances should evict offline entries once cap is reached");
    }

    @Test
    @SuppressWarnings("unchecked")
    void testDynamicTaxCacheIsBounded() throws Exception {
        Field field = Vault.class.getDeclaredField("dynamicTaxCache");
        field.setAccessible(true);
        Map<String, Double> taxCache = (Map<String, Double>) field.get(null);
        taxCache.clear();
        try {
            for (int i = 0; i < 300; i++) {
                Vault.updateDynamicTaxCacheFromSync("key_" + i, i * 0.1);
            }
            assertTrue(taxCache.size() <= 256, "dynamicTaxCache must stay bounded at <= 256");
        } finally {
            taxCache.clear();
        }
    }

    @Test
    void testCurrencyServiceStaticThreadLocalFormatsDistinctConfigs() {
        Plugin p1 = Mockito.mock(Plugin.class);
        YamlConfiguration c1 = new YamlConfiguration();
        c1.set("formatting.symbol", "$");
        c1.set("formatting.symbol-position", "AFTER");
        c1.set("formatting.decimal-separator", ".");
        c1.set("formatting.thousands-separator", ",");
        c1.set("formatting.decimal-places", 2);
        when(p1.getConfig()).thenReturn(c1);

        Plugin p2 = Mockito.mock(Plugin.class);
        YamlConfiguration c2 = new YamlConfiguration();
        c2.set("formatting.symbol", "€");
        c2.set("formatting.symbol-position", "AFTER");
        c2.set("formatting.decimal-separator", ",");
        c2.set("formatting.thousands-separator", " ");
        c2.set("formatting.decimal-places", 1);
        when(p2.getConfig()).thenReturn(c2);

        CurrencyService s1 = new CurrencyService(p1);
        CurrencyService s2 = new CurrencyService(p2);

        assertEquals("1,234.50$", s1.format(1234.5, null));
        assertEquals("1 234,5€", s2.format(1234.5, null));
        assertEquals("1,234.50$", s1.format(1234.5, null));
    }

    @Test
    void testPhysicalEconomyListenerSkipsGetStateForNonSignBlocks() {
        Vault mockVault = Mockito.mock(Vault.class);
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("atms.enabled", true);
        cfg.set("checks.enabled", true);
        when(mockVault.getConfig()).thenReturn(cfg);

        PhysicalEconomyListener listener = new PhysicalEconomyListener(mockVault);
        Player player = Mockito.mock(Player.class);
        Block chestBlock = Mockito.mock(Block.class);
        when(chestBlock.getType()).thenReturn(Material.CHEST);

        PlayerInteractEvent rightClickChest = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, chestBlock, null);
        listener.onPlayerInteract(rightClickChest);
        Mockito.verify(chestBlock, Mockito.never()).getState();

        Block signBlock = Mockito.mock(Block.class);
        when(signBlock.getType()).thenReturn(Material.SIGN);
        PlayerInteractEvent leftClickSign = new PlayerInteractEvent(player, Action.LEFT_CLICK_BLOCK, null, signBlock, null);
        listener.onPlayerInteract(leftClickSign);
        Mockito.verify(signBlock, Mockito.never()).getState();
    }

    @Test
    void testCurrencyServiceCachesDelegateMethodsAndFormatsShortNegativeNumbers() {
        Plugin p = Mockito.mock(Plugin.class);
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("formatting.symbol", "$");
        cfg.set("formatting.symbol-position", "AFTER");
        cfg.set("formatting.use-short-format", true);
        cfg.set("formatting.decimal-separator", ".");
        cfg.set("formatting.thousands-separator", ",");
        cfg.set("formatting.decimal-places", 2);
        when(p.getConfig()).thenReturn(cfg);

        CurrencyService svc = new CurrencyService(p);
        assertEquals("1.50k$", svc.format(1500.0, null));
        assertEquals("-2.50M$", svc.format(-2_500_000.0, null));

        Economy plainDelegate = Mockito.mock(Economy.class);
        OfflinePlayer player = mockPlayer(UUID.randomUUID(), "DelegatePlayer");
        when(plainDelegate.getBalance(player, "gems")).thenReturn(42.0);
        when(plainDelegate.getBalance("DelegatePlayer", "gems")).thenReturn(99.0);
        EconomyResponse wRes = new EconomyResponse(10.0, 32.0, EconomyResponse.ResponseType.SUCCESS, "");
        EconomyResponse dRes = new EconomyResponse(10.0, 52.0, EconomyResponse.ResponseType.SUCCESS, "");
        when(plainDelegate.withdrawPlayer(player, "gems", 10.0)).thenReturn(wRes);
        when(plainDelegate.depositPlayer(player, "gems", 10.0)).thenReturn(dRes);
        when(plainDelegate.hasAccount(player, "gems")).thenReturn(true);

        assertEquals(42.0, svc.invokeDelegateGetCurrencyBalance(plainDelegate, player, "gems"));
        assertEquals(99.0, svc.invokeDelegateGetCurrencyBalance(plainDelegate, "DelegatePlayer", "gems"));
        assertSame(wRes, svc.invokeDelegateWithdrawCurrency(plainDelegate, player, "gems", 10.0));
        assertSame(dRes, svc.invokeDelegateDepositCurrency(plainDelegate, player, "gems", 10.0));
        assertTrue(svc.hasCurrencyAccount(plainDelegate, player, "gems"));
    }

    @Test
    void testDatabaseConnectionManagerAppliesSqlitePragmasAcrossPool(@TempDir Path tempDir) throws Exception {
        Plugin dbPlugin = Mockito.mock(Plugin.class);
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("storage.type", "sqlite");
        when(dbPlugin.getConfig()).thenReturn(cfg);
        when(dbPlugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(dbPlugin.getLogger()).thenReturn(Logger.getLogger("VaultXSqliteTest"));

        DatabaseConnectionManager dbMgr = new DatabaseConnectionManager(dbPlugin);
        try (Connection c1 = dbMgr.acquireConnection();
             Connection c2 = dbMgr.acquireConnection()) {
            for (Connection c : new Connection[]{c1, c2}) {
                try (Statement st = c.createStatement()) {
                    try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                        assertTrue(rs.next());
                        assertEquals("wal", rs.getString(1).toLowerCase());
                    }
                    try (ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                        assertTrue(rs.next());
                        assertEquals(1, rs.getInt(1), "synchronous=NORMAL should be 1 on every pooled connection");
                    }
                }
            }
        } finally {
            dbMgr.close();
        }
    }
}
