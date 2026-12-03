package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import net.milkbowl.vault.economy.events.VaultCurrencyRegisterEvent;
import net.milkbowl.vault.economy.events.VaultPreTransactionEvent;
import net.milkbowl.vault.economy.events.VaultTransactionEvent;
import net.milkbowl.vault.economy.service.CurrencyService;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.Optional;
import java.util.UUID;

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
    }
}
