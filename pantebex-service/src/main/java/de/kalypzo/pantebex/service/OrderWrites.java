package de.kalypzo.pantebex.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Writes to the Agora data behind Pantebex. Errors surface as {@code io.grpc.StatusRuntimeException}. */
interface OrderWrites {

    /** Create pantebex:orders/&lt;tx&gt;; false if it already existed. */
    boolean createOrder(String tx, String raw, long status, Instant receivedAt, List<UUID> recipients, String idemKey);

    /** Recipients of the stored order, empty if the order does not exist. */
    Optional<List<UUID>> recipients(String tx);

    void setStatus(String tx, long status, String idemKey);

    void addPending(UUID player, String tx, String idemKey);

    void removePending(UUID player, String tx, String idemKey);
}
