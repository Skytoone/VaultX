package net.milkbowl.vault.economy;

import net.milkbowl.vault.persistence.DatabaseConnectionManager;
import net.milkbowl.vault.persistence.repository.BankRepository;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class BankConcurrencySecurityTest {

    @TempDir
    Path tempDir;

    private Plugin plugin;
    private DatabaseConnectionManager dbManager;
    private BankRepository bankRepository;

    @BeforeEach
    void setUp() {
        plugin = Mockito.mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(tempDir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("VaultXBankTest"));

        YamlConfiguration config = new YamlConfiguration();
        config.set("database.mysql.enabled", false);
        config.set("database.postgresql.enabled", false);
        when(plugin.getConfig()).thenReturn(config);

        dbManager = new DatabaseConnectionManager(plugin);
        bankRepository = new BankRepository(dbManager);
    }

    @AfterEach
    void tearDown() {
        if (dbManager != null) {
            dbManager.close();
        }
    }

    @Test
    void testAtomicDepositAndWithdraw() {
        String bankName = "guild_atomic_test";
        
        // Initial deposit
        boolean depSuccess = bankRepository.depositBankBalanceAtomic(bankName, 100.0);
        assertTrue(depSuccess);
        assertEquals(100.0, bankRepository.getBankBalance(bankName), 0.001);

        // Additional deposit
        depSuccess = bankRepository.depositBankBalanceAtomic(bankName, 50.0);
        assertTrue(depSuccess);
        assertEquals(150.0, bankRepository.getBankBalance(bankName), 0.001);

        // Atomic withdraw with sufficient funds
        boolean withSuccess = bankRepository.withdrawBankBalanceAtomic(bankName, 60.0);
        assertTrue(withSuccess);
        assertEquals(90.0, bankRepository.getBankBalance(bankName), 0.001);

        // Atomic withdraw with insufficient funds should fail
        boolean overdrawSuccess = bankRepository.withdrawBankBalanceAtomic(bankName, 200.0);
        assertFalse(overdrawSuccess);
        assertEquals(90.0, bankRepository.getBankBalance(bankName), 0.001);
    }

    @Test
    void testConcurrentWithdrawalsPreventDoubleSpending() throws InterruptedException {
        String bankName = "guild_race_condition_test";
        
        // Initial balance = 100.0
        bankRepository.depositBankBalanceAtomic(bankName, 100.0);

        int threads = 10;
        double withdrawAmountPerThread = 20.0; // 10 threads trying to withdraw 20 each (total 200 requested, only 100 available)
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch endLatch = new CountDownLatch(threads);

        AtomicInteger successfulWithdrawals = new AtomicInteger(0);
        AtomicInteger failedWithdrawals = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    boolean ok = bankRepository.withdrawBankBalanceAtomic(bankName, withdrawAmountPerThread);
                    if (ok) {
                        successfulWithdrawals.incrementAndGet();
                    } else {
                        failedWithdrawals.incrementAndGet();
                    }
                } catch (Exception e) {
                    failedWithdrawals.incrementAndGet();
                } finally {
                    endLatch.countDown();
                }
            });
        }

        // Fire all threads simultaneously
        startLatch.countDown();
        endLatch.await();
        executor.shutdown();

        // Exactly 5 threads should succeed (5 * 20 = 100), and 5 threads should fail
        assertEquals(5, successfulWithdrawals.get());
        assertEquals(5, failedWithdrawals.get());
        assertEquals(0.0, bankRepository.getBankBalance(bankName), 0.001);
    }
}
