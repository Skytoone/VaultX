package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import net.milkbowl.vault.economy.events.*;
import net.milkbowl.vault.economy.service.BalanceCacheManager;
import net.milkbowl.vault.economy.service.CurrencyService;
import net.milkbowl.vault.economy.service.TransactionExecutorService;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class DeveloperAPIEnhancementsTest {

    private OfflinePlayer mockPlayer(UUID uuid, String name) {
        OfflinePlayer p = Mockito.mock(OfflinePlayer.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        return p;
    }

    @Test
    void testMultiCurrencyTransferAndSetBalance() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(100.0);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        EconomyResponse transfer = econ.transferCurrency(alice, bob, "gems", 40.0, "Shop purchase");
        assertTrue(transfer.transactionSuccess());
        assertEquals("Shop purchase", transfer.errorMessage);
        assertEquals(60.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);
        assertEquals(140.0, econ.getCurrencyBalance(bob, "gems"), 1e-6);

        EconomyResponse failTransfer = econ.transferCurrency(alice, bob, "gems", 1000.0);
        assertFalse(failTransfer.transactionSuccess());
        assertEquals(60.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);

        EconomyResponse setRes = econ.setCurrencyBalance(alice, "gems", 250.0);
        assertTrue(setRes.transactionSuccess());
        assertEquals(250.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);
    }

    @Test
    void testTestKitStringBalancesAndBanks() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(50.0);
        assertTrue(econ.hasBankSupport());

        assertTrue(econ.withdrawPlayer("Steve", 20.0).transactionSuccess());
        assertEquals(30.0, econ.getBalance("Steve"), 1e-6);
        assertTrue(econ.depositCurrencyPlayer("Steve", "tokens", 25.0).transactionSuccess());
        assertEquals(75.0, econ.getCurrencyBalance("Steve", "tokens"), 1e-6);
        assertTrue(econ.hasCurrency("Steve", "tokens", 75.0));

        assertTrue(econ.createBank("guild", "Steve").transactionSuccess());
        assertTrue(econ.bankDeposit("guild", 500.0).transactionSuccess());
        assertTrue(econ.bankWithdraw("guild", 125.0).transactionSuccess());
        assertEquals(375.0, econ.bankBalance("guild").balance, 1e-6);
        assertTrue(econ.getBanks().contains("guild"));
        assertTrue(econ.deleteBank("guild").transactionSuccess());
    }

    @Test
    void testMockAsyncEconomyAndFormatAPI() {
        VaultAsyncEconomy async = VaultXTestKit.createMockAsyncEconomy(100.0);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        assertTrue(async.hasCurrencyAsync(alice, "gems", 100.0).join());
        assertTrue(async.transferCurrencyAsync(alice, bob, "gems", 30.0).join().transactionSuccess());
        assertEquals(70.0, async.getCurrencyBalanceAsync(alice, "gems").join(), 1e-6);
        assertEquals(130.0, async.getCurrencyBalanceAsync(bob, "gems").join(), 1e-6);
        assertTrue(async.setBalanceAsync(alice, 500.0).join().transactionSuccess());
        assertEquals(500.0, async.getBalanceAsync(alice).join(), 1e-6);

        VaultFormatAPI fmt = VaultXTestKit.createMockFormatAPI();
        assertEquals("💎", fmt.getCurrencySymbol("gems"));
        assertEquals("$1,250.00", fmt.formatCurrency("default", 1250.0));
    }

    @Test
    void testCurrencyRegistryInfoAndEvents() {
        CurrencyService service = new CurrencyService(null);
        assertTrue(service.getCurrencyInfo("default").isPresent());
        assertEquals("$", service.getCurrencyInfo("default").get().symbol());
        assertFalse(service.isCurrencyRegistered("shards"));
        assertTrue(service.registerCurrency("shards", "🔮", 10.0, 2.5));
        assertTrue(service.isCurrencyRegistered("shards"));

        Optional<VaultCurrencyRegistry.CurrencyInfo> info = service.getCurrencyInfo("shards");
        assertTrue(info.isPresent());
        assertEquals("🔮", info.get().symbol());
        assertEquals(10.0, info.get().startingBalance(), 1e-6);
        assertEquals(2.5, info.get().exchangeRate(), 1e-6);
        assertFalse(info.get().customProvider());

        assertTrue(service.unregisterCurrency("shards"));
        assertFalse(service.isCurrencyRegistered("shards"));

        // Verify new enum constants and event class compile & instantiate cleanly
        assertNotNull(VaultTransactionEvent.TransactionType.TRANSFER);
        assertNotNull(VaultPreTransactionEvent.TransactionType.SET);
        VaultCurrencyRegisterEvent ev = new VaultCurrencyRegisterEvent("shards", "🔮", VaultCurrencyRegisterEvent.Action.REGISTERED, false);
        assertEquals("shards", ev.getCurrency());
        assertEquals(VaultCheckEvent.Action.ISSUED, new VaultCheckEvent(null, "c1", 10.0, "default", VaultCheckEvent.Action.ISSUED).getAction());
        assertEquals(VaultAuctionEvent.Action.CREATED, new VaultAuctionEvent("a1", UUID.randomUUID(), 50.0, "gems", VaultAuctionEvent.Action.CREATED).getAction());
        assertEquals(VaultStakingEvent.Action.STAKED, new VaultStakingEvent(UUID.randomUUID(), "s1", 100.0, "default", VaultStakingEvent.Action.STAKED).getAction());
        assertEquals(3, new VaultRollbackEvent(UUID.randomUUID(), true, false, 3, 2, "ok").getTotalTransactionsReverted());
    }

    @Test
    void testConcurrentCrossTransfersConservationAndNoDeadlock() throws Exception {
        BalanceCacheManager cache = Mockito.mock(BalanceCacheManager.class);
        TransactionExecutorService executor = new TransactionExecutorService(null, cache, false);

        UUID uuidA = UUID.randomUUID();
        UUID uuidB = UUID.randomUUID();
        OfflinePlayer playerA = mockPlayer(uuidA, "PlayerA");
        OfflinePlayer playerB = mockPlayer(uuidB, "PlayerB");

        Map<UUID, Double> balances = new ConcurrentHashMap<>();
        balances.put(uuidA, 10_000.0);
        balances.put(uuidB, 10_000.0);

        int threads = 8;
        int opsPerThread = 200;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();

        for (int t = 0; t < threads; t++) {
            final boolean aToB = (t % 2 == 0);
            futures.add(pool.submit(() -> {
                startLatch.await();
                OfflinePlayer from = aToB ? playerA : playerB;
                OfflinePlayer to = aToB ? playerB : playerA;
                UUID fromId = from.getUniqueId();
                UUID toId = to.getUniqueId();

                for (int i = 0; i < opsPerThread; i++) {
                    executor.executeTransaction(
                            from,
                            to,
                            1.0,
                            null,
                            "TRANSFER_default",
                            VaultTransactionEvent.TransactionType.TRANSFER,
                            "stress-test",
                            p -> balances.getOrDefault(p.getUniqueId(), 0.0),
                            c -> 0.0,
                            () -> {
                                double balFrom = balances.get(fromId);
                                if (balFrom < 1.0) {
                                    return new EconomyResponse(0, balFrom, EconomyResponse.ResponseType.FAILURE, "Insufficient funds");
                                }
                                balances.put(fromId, balFrom - 1.0);
                                balances.put(toId, balances.get(toId) + 1.0);
                                return new EconomyResponse(1.0, balFrom - 1.0, EconomyResponse.ResponseType.SUCCESS, "");
                            }
                    );
                }
                return null;
            }));
        }

        startLatch.countDown();
        for (Future<?> f : futures) {
            f.get(15, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        double total = balances.get(uuidA) + balances.get(uuidB);
        assertEquals(20_000.0, total, 1e-6);
    }
}
