package de.kalypzo.pantebex.paper;

import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.api.PantebexOrderEvent.Fulfilment;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** The delivery flow of spec section 7: at most once per product and recipient. */
public final class Delivery {
    private static final String PANTEBEX = "Pantebex";

    private final OrderStore store;
    private final OrderOffer offer;
    private final ActionPort actions;
    private final Supplier<DeliverConfig> config;
    private final Executor executor;
    private final String server;
    private final Clock clock;
    private final Logger log;
    /** "<uuid>:<tx>" currently in the flow on this server. */
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    // shortcut: counter is in memory per server and starts over after a restart; make it persistent if violations slip through.
    private final Map<String, Integer> undelivered = new ConcurrentHashMap<>();

    public Delivery(OrderStore store, OrderOffer offer, ActionPort actions, Supplier<DeliverConfig> config,
            Executor executor, String server, Clock clock, Logger log) {
        this.store = store;
        this.offer = offer;
        this.actions = actions;
        this.config = config;
        this.executor = executor;
        this.server = server;
        this.clock = clock;
        this.log = log;
    }

    /** Starts section 7 for every tx not already running for this player on this server; returns immediately. */
    public void check(UUID player, @Nullable Set<String> pendingOrders) {
        if (pendingOrders == null) return;
        for (var tx : pendingOrders) {
            var key = player + ":" + tx;
            if (!running.add(key)) {
                log.debug("{}: check skipped, already running on this server", tx);
                continue;
            }
            try {
                executor.execute(() -> {
                    try {
                        deliver(player, tx);
                    } finally {
                        running.remove(key);
                    }
                });
            } catch (RuntimeException e) {
                running.remove(key);
                log.error("{}: delivery to {} could not be started", tx, player, e);
            }
        }
    }

    private void deliver(UUID player, String tx) {
        boolean claimed = false;
        boolean releaseOnFailure = false;
        try {
            log.trace("{}: step 1, load order", tx);
            var loaded = store.load(tx);
            if (loaded.isEmpty() || !loaded.get().recipients().contains(player)) {
                log.warn("{}: {} for {}, removing it from pending orders", tx,
                        loaded.isEmpty() ? "order missing" : "not a recipient", player);
                store.removePending(player, tx);
                return;
            }
            if (loaded.get().status() != 1 || loaded.get().open(player).isEmpty()) {
                log.trace("{}: not complete or nothing open, removing it from pending orders", tx);
                store.removePending(player, tx);
                return;
            }

            log.trace("{}: step 2, claim", tx);
            if (!store.claim(tx, player)) {
                if (store.load(tx).map(Order::status).orElse(0L) == 1) {
                    log.debug("{}: claim held by another server", tx);
                } else {
                    log.trace("{}: no longer complete, removing it from pending orders", tx);
                    store.removePending(player, tx);
                }
                return;
            }
            claimed = true;
            releaseOnFailure = true;

            log.trace("{}: step 3, reload after claim", tx);
            var order = store.load(tx).orElse(null);
            var open = order == null ? List.<OrderProduct>of() : order.open(player);
            if (open.isEmpty()) {
                releaseOnFailure = false;
                store.release(tx, player);
                store.removePending(player, tx);
                return;
            }

            log.trace("{}: step 4, fire event", tx);
            // from here on a listener may have delivered: a failure keeps the claim (spec section 7, guarantee)
            releaseOnFailure = false;
            var outcome = offer.offer(player, tx, open, order.raw());
            if (outcome.isEmpty()) {
                log.debug("{}: player left this server before the event, releasing the claim", tx);
                store.release(tx, player);
                return;
            }
            var out = outcome.get();
            if (out.cancelled() && out.fulfilments().isEmpty()) {
                log.trace("{}: step 5, event cancelled", tx);
                var by = out.cancelledBy() == null ? "unknown" : out.cancelledBy();
                log.info("{}: event cancelled by {}", tx, by);
                store.release(tx, player);
                write(new Attempt(tx, 0, player, AttemptType.CANCELLED_EVENT, PANTEBEX, by, Map.of(), server,
                        clock.instant()));
                return;
            }
            var cfg = config.get();
            var here = resolveClaim(player, tx, open, out, cfg);
            claimed = false; // markDelivered or release has taken the claim back
            completed(player, tx, open, out, cfg, here);
        } catch (RuntimeException e) {
            if (claimed && !releaseOnFailure) {
                log.error("{}: delivery to {} failed; the claim is kept and needs manual resolution "
                        + "(README, Hängender Claim)", tx, player, e);
                return;
            }
            log.error("{}: delivery to {} failed", tx, player, e);
            if (releaseOnFailure) {
                try {
                    store.release(tx, player);
                } catch (RuntimeException r) {
                    log.error("{}: releasing the claim of {} failed", tx, player, r);
                }
            }
        }
    }

    /** Step 6 after an event that was not cancelled: returns the products delivered here. */
    private List<OrderProduct> resolveClaim(UUID player, String tx, List<OrderProduct> open, OrderOffer.Outcome out,
            DeliverConfig cfg) {
        log.trace("{}: step 6, mark delivered", tx);
        var fulfilled = out.fulfilments().stream().map(Fulfilment::productId).collect(Collectors.toSet());
        var here = open.stream()
                .filter(p -> fulfilled.contains(p.id()) || cfg.products().containsKey(p.id()))
                .toList();
        if (here.isEmpty()) {
            store.release(tx, player);
        } else {
            store.markDelivered(tx, player, here.stream().map(OrderProduct::id).toList());
        }
        return here;
    }

    /** Steps 7 to 9 after the claim is resolved. */
    private void completed(UUID player, String tx, List<OrderProduct> open, OrderOffer.Outcome out,
            DeliverConfig cfg, List<OrderProduct> here) {
        var ids = here.stream().map(OrderProduct::id).toList();

        log.trace("{}: step 7, fulfilment attempts", tx);
        for (var f : out.fulfilments()) {
            write(new Attempt(tx, f.productId(), player, AttemptType.FULFILMENT, f.plugin(), null, f.ctx(), server,
                    clock.instant()));
        }

        if (!here.isEmpty()) {
            log.trace("{}: step 8, run actions", tx);
            var planned = here.stream().map(p -> {
                var entry = cfg.products().get(p.id());
                return new ActionPort.Planned(p,
                        !out.skipCommon() && (entry == null || !entry.skipDefaultAction()),
                        out.skipProduct() || entry == null ? List.of() : entry.actions());
            }).toList();
            var runDefaults = planned.stream().collect(Collectors.toMap(p -> p.product().id(), p -> p.runDefaults()));
            actions.run(player, tx, planned, (id, ctx) -> {
                var defaultsRan = runDefaults.get(id);
                if (defaultsRan == null || !cfg.products().containsKey(id)) return;
                var values = new LinkedHashMap<>(ctx);
                values.put("skippedActionCommon", String.valueOf(!defaultsRan));
                values.put("skippedActionProduct", String.valueOf(out.skipProduct()));
                var attempt = new Attempt(tx, id, player, AttemptType.FULFILMENT, PANTEBEX, null, Map.copyOf(values),
                        server, clock.instant());
                // done runs on a scheduler thread (main thread on Paper); the store blocks
                try {
                    executor.execute(() -> write(attempt));
                } catch (RuntimeException e) {
                    log.error("{}: attempt for product {} of {} not written", tx, id, player, e);
                }
            });
            log.info("{}: delivered products {} to {} on {}", tx, ids, player, server);
        }

        log.trace("{}: step 9, update pending orders", tx);
        var waiting = open.stream().filter(p -> !ids.contains(p.id())).toList();
        if (waiting.isEmpty()) {
            store.removePending(player, tx);
            return;
        }
        for (var p : waiting) {
            log.info("{}: Produkt {} wird auf {} nicht ausgeliefert", tx, p.id(), server);
            if (undelivered.merge(tx + ":" + player + ":" + p.id(), 1, Integer::sum) == 3) {
                log.warn("{}: product {} offered for the third time without fulfilment; "
                        + "listeners of PantebexOrderEvent: {}", tx, p.id(), offer.listenerPlugins());
            }
        }
    }

    /** Attempts are an audit trail: a failed write is logged and never stops the delivery. */
    private void write(Attempt attempt) {
        try {
            store.writeAttempt(attempt);
        } catch (RuntimeException e) {
            log.error("{}: attempt for product {} of {} not written", attempt.transactionId(), attempt.productId(),
                    attempt.player(), e);
        }
    }
}
