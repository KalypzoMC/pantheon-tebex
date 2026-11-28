package de.kalypzo.pantebex.paper;

import de.kalypzo.pantheon.data.DataNamespace;
import de.kalypzo.pantheon.data.Field;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** All fields of the {@code pantebex} namespace; names are a contract with the service (spec section 2). */
public final class PantebexFields {
    public static final DataNamespace PANTEBEX = DataNamespace.of("pantebex");
    public static final String ORDERS_STORE = "orders";
    public static final String ATTEMPTS_STORE = "delivery_attempts";

    /** Player field: transaction ids with undelivered products. */
    public static final Field<Set<String>> PENDING_ORDERS = PANTEBEX.ofSet("pending_orders", String.class);

    public static final Field<String> RAW = PANTEBEX.ofString("raw", "");
    public static final Field<Long> STATUS = PANTEBEX.ofLong("status", 0);
    public static final Field<Instant> RECEIVED_AT = PANTEBEX.ofInstant("received_at");
    public static final Field<List<String>> RECIPIENTS = PANTEBEX.ofList("recipients", String.class);
    public static final Field<Set<UUID>> CLAIMED = PANTEBEX.ofSet("claimed", UUID.class);
    public static final Field<Set<String>> DELIVERED = PANTEBEX.ofSet("delivered", String.class);

    public static final Field<String> A_TRANSACTION_ID = PANTEBEX.ofString("transaction_id", "");
    public static final Field<Long> A_PRODUCT_ID = PANTEBEX.ofLong("product_id", 0);
    public static final Field<UUID> A_PLAYER = PANTEBEX.ofUuid("player");
    public static final Field<AttemptType> A_TYPE = PANTEBEX.ofEnum("type", AttemptType.class, AttemptType.FULFILMENT);
    public static final Field<String> A_PLUGIN = PANTEBEX.ofString("plugin", "");
    public static final Field<String> A_CLASS_NAME = PANTEBEX.ofString("class_name", "");
    public static final Field<Ctx> A_CTX = PANTEBEX.of("ctx", Ctx.class);
    public static final Field<String> A_SERVER = PANTEBEX.ofString("server", "");
    public static final Field<Instant> A_TIMESTAMP = PANTEBEX.ofInstant("timestamp");

    /** Wrapper so a string map can be stored as one record field. */
    public record Ctx(Map<String, String> values) {}

    private PantebexFields() {}
}
