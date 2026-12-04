package net.milkbowl.vault.economy;

import fr.skynex.vaultx.util.VaultXTestKit;
import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class InGameFeaturesTest {

    private OfflinePlayer mockPlayer(UUID uuid, String name) {
        OfflinePlayer p = Mockito.mock(OfflinePlayer.class);
        when(p.getUniqueId()).thenReturn(uuid);
        when(p.getName()).thenReturn(name);
        return p;
    }

    @Test
    void testInvoiceCreatePayAndDecline() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(500.0);
        InvoiceManager invoices = new InvoiceManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        InvoiceManager.InvoiceRecord inv = invoices.createInvoice(alice, bob, 150.0, "gems", "Spawn build");
        assertNotNull(inv);
        assertEquals(1, invoices.getPendingInvoices(bob.getUniqueId()).size());

        // Non-recipient cannot pay
        assertFalse(invoices.payInvoice(alice, inv.id(), econ).transactionSuccess());

        // Recipient pays
        EconomyResponse payRes = invoices.payInvoice(bob, inv.id(), econ);
        assertTrue(payRes.transactionSuccess());
        assertEquals(650.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);
        assertEquals(350.0, econ.getCurrencyBalance(bob, "gems"), 1e-6);
        assertTrue(invoices.getPendingInvoices(bob.getUniqueId()).isEmpty());

        // Decline test
        InvoiceManager.InvoiceRecord inv2 = invoices.createInvoice(alice, bob, 50.0, "default", "Tax");
        assertNotNull(inv2);
        assertTrue(invoices.declineInvoice(bob, inv2.id()));
        assertTrue(invoices.getPendingInvoices(bob.getUniqueId()).isEmpty());
    }

    @Test
    void testLotteryBuyAndAntiInflationDraw() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(1000.0);
        LotteryManager lottery = new LotteryManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");

        assertTrue(lottery.buyTickets(alice, 3, econ).transactionSuccess());
        assertEquals(300.0, lottery.getCurrentPot(), 1e-6);
        assertEquals(3, lottery.getTotalTickets());
        assertEquals(700.0, econ.getBalance(alice), 1e-6);

        LotteryManager.DrawResult draw = lottery.drawWinner(econ);
        assertTrue(draw.drawn());
        assertEquals(alice.getUniqueId(), draw.winnerUuid());
        assertEquals(30.0, draw.burnedTax(), 1e-6);
        assertEquals(270.0, draw.netPayout(), 1e-6);
        assertEquals(970.0, econ.getBalance(alice), 1e-6);
        assertEquals(0.0, lottery.getCurrentPot(), 1e-6);
    }

    @Test
    void testP2POrderBookCreateFillAndCancel() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(500.0);
        CurrencyOrderBookManager book = new CurrencyOrderBookManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");

        var order = book.createOrder(alice, "gems", 100.0, "tokens", 200.0, econ);
        assertNotNull(order);
        assertEquals(400.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);

        // Seller cannot fill own order
        assertFalse(book.fillOrder(alice, order.orderId(), econ).transactionSuccess());

        // Bob fills order
        assertTrue(book.fillOrder(bob, order.orderId(), econ).transactionSuccess());
        assertEquals(600.0, econ.getCurrencyBalance(bob, "gems"), 1e-6);
        assertEquals(300.0, econ.getCurrencyBalance(bob, "tokens"), 1e-6);
        assertEquals(700.0, econ.getCurrencyBalance(alice, "tokens"), 1e-6);
        assertTrue(book.getActiveOrders().isEmpty());

        // Cancel & refund test
        var order2 = book.createOrder(alice, "gems", 50.0, "tokens", 100.0, econ);
        assertNotNull(order2);
        assertTrue(book.cancelOrder(alice, order2.orderId(), econ).transactionSuccess());
        assertEquals(400.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);
    }

    @Test
    void testNominativeAndOpenGifts() {
        MultiCurrencyEconomy econ = VaultXTestKit.createMockEconomy(500.0);
        GiftManager gifts = new GiftManager(null);
        OfflinePlayer alice = mockPlayer(UUID.randomUUID(), "Alice");
        OfflinePlayer bob = mockPlayer(UUID.randomUUID(), "Bob");
        OfflinePlayer charlie = mockPlayer(UUID.randomUUID(), "Charlie");

        var record = gifts.createGiftRecord(alice, bob, "gems", 100.0, "Happy birthday!", econ);
        assertNotNull(record);
        assertEquals(400.0, econ.getCurrencyBalance(alice, "gems"), 1e-6);

        // Charlie cannot claim Bob's nominative gift
        assertFalse(gifts.claimGift(charlie, record.giftId(), econ).transactionSuccess());

        // Bob claims it
        EconomyResponse claim = gifts.claimGift(bob, record.giftId(), econ);
        assertTrue(claim.transactionSuccess());
        assertEquals(600.0, econ.getCurrencyBalance(bob, "gems"), 1e-6);

        // Cannot double-claim
        assertFalse(gifts.claimGift(bob, record.giftId(), econ).transactionSuccess());
    }
}
