package de.kalypzo.pantebex.paper;

import de.kalypzo.pantebex.api.OrderProduct;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

/** Runs the deliver.yml actions of delivered products (spec section 7 step 8). */
public interface ActionPort {
    /** Schedules on the global region / entity schedulers; calls done once per product with its ctx after its last action. */
    void run(UUID player, String tx, List<Planned> products, BiConsumer<Long, Map<String, String>> done);

    record Planned(OrderProduct product, boolean runDefaults, List<DeliverConfig.Action> actions) {}
}
