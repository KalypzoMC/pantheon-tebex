package de.kalypzo.pantebex.paper;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One row of the delivery_attempts audit store. */
public record Attempt(String transactionId, long productId, UUID player, AttemptType type, String plugin,
        @Nullable String className, Map<String, String> ctx, String server, Instant timestamp) {}
