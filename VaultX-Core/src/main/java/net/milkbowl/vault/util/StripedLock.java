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
     * Returns the stripe index assigned to a specific UUID.
     *
     * @param uuid Target UUID
     * @return Stripe index in [0, STRIPE_COUNT)
     */
    public int getStripeIndex(UUID uuid) {
        return uuid == null ? 0 : spread(uuid.hashCode());
    }

    /**
     * Returns the stripe index assigned to a specific String key.
     *
     * @param key Target key
     * @return Stripe index in [0, STRIPE_COUNT)
     */
    public int getStripeIndex(String key) {
        return key == null ? 0 : spread(key.hashCode());
    }

    /**
     * Returns the ReentrantLock for a precomputed stripe index.
     *
     * @param index Stripe index
     * @return ReentrantLock stripe
     */
    public ReentrantLock getLockByIndex(int index) {
        return locks[index & (STRIPE_COUNT - 1)];
    }

    /**
     * Gets the ReentrantLock assigned to a specific UUID hash stripe.
     *
     * @param uuid Target UUID
     * @return ReentrantLock stripe
     */
    public ReentrantLock getLock(UUID uuid) {
        return locks[getStripeIndex(uuid)];
    }

    /**
     * Gets the ReentrantLock assigned to a specific String key stripe.
     *
     * @param key Target key
     * @return ReentrantLock stripe
     */
    public ReentrantLock getLock(String key) {
        return locks[getStripeIndex(key)];
    }
}
