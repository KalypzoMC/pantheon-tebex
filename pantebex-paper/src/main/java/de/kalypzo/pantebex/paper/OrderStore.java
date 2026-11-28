package de.kalypzo.pantebex.paper;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/** Blocking order access, only called from the delivery thread; failures surface as exceptions. */
public interface OrderStore {
    Optional<Order> load(String tx);

    /** Atomically claims the order for the player: status 1 and not yet claimed by them. */
    boolean claim(String tx, UUID player);

    void release(String tx, UUID player);

    void markDelivered(String tx, UUID player, Collection<Long> productIds);

    void removePending(UUID player, String tx);

    void writeAttempt(Attempt attempt);

    void declareIndexes();
}
