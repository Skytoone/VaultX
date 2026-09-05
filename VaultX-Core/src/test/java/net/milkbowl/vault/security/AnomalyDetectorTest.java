package net.milkbowl.vault.security;

import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class AnomalyDetectorTest {

    private AnomalyDetector anomalyDetector;
    private OfflinePlayer playerA;
    private OfflinePlayer playerB;
    private OfflinePlayer playerC;

    private final UUID uuidA = UUID.randomUUID();
    private final UUID uuidB = UUID.randomUUID();
    private final UUID uuidC = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        anomalyDetector = new AnomalyDetector();

        playerA = Mockito.mock(OfflinePlayer.class);
        playerB = Mockito.mock(OfflinePlayer.class);
        playerC = Mockito.mock(OfflinePlayer.class);

        when(playerA.getUniqueId()).thenReturn(uuidA);
        when(playerA.isOnline()).thenReturn(true);

        when(playerB.getUniqueId()).thenReturn(uuidB);
        when(playerB.isOnline()).thenReturn(true);

        when(playerC.getUniqueId()).thenReturn(uuidC);
        when(playerC.isOnline()).thenReturn(true);
    }

    @Test
    void testIsSpikeDetectedWhenEmptyHistoryReturnsFalse() {
        boolean spike = anomalyDetector.isSpikeDetected(playerA, 50.0, "DEPOSIT", 1000.0, 60, 100.0, 5.0);
        assertFalse(spike, "Should not detect spike when amount is below minimum threshold and history is empty");
    }

    @Test
    void testIsSpikeDetectedTriggersOnHighAmount() {
        anomalyDetector.recordTransaction(playerA, 10000.0, 60);
        anomalyDetector.recordTransaction(playerA, 10000.0, 60);

        boolean spike = anomalyDetector.isSpikeDetected(playerA, 5000.0, "DEPOSIT", 100.0, 60, 1000.0, 2.0);
        assertTrue(spike, "Spike should be detected when total sum exceeds balance * factor");
    }

    @Test
    void testCircularTransferDetection() {
        // A -> B
        anomalyDetector.checkCircularTransfer(playerA, playerB, 1000.0, 60, 100.0);
        // B -> C
        anomalyDetector.checkCircularTransfer(playerB, playerC, 1000.0, 60, 100.0);
        // C -> A (Completes cycle A -> B -> C -> A)
        List<UUID> cycle = anomalyDetector.checkCircularTransfer(playerC, playerA, 1000.0, 60, 100.0);

        assertNotNull(cycle, "Cycle path should be detected");
        assertTrue(cycle.size() >= 3, "Cycle should contain at least 3 nodes");
        assertEquals(uuidA, cycle.get(0));
        assertEquals(uuidB, cycle.get(1));
        assertEquals(uuidC, cycle.get(2));
    }

    @Test
    void testPruneExpiredDataClearsOldRecords() {
        anomalyDetector.recordTransaction(playerA, 500.0, 60);
        anomalyDetector.purgePlayer(uuidA);

        boolean spike = anomalyDetector.isSpikeDetected(playerA, 10.0, "DEPOSIT", 100.0, 60, 1000.0, 5.0);
        assertFalse(spike);
    }
}
