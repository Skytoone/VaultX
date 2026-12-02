package net.milkbowl.vault.util;

import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Fixed-size striped lock pool to eliminate lock allocation overhead and prevent memory leaks.
 */
public final class StripedLock {

    private static final int STRIPE_COUNT = 256;
    private final ReentrantLock[] locks = new ReentrantLock[STRIPE_COUNT];

    public StripedLock() {
        for (int i = 0; i < STRIPE_COUNT; i++) {
            locks[i] = new ReentrantLock();
        }
    }

    private static int spread(int h) {
        return (h ^ (h >>> 16)) & (STRIPE_COUNT - 1);
    }

    /**
     * Gets the ReentrantLock assigned to a specific UUID hash stripe.
     *
     * @param uuid Target UUID
     * @return ReentrantLock stripe
     */
    public ReentrantLock getLock(UUID uuid) {
        if (uuid == null) {
            return locks[0];
        }
        return locks[spread(uuid.hashCode())];
    }

    /**
     * Gets the ReentrantLock assigned to a specific String key stripe.
     *
     * @param key Target key
     * @return ReentrantLock stripe
     */
    public ReentrantLock getLock(String key) {
        if (key == null) {
            return locks[0];
        }
        return locks[spread(key.hashCode())];
    }
}
