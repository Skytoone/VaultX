package net.milkbowl.vault.economy;

import net.milkbowl.vault.economy.VaultAMMExchangeAPI.LiquidityPool;
import net.milkbowl.vault.economy.VaultAMMExchangeAPI.SwapQuote;
import net.milkbowl.vault.economy.VaultMultiSigAPI.MultiSigAccountDetails;
import net.milkbowl.vault.economy.VaultMultiSigAPI.MultiSigResult;
import net.milkbowl.vault.economy.events.VaultPlayerFreezeEvent;
import net.milkbowl.vault.economy.events.VaultPreTransactionEvent;
import net.milkbowl.vault.economy.service.AdvancedBankingService;
import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.persistence.repository.EnterpriseBankingRepository;
import net.milkbowl.vault.redis.LocalFailoverManager;
import net.milkbowl.vault.redis.RedisPayloadEncryptor;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VaultXCoreFixesTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private LocalFailoverManager failoverManager;
    private ExecutorService executor;

    @BeforeEach
    void setUp() {
        org.bukkit.Server server = Mockito.mock(org.bukkit.Server.class);
        org.bukkit.scheduler.BukkitScheduler scheduler = Mockito.mock(org.bukkit.scheduler.BukkitScheduler.class);
        org.bukkit.plugin.PluginManager pm = Mockito.mock(org.bukkit.plugin.PluginManager.class);
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getPluginManager()).thenReturn(pm);
        when(server.getLogger()).thenReturn(Logger.getLogger("VaultXCoreFixesTest"));
        when(server.getOfflinePlayer(Mockito.any(UUID.class))).thenAnswer(inv -> {
            OfflinePlayer op = Mockito.mock(OfflinePlayer.class);
            when(op.getUniqueId()).thenReturn(inv.getArgument(0));
            return op;
        });
        try {
            org.bukkit.Bukkit.setServer(server);
        } catch (UnsupportedOperationException ignored) {
            // Another test already registered a mocked Bukkit.Server; ensure its PluginManager & Scheduler are stubbed
            org.bukkit.Server existing = org.bukkit.Bukkit.getServer();
            if (existing != null) {
                if (existing.getPluginManager() == null) {
                    when(existing.getPluginManager()).thenReturn(pm);
                }
                if (existing.getScheduler() == null) {
                    when(existing.getScheduler()).thenReturn(scheduler);
                }
            }
        }

        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXCoreFixesTest"));

        YamlConfiguration config = new YamlConfiguration();
        config.set("storage.type", "sqlite");
        config.set("storage.sync-provider", "none");
        when(plugin.getConfig()).thenReturn(config);

        failoverManager = new LocalFailoverManager(plugin);
        net.milkbowl.vault.Vault.getServiceRegistry().setFailoverManager(failoverManager);
        executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdownNow();
        }
        if (failoverManager != null) {
            failoverManager.close();
        }
        net.milkbowl.vault.Vault.getServiceRegistry().setFailoverManager(null);
    }

    @Test
    void testRedisEncryptorRoundTripAndTamperRejection() {
        RedisPayloadEncryptor encryptor = new RedisPayloadEncryptor("SuperSecretStrongPassphrase2026!");
        assertTrue(encryptor.isEnabled());

        String raw = "server-1:123e4567:dollars:5000.0";
        String enc = encryptor.encrypt(raw);
        assertNotNull(enc);
        assertTrue(enc.startsWith("ENC:"));
        assertNotEquals(raw, enc);
        assertEquals(raw, encryptor.decrypt(enc));

        // Plaintext payload must be rejected when encryption is enabled
        assertNull(encryptor.decrypt("unencrypted:payload"));

        // Tampered ciphertext must be rejected (GCM authentication failure)
        String tampered = enc.substring(0, enc.length() - 4) + "AAAA";
        assertNull(encryptor.decrypt(tampered));
    }

    @Test
    void testAtomicCheckClaimPreventsDoubleRedemption() throws InterruptedException {
        String checkId = UUID.randomUUID().toString();
        UUID creator = UUID.randomUUID();
        failoverManager.saveCheck(checkId, 250.0, "default", creator);

        net.milkbowl.vault.model.LocalCheckRecord record = failoverManager.getCheck(checkId);
        assertNotNull(record);
        assertEquals("ACTIVE", record.status);
        assertTrue(record.createdAt > 0, "Check createdAt timestamp should be persisted");

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger successes = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    if (failoverManager.claimCheckAtomic(checkId)) {
                        successes.incrementAndGet();
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await();
        pool.shutdown();

        assertEquals(1, successes.get(), "Exactly one thread must succeed in claiming the check atomically");
        assertEquals("CLAIMED", failoverManager.getCheck(checkId).status);
    }

    @Test
    void testAmmConstantProductQuoteAndPersistence() {
        AdvancedBankingService adv = new AdvancedBankingService(executor);
        try {
            LiquidityPool pool = adv.createPoolAsync("dollars", "gems", 1000.0, 1000.0, 0.3).join();
            assertNotNull(pool);
            assertEquals("pool_dollars_gems", pool.poolId);

            // Constant product formula: effectiveIn = 100 * (1 - 0.003) = 99.7
            // amountOut = (1000 * 99.7) / (1000 + 99.7) = 90.661089...
            SwapQuote quote = adv.getSwapQuoteAsync(pool.poolId, "dollars", 100.0).join();
            assertNotNull(quote);
            assertEquals("gems", quote.currencyOut);
            assertEquals(0.3, quote.feeAmount, 0.0001);
            assertEquals((1000.0 * 99.7) / 1099.7, quote.amountOut, 0.0001);
            assertTrue(quote.priceImpactPercentage > 0.0);

            // Verify persistence in DB
            EnterpriseBankingRepository repo = failoverManager.getEnterpriseBankingRepository();
            assertTrue(repo.loadAllAmmPools().containsKey(pool.poolId));
        } finally {
            adv.shutdown();
        }
    }

    @Test
    void testMultiSigAccountCreationAndValidation() {
        AdvancedBankingService adv = new AdvancedBankingService(executor);
        try {
            UUID officer1 = UUID.randomUUID();
            UUID officer2 = UUID.randomUUID();

            // Invalid required signatures (> members) must fail
            MultiSigResult bad = adv.createAccountAsync("Bad Vault", "dollars", List.of(officer1), 2).join();
            assertFalse(bad.success);

            MultiSigResult created = adv.createAccountAsync("Guild Treasury", "dollars", List.of(officer1, officer2), 2).join();
            assertTrue(created.success);
            assertNotNull(created.txId);

            MultiSigAccountDetails details = adv.getAccountDetailsAsync(created.txId).join();
            assertNotNull(details);
            assertEquals("Guild Treasury", details.name);
            assertEquals(2, details.requiredSignatures);
            assertEquals(2, details.memberUuids.size());

            // Persisted in DB
            assertTrue(failoverManager.getEnterpriseBankingRepository().loadAllMultiSigAccounts().containsKey(created.txId));
        } finally {
            adv.shutdown();
        }
    }

    @Test
    void testAsyncSafeEventsConstructWithoutThrowing() {
        OfflinePlayer player = Mockito.mock(OfflinePlayer.class);
        when(player.getName()).thenReturn("TestPlayer");

        VaultPreTransactionEvent preEvent = new VaultPreTransactionEvent(
                player, 100.0, "default", VaultPreTransactionEvent.TransactionType.DEPOSIT, "TestPlugin");
        assertTrue(preEvent.isAsynchronous());

        VaultPlayerFreezeEvent freezeEvent = new VaultPlayerFreezeEvent(player, "Test reason");
        assertTrue(freezeEvent.isAsynchronous());
    }

    @Test
    void testSnapshotRestoreSetsExactBalanceInsteadOfDepositing() {
        AdvancedBankingService adv = new AdvancedBankingService(executor);
        try {
            UUID playerUuid = UUID.randomUUID();
            java.util.Map<UUID, java.util.Map<String, Double>> snapData = new java.util.HashMap<>();
            snapData.put(playerUuid, java.util.Map.of("default", 500.0, "gems", 25.0));
            failoverManager.createSnapshot("snap_test_1", "Before dupe", System.currentTimeMillis(), 1, 525.0, snapData);

            // Simulate player having duped balance (999999.0) and verify restore calls exact set (500.0 / 25.0)
            java.util.Map<String, Double> liveBalances = new java.util.HashMap<>();
            liveBalances.put("default", 999999.0);
            liveBalances.put("gems", 88888.0);

            net.milkbowl.vault.economy.service.BalanceCacheManager cacheManager =
                    new net.milkbowl.vault.economy.service.BalanceCacheManager(plugin, false, false, 20, 5);
            try {
                boolean ok = adv.restorePlayerSnapshotAsync(playerUuid, "snap_test_1", cacheManager,
                        (op, entry) -> liveBalances.put(entry.getKey().toLowerCase(), entry.getValue())).join();
                assertTrue(ok);
                assertEquals(500.0, liveBalances.get("default"), 0.001);
                assertEquals(25.0, liveBalances.get("gems"), 0.001);
            } finally {
                cacheManager.shutdown();
            }
        } finally {
            adv.shutdown();
        }
    }

    @Test
    void testMoneyMathEliminatesFloatingPointDrift() {
        assertEquals(0.3, net.milkbowl.vault.util.MoneyMath.add(0.1, 0.2));
        assertEquals(0.0, net.milkbowl.vault.util.MoneyMath.subtractNonNegative(10.0, 25.0));
        assertEquals(2.5, net.milkbowl.vault.util.MoneyMath.percent(100.0, 2.5));
        assertEquals(12345L, net.milkbowl.vault.util.MoneyMath.toCents(123.45));
        assertEquals(123.45, net.milkbowl.vault.util.MoneyMath.fromCents(12345L));
    }

    @Test
    void testTextFormatterHexAndLegacyColors() {
        String formatted = net.milkbowl.vault.util.TextFormatter.format("&#FF5500Hello &aWorld <#00AAFF>!");
        assertNotNull(formatted);
        assertTrue(formatted.contains("§aWorld"));
        assertFalse(formatted.contains("&#FF5500"));
        assertFalse(formatted.contains("<#00AAFF>"));
    }

    @Test
    void testFullDatabaseAutoPruningPreservesActiveRecords() {
        // Insert an old claimed check and an active check
        String oldCheck = "chk_old_" + UUID.randomUUID().toString().substring(0, 8);
        String activeCheck = "chk_act_" + UUID.randomUUID().toString().substring(0, 8);
        failoverManager.saveCheck(oldCheck, 100.0, "default", UUID.randomUUID());
        failoverManager.claimCheckAtomic(oldCheck);
        failoverManager.saveCheck(activeCheck, 200.0, "default", UUID.randomUUID());

        // Backdate oldCheck created_at to 60 days ago
        long sixtyDaysAgo = System.currentTimeMillis() - (60L * 86400000L);
        failoverManager.getDbManager().executeDatabaseOperation(conn -> {
            try (var ps = conn.prepareStatement("UPDATE active_checks SET created_at = ? WHERE id = ?")) {
                ps.setLong(1, sixtyDaysAgo);
                ps.setString(2, oldCheck);
                ps.executeUpdate();
            }
        }, "backdate test check");

        // Insert an old finished escrow and an active pending escrow
        failoverManager.saveLocalEscrow("esc_old", UUID.randomUUID(), UUID.randomUUID(), 50.0, "default", "RELEASED", sixtyDaysAgo);
        failoverManager.saveLocalEscrow("esc_active", UUID.randomUUID(), UUID.randomUUID(), 50.0, "default", "PENDING", System.currentTimeMillis() + 60000L);

        // Run pruning (default retention = 30 days)
        failoverManager.runAnalyticsAggregation();

        assertNull(failoverManager.getCheck(oldCheck), "Old claimed check should be pruned");
        assertNotNull(failoverManager.getCheck(activeCheck), "Active check must NOT be pruned");
        assertNull(failoverManager.getLocalEscrow("esc_old"), "Old finished escrow should be pruned");
        assertNotNull(failoverManager.getLocalEscrow("esc_active"), "Pending escrow must NOT be pruned");
    }

    @Test
    void testLanguageFilesValidYamlAndCompleteParity() throws Exception {
        try (var enStream = getClass().getClassLoader().getResourceAsStream("lang/messages_en.yml");
             var frStream = getClass().getClassLoader().getResourceAsStream("lang/messages_fr.yml")) {
            assertNotNull(enStream, "lang/messages_en.yml must be bundled in classpath");
            assertNotNull(frStream, "lang/messages_fr.yml must be bundled in classpath");

            YamlConfiguration en = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(enStream, java.nio.charset.StandardCharsets.UTF_8));
            YamlConfiguration fr = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(frStream, java.nio.charset.StandardCharsets.UTF_8));

            var enKeys = en.getKeys(true);
            var frKeys = fr.getKeys(true);
            assertTrue(enKeys.size() > 250, "English language file should contain all messages");

            for (String key : enKeys) {
                if (!en.isConfigurationSection(key)) {
                    assertTrue(fr.contains(key), "Missing French translation key: " + key);
                }
            }
            for (String key : frKeys) {
                if (!fr.isConfigurationSection(key)) {
                    assertTrue(en.contains(key), "Extra French key missing in English: " + key);
                }
            }
        }
    }

    @Test
    void testStakingRejectsDurationOverflowAndNaN() {
        StakingManager staking = new StakingManager(plugin);
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());

        AuctionManager.TriFunction<OfflinePlayer, String, Double, EconomyResponse> withdrawOk =
                (p, c, amt) -> new EconomyResponse(amt, 1000.0, EconomyResponse.ResponseType.SUCCESS, "");

        // Duration overflow attack (106751992 * 86400000L overflows long negative!)
        EconomyResponse overflowRes = staking.createStakeAsync(player, "default", 100.0, 106751992,
                (p, c) -> 1000.0, withdrawOk, executor).join();
        assertFalse(overflowRes.transactionSuccess(), "Overflow duration must be rejected");

        EconomyResponse maxIntRes = staking.createStakeAsync(player, "default", 100.0, Integer.MAX_VALUE,
                (p, c) -> 1000.0, withdrawOk, executor).join();
        assertFalse(maxIntRes.transactionSuccess(), "Integer.MAX_VALUE duration must be rejected");

        EconomyResponse nanRes = staking.createStakeAsync(player, "default", Double.NaN, 10,
                (p, c) -> 1000.0, withdrawOk, executor).join();
        assertFalse(nanRes.transactionSuccess(), "NaN amount must be rejected");

        EconomyResponse infRes = staking.createStakeAsync(player, "default", Double.POSITIVE_INFINITY, 10,
                (p, c) -> 1000.0, withdrawOk, executor).join();
        assertFalse(infRes.transactionSuccess(), "Infinite amount must be rejected");
    }

    @Test
    void testStockExchangeImmuneToPumpAndDump() {
        double p0 = 100.0;
        double shares = 1000.0;

        // 1) Buy 1000 shares in one order, then immediately sell 1000 shares in one order
        double buyCost = StockExchangeManager.calculateBuyCost(p0, shares);
        double p1 = StockExchangeManager.calculateBuyNewPrice(p0, shares);
        double sellPayout = StockExchangeManager.calculateSellPayout(p1, shares, 1.0);
        assertTrue(Double.isFinite(buyCost) && buyCost > 0);
        assertTrue(sellPayout <= buyCost + 1e-6,
                "Pump & dump must never be profitable: cost=" + buyCost + ", payout=" + sellPayout);

        // 2) Buy 1000 shares in one order, then sell 1 share x 1000 times
        double totalSplitPayout = 0.0;
        double curPrice = p1;
        for (int i = 0; i < 1000; i++) {
            totalSplitPayout += StockExchangeManager.calculateSellPayout(curPrice, 1.0, 1.0);
            curPrice = StockExchangeManager.calculateSellNewPrice(curPrice, 1.0, 1.0);
        }
        assertTrue(totalSplitPayout <= buyCost + 1e-4,
                "Split-sell pump & dump must never be profitable: cost=" + buyCost + ", splitPayout=" + totalSplitPayout);
    }

    @Test
    void testAuctionRejectsInvalidDurationSelfBidAndDoubleCancel() {
        AuctionManager auctionManager = new AuctionManager(plugin);
        try {
            OfflinePlayer seller = mock(OfflinePlayer.class);
            UUID sellerId = UUID.randomUUID();
            when(seller.getUniqueId()).thenReturn(sellerId);

            org.bukkit.inventory.ItemStack item = new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 1);

            // Invalid durations rejected
            assertNull(auctionManager.createAuctionAsync(seller, item, "default", 100.0, 0L, executor).join());
            assertNull(auctionManager.createAuctionAsync(seller, item, "default", 100.0, -10L, executor).join());
            assertNull(auctionManager.createAuctionAsync(seller, item, "default", 100.0, Long.MAX_VALUE, executor).join());

            // Valid auction
            VaultAuctionAPI.AuctionListing listing = auctionManager.createAuctionAsync(seller, item, "default", 100.0, 30L, executor).join();
            assertNotNull(listing);

            // Self-bid rejected
            EconomyResponse selfBid = auctionManager.placeBidAsync(seller, listing.auctionId(), 150.0,
                    (p, c) -> 1000.0,
                    (p, c, a) -> new EconomyResponse(a, 850.0, EconomyResponse.ResponseType.SUCCESS, ""),
                    (p, c, a) -> new EconomyResponse(a, 1000.0, EconomyResponse.ResponseType.SUCCESS, ""),
                    executor).join();
            assertFalse(selfBid.transactionSuccess(), "Seller must not bid on own auction");

            // Concurrent double-cancel succeeds at most once
            var f1 = auctionManager.cancelAuctionAsync(seller, listing.auctionId(), executor);
            var f2 = auctionManager.cancelAuctionAsync(seller, listing.auctionId(), executor);
            int successes = (f1.join().transactionSuccess() ? 1 : 0) + (f2.join().transactionSuccess() ? 1 : 0);
            assertEquals(1, successes, "Auction must only be cancelled once");
        } finally {
            auctionManager.saveAllAndClear();
        }
    }

    @Test
    void testBlackMarketRejectsInvalidAndRefundsOnDepositFailure() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("blackmarket.dirty-money-mode", "CURRENCY");
        cfg.set("blackmarket.seizure-risk-percent", 0.0);
        cfg.set("blackmarket.laundering-fee-percent", 10.0);
        when(plugin.getConfig()).thenReturn(cfg);

        BlackMarketManager bm = new BlackMarketManager(plugin);
        try {
            org.bukkit.entity.Player player = mock(org.bukkit.entity.Player.class);
            UUID pid = UUID.randomUUID();
            when(player.getUniqueId()).thenReturn(pid);
            bm.setDirtyBalance(player, 500.0);

            Economy failingEcon = mock(Economy.class);
            when(failingEcon.depositPlayer(any(OfflinePlayer.class), anyDouble()))
                    .thenReturn(new EconomyResponse(0, 0, EconomyResponse.ResponseType.FAILURE, "Frozen"));

            assertFalse(bm.launder(player, Double.NaN, failingEcon).isSuccess());
            assertFalse(bm.launder(player, Double.POSITIVE_INFINITY, failingEcon).isSuccess());

            VaultBlackMarketAPI.LaunderingResult res = bm.launder(player, 200.0, failingEcon);
            assertFalse(res.isSuccess(), "Launder should fail when clean deposit fails");
            assertEquals(500.0, bm.getDirtyBalance(player), 0.001, "Dirty money must be refunded on deposit failure");
        } finally {
            bm.close();
        }
    }

    @Test
    void testCryptoCachedBalanceReturnsRealBalanceSynchronously() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("crypto.enabled", true);
        cfg.set("crypto.mining-enabled", true);
        cfg.set("crypto.difficulty", 1.0);
        when(plugin.getConfig()).thenReturn(cfg);

        CryptoManager crypto = new CryptoManager(plugin);
        try {
            OfflinePlayer player = mock(OfflinePlayer.class);
            UUID pid = UUID.randomUUID();
            when(player.getUniqueId()).thenReturn(pid);

            assertEquals(0.0, crypto.getCachedBalance(pid, "BTC"), 0.0001);
            EconomyResponse mined = crypto.mineTokensAsync(player, "btc", 2.5, executor).join();
            assertTrue(mined.transactionSuccess());
            // Case-insensitive, non-blocking synchronous lookup for PlaceholderAPI
            assertEquals(2.5, crypto.getCachedBalance(pid, "btc"), 0.0001);
            assertEquals(2.5, crypto.getCachedBalance(pid, "BTC"), 0.0001);
        } finally {
            crypto.saveAllAndClear();
        }
    }

    @Test
    void testMailboxAtomicClaimAndZeroAmountInfoMail() {
        UUID pid = UUID.randomUUID();
        failoverManager.addMail(pid, "Auction House", "Your auction ended.", 0.0, "default");
        var pending = failoverManager.getPendingMail(pid);
        assertEquals(1, pending.size());
        int mailId = pending.get(0).id;

        // First atomic claim succeeds, second returns false (prevents multi-server duplication)
        assertTrue(failoverManager.claimMailAtomic(mailId));
        assertFalse(failoverManager.claimMailAtomic(mailId));

        // Rollback via unclaimMail restores PENDING state
        failoverManager.unclaimMail(mailId);
        assertEquals(1, failoverManager.getPendingMail(pid).size());

        // Info-only mail (amount == 0.0) can be dismissed cleanly via MailboxManager without failing on depositPlayer(0)
        MailboxManager mailbox = new MailboxManager(plugin);
        org.bukkit.entity.Player player = mock(org.bukkit.entity.Player.class);
        when(player.getUniqueId()).thenReturn(pid);
        assertTrue(mailbox.claimMailRecord(player, pending.get(0)));
        assertTrue(failoverManager.getPendingMail(pid).isEmpty());
    }

    @Test
    void testDiscordJsonEscapingHandlesControlChars() {
        String raw = "Line1\r\nLine2\t\"quoted\"\\path";
        String escaped = net.milkbowl.vault.discord.DiscordManager.escapeJsonString(raw);
        assertEquals("Line1\\r\\nLine2\\t\\\"quoted\\\"\\\\path", escaped);
    }

    @Test
    void testForexExchangeImmuneToPumpAndDumpArbitrage() {
        double startRate = 10.0; // e.g., Tokens = 10 default
        double k = 0.001 / 100.0; // default config demand-factor = 0.001
        double minRate = startRate * 0.05;
        double maxRate = startRate * 20.0;

        // 1) Huge single-shot buy (100M default -> Tokens) then immediate sell-back (0% tax worst case!)
        double spentDefault = 100_000_000.0;
        var buyQuote = ExchangeRateManager.quoteBuyFromDefault(startRate, spentDefault, maxRate, k);
        assertTrue(buyQuote.outputAmount() > 0 && Double.isFinite(buyQuote.outputAmount()));
        assertTrue(buyQuote.newRate() > startRate && buyQuote.newRate() <= maxRate);

        var sellQuote = ExchangeRateManager.quoteSellToDefault(buyQuote.newRate(), buyQuote.outputAmount(), minRate, k);
        assertTrue(sellQuote.outputAmount() <= spentDefault + 1e-3,
                "Forex single-shot pump & dump must NEVER profit: spent=" + spentDefault + ", returned=" + sellQuote.outputAmount());

        // 2) Buy 1M default -> Tokens in 1 shot, then sell back in 100 equal chunks
        double spent2 = 1_000_000.0;
        var buy2 = ExchangeRateManager.quoteBuyFromDefault(startRate, spent2, maxRate, k);
        double chunk = buy2.outputAmount() / 100.0;
        double curRate = buy2.newRate();
        double totalReturned = 0.0;
        for (int i = 0; i < 100; i++) {
            var q = ExchangeRateManager.quoteSellToDefault(curRate, chunk, minRate, k);
            totalReturned += q.outputAmount();
            curRate = q.newRate();
        }
        assertTrue(totalReturned <= spent2 + 1e-3,
                "Forex split-sell arbitrage must NEVER profit: spent=" + spent2 + ", returned=" + totalReturned);
    }

    @Test
    void testCryptoInvalidateClearsWalletAndExpiredCooldown() {
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.set("crypto.enabled", true);
        cfg.set("crypto.mining-enabled", true);
        cfg.set("crypto.mining-cooldown-seconds", 0L);
        when(plugin.getConfig()).thenReturn(cfg);

        CryptoManager crypto = new CryptoManager(plugin);
        try {
            OfflinePlayer player = mock(OfflinePlayer.class);
            UUID pid = UUID.randomUUID();
            when(player.getUniqueId()).thenReturn(pid);

            assertTrue(crypto.mineTokensAsync(player, "ETH", 5.0, executor).join().transactionSuccess());
            assertEquals(5.0, crypto.getCachedBalance(pid, "ETH"), 0.0001);

            // Quit invalidation persists to DB and evicts from RAM
            crypto.invalidatePlayer(pid);
            assertEquals(0.0, crypto.getCachedBalance(pid, "ETH"), 0.0001);

            // Re-warming reloads persisted balance from DB
            crypto.warmPlayer(pid);
            assertEquals(5.0, crypto.getCachedBalance(pid, "ETH"), 0.0001);
        } finally {
            crypto.saveAllAndClear();
        }
    }
}
