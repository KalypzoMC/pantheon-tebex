package de.kalypzo.pantebex.paper;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.kalypzo.pantebex.api.OrderProduct;
import de.kalypzo.pantebex.api.PantebexOrderEvent.Fulfilment;
import de.kalypzo.pantebex.paper.ActionPort.Planned;
import de.kalypzo.pantebex.paper.DeliverConfig.Action;
import de.kalypzo.pantebex.paper.DeliverConfig.ProductEntry;
import de.kalypzo.pantebex.paper.OrderOffer.Outcome;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DeliveryTest {
    static final UUID P = UUID.fromString("0f3c1d2e-4a5b-46c7-8899-00aabbccddee");
    static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final String TX = "tbx-1";
    static final String SERVER = "lobby-1";
    static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");
    static final Action PRODUCT_ACTION = new Action.Chat("thanks");

    final List<String> calls = new CopyOnWriteArrayList<>();
    FakeOrderStore store;
    FakeOffer offer;
    FakeActions actions;
    DeliverConfig config;
    ListAppender<ILoggingEvent> logs;
    ch.qos.logback.classic.Logger log;

    @BeforeEach
    void setUp() {
        store = new FakeOrderStore();
        offer = new FakeOffer();
        actions = new FakeActions();
        config = config(Map.of(1L, new ProductEntry(1, false, List.of(PRODUCT_ACTION))));
        var ctx = new LoggerContext();
        log = ctx.getLogger("delivery-test");
        log.setLevel(Level.TRACE);
        logs = new ListAppender<>();
        logs.start();
        log.addAppender(logs);
    }

    Delivery delivery(Executor executor) {
        return new Delivery(store, offer, actions, () -> config, executor, SERVER,
                Clock.fixed(NOW, ZoneOffset.UTC), log);
    }

    void check() {
        delivery(Runnable::run).check(P, Set.of(TX));
    }

    static DeliverConfig config(Map<Long, ProductEntry> products) {
        return new DeliverConfig(List.of(new Action.Chat("default")), products);
    }

    static JsonObject raw(long... ids) {
        var lines = LongStream.of(ids)
                .mapToObj(id -> "{\"id\":" + id + ",\"name\":\"P" + id + "\",\"quantity\":1,"
                        + "\"username\":{\"id\":\"" + P + "\",\"username\":\"TestBuyer\"}}")
                .toList();
        return JsonParser.parseString("{\"subject\":{\"products\":[" + String.join(",", lines) + "]}}")
                .getAsJsonObject();
    }

    static Order order(long status, long... ids) {
        return new Order(TX, status, List.of(P), Set.of(), Set.of(), raw(ids));
    }

    static Outcome delivered(Fulfilment... fulfilments) {
        return new Outcome(false, null, List.of(fulfilments), false, false);
    }

    List<ILoggingEvent> at(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).toList();
    }

    // --- step 1 ---

    @Test
    void missingOrderRemovesPendingWithWarning() {
        check();
        assertThat(store.removed).containsExactly(TX);
        assertThat(offer.calls).hasValue(0);
        assertThat(at(Level.WARN)).singleElement().satisfies(e -> {
            assertThat(e.getFormattedMessage()).contains(TX, P.toString());
        });
    }

    @Test
    void notARecipientRemovesPendingWithWarning() {
        store.put(new Order(TX, 1, List.of(OTHER), Set.of(), Set.of(), raw(1)));
        check();
        assertThat(store.removed).containsExactly(TX);
        assertThat(offer.calls).hasValue(0);
        assertThat(at(Level.WARN)).singleElement().satisfies(e -> {
            assertThat(e.getFormattedMessage()).contains(TX, P.toString());
        });
    }

    @Test
    void refundedOrderRemovesPendingSilently() {
        store.put(order(2, 1));
        check();
        assertThat(store.removed).containsExactly(TX);
        assertThat(offer.calls).hasValue(0);
        assertThat(at(Level.WARN)).isEmpty();
        assertThat(store.claimCalls).isZero();
    }

    @Test
    void alreadyDeliveredOrderIsRemovedWithoutEvent() {
        store.put(new Order(TX, 1, List.of(P), Set.of(), Set.of(Order.deliveredKey(P, 1)), raw(1)));
        check();
        assertThat(store.removed).containsExactly(TX);
        assertThat(offer.calls).hasValue(0);
        assertThat(at(Level.WARN)).isEmpty();
    }

    // --- step 2 and 3 ---

    @Test
    void failedClaimWhileActiveKeepsPendingAndFiresNoEvent() {
        store.put(new Order(TX, 1, List.of(P), Set.of(P), Set.of(), raw(1)));
        check();
        assertThat(offer.calls).hasValue(0);
        assertThat(store.removed).isEmpty();
        assertThat(calls).doesNotContain("release");
        assertThat(at(Level.DEBUG)).isNotEmpty();
        assertThat(at(Level.WARN)).isEmpty();
    }

    @Test
    void failedClaimAfterRefundRemovesPending() {
        store.put(order(1, 1));
        store.beforeClaim = () -> store.put(order(2, 1));
        check();
        assertThat(offer.calls).hasValue(0);
        assertThat(store.removed).containsExactly(TX);
    }

    @Test
    void otherServerFinishedBetweenLoadAndClaimReleases() {
        store.put(order(1, 1));
        store.beforeClaim = () -> store.put(
                new Order(TX, 1, List.of(P), Set.of(), Set.of(Order.deliveredKey(P, 1)), raw(1)));
        check();
        assertThat(offer.calls).hasValue(0);
        assertThat(calls).containsExactly("claim", "release", "removePending");
        assertThat(store.get().claimed()).isEmpty();
    }

    // --- step 4 and 5 ---

    @Test
    void cancelledEventWritesAttemptAndReleases() {
        store.put(order(1, 1));
        offer.behaviour = products -> Optional.of(new Outcome(true, "x.Y", List.of(), false, false));
        check();
        assertThat(store.attempts).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo(AttemptType.CANCELLED_EVENT);
            assertThat(a.productId()).isZero();
            assertThat(a.className()).isEqualTo("x.Y");
            assertThat(a.plugin()).isEqualTo("Pantebex");
            assertThat(a.ctx()).isEmpty();
            assertThat(a.player()).isEqualTo(P);
            assertThat(a.server()).isEqualTo(SERVER);
            assertThat(a.timestamp()).isEqualTo(NOW);
        });
        assertThat(calls).contains("release").doesNotContain("markDelivered", "actions.run", "removePending");
        assertThat(store.get().claimed()).isEmpty();
        assertThat(at(Level.INFO)).singleElement().satisfies(e -> {
            assertThat(e.getFormattedMessage()).contains(TX, "x.Y");
        });
    }

    @Test
    void cancelWithFulfilmentCountsAsDelivered() {
        store.put(order(1, 1));
        offer.behaviour = products -> Optional.of(
                new Outcome(true, "x.Y", List.of(new Fulfilment("Shop", 1, Map.of())), false, false));
        check();
        assertThat(calls).contains("markDelivered", "removePending");
        assertThat(store.attempts).extracting(Attempt::type).doesNotContain(AttemptType.CANCELLED_EVENT);
    }

    // --- step 6 to 9 ---

    @Test
    void deliverYmlProductIsDeliveredAndPendingRemoved() {
        store.put(order(1, 1));
        actions.ctx = Map.of("skippedOffline", "2");
        check();
        assertThat(calls).containsExactly("claim", "markDelivered", "actions.run", "attempt", "removePending");
        assertThat(store.marked).containsExactly(List.of(1L));
        assertThat(store.get().delivered()).containsExactly(Order.deliveredKey(P, 1));
        assertThat(store.get().claimed()).isEmpty();
        assertThat(actions.runs).singleElement().satisfies(run -> assertThat(run).singleElement().satisfies(p -> {
            assertThat(p.product().id()).isEqualTo(1);
            assertThat(p.runDefaults()).isTrue();
            assertThat(p.actions()).containsExactly(PRODUCT_ACTION);
        }));
        assertThat(store.attempts).singleElement().satisfies(a -> {
            assertThat(a.type()).isEqualTo(AttemptType.FULFILMENT);
            assertThat(a.plugin()).isEqualTo("Pantebex");
            assertThat(a.productId()).isEqualTo(1);
            assertThat(a.ctx()).isEqualTo(Map.of("skippedActionCommon", "false", "skippedActionProduct", "false",
                    "skippedOffline", "2"));
            assertThat(a.server()).isEqualTo(SERVER);
            assertThat(a.timestamp()).isEqualTo(NOW);
        });
    }

    @Test
    void fulfilmentOnlyProductRunsDefaultsWithoutProductActions() {
        store.put(order(1, 3));
        offer.behaviour = products -> Optional.of(delivered(
                new Fulfilment("Shop", 3, Map.of("comment", "rank set")),
                new Fulfilment("Other", 3, Map.of("k", "v"))));
        check();
        assertThat(store.marked).containsExactly(List.of(3L));
        assertThat(actions.runs).singleElement().satisfies(run -> assertThat(run).singleElement().satisfies(p -> {
            assertThat(p.product().id()).isEqualTo(3);
            assertThat(p.runDefaults()).isTrue();
            assertThat(p.actions()).isEmpty();
        }));
        // no Pantebex attempt: product 3 has no deliver.yml entry
        assertThat(store.attempts).extracting(Attempt::plugin, Attempt::productId, Attempt::ctx, Attempt::type)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("Shop", 3L, Map.of("comment", "rank set"),
                                AttemptType.FULFILMENT),
                        org.assertj.core.groups.Tuple.tuple("Other", 3L, Map.of("k", "v"), AttemptType.FULFILMENT));
        assertThat(store.removed).containsExactly(TX);
    }

    @Test
    void productWithoutEntryOrFulfilmentStaysOpen() {
        store.put(order(1, 1, 2));
        check();
        assertThat(store.marked).containsExactly(List.of(1L));
        assertThat(store.removed).isEmpty();
        assertThat(actions.runs).singleElement().satisfies(run ->
                assertThat(run).extracting(p -> p.product().id()).containsExactly(1L));
        assertThat(at(Level.INFO)).extracting(ILoggingEvent::getFormattedMessage)
                .contains(TX + ": Produkt 2 wird auf " + SERVER + " nicht ausgeliefert");
    }

    @Test
    void nothingDeliverableHereReleasesWithoutMarking() {
        store.put(order(1, 2));
        check();
        assertThat(calls).containsExactly("claim", "release");
        assertThat(actions.runs).isEmpty();
        assertThat(store.removed).isEmpty();
        assertThat(store.get().claimed()).isEmpty();
    }

    @Test
    void skipFlagsAreHonoured() {
        config = config(Map.of(
                1L, new ProductEntry(1, false, List.of(PRODUCT_ACTION)),
                2L, new ProductEntry(2, true, List.of(PRODUCT_ACTION))));
        store.put(order(1, 1, 2));
        check();
        assertThat(actions.runs.getFirst()).extracting(p -> p.product().id(), Planned::runDefaults)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(1L, true),
                        org.assertj.core.groups.Tuple.tuple(2L, false));
        assertThat(store.attempts).filteredOn(a -> a.productId() == 2).singleElement()
                .satisfies(a -> assertThat(a.ctx()).containsEntry("skippedActionCommon", "true"));

        store.put(order(1, 1));
        offer.behaviour = products -> Optional.of(new Outcome(false, null, List.of(), true, false));
        check();
        assertThat(actions.runs.get(1)).singleElement().satisfies(p -> {
            assertThat(p.runDefaults()).isFalse();
            assertThat(p.actions()).containsExactly(PRODUCT_ACTION);
        });

        store.put(order(1, 1));
        offer.behaviour = products -> Optional.of(new Outcome(false, null, List.of(), false, true));
        check();
        assertThat(actions.runs.get(2)).singleElement().satisfies(p -> {
            assertThat(p.runDefaults()).isTrue();
            assertThat(p.actions()).isEmpty();
        });
        assertThat(store.attempts.getLast().ctx()).containsEntry("skippedActionProduct", "true");
    }

    // --- local set, warnings, logging, failures ---

    @Test
    void secondCheckOnSameServerIsIgnoredWhileRunning() throws Exception {
        store.put(order(1, 1));
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        offer.behaviour = products -> {
            entered.countDown();
            await(proceed);
            return Optional.of(delivered());
        };
        var pool = Executors.newFixedThreadPool(2);
        var executor = new AtomicReference<Executor>(pool);
        try {
            var delivery = delivery(r -> executor.get().execute(r));
            delivery.check(P, Set.of(TX));
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            delivery.check(P, Set.of(TX));
            assertThat(store.loads).hasValue(2); // load and reload of the first check only
            assertThat(at(Level.DEBUG)).isNotEmpty();
            proceed.countDown();
            // the Pantebex attempt is written on the pool, after the flow itself: wait for both
            var deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while ((store.attempts.isEmpty() || !calls.contains("removePending")) && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            pool.shutdown();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            assertThat(offer.calls).hasValue(1);

            // the entry left the local set: the next check runs again
            executor.set(Runnable::run);
            delivery.check(P, Set.of(TX));
            assertThat(store.loads).hasValue(3);

            // a rejected task must not leave a stale entry either
            executor.set(pool);
            delivery.check(P, Set.of(TX));
            assertThat(at(Level.ERROR)).hasSize(1);
            executor.set(Runnable::run);
            delivery.check(P, Set.of(TX));
            assertThat(store.loads).hasValue(4);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void thirdOfferWithoutFulfilmentWarnsOnce() {
        store.put(order(1, 2));
        offer.plugins = List.of("Shop", "Ranks");
        var delivery = delivery(Runnable::run);
        delivery.check(P, Set.of(TX));
        delivery.check(P, Set.of(TX));
        assertThat(at(Level.WARN)).isEmpty();
        delivery.check(P, Set.of(TX));
        assertThat(at(Level.WARN)).singleElement().satisfies(e ->
                assertThat(e.getFormattedMessage()).contains(TX, "2", "Shop", "Ranks"));
        delivery.check(P, Set.of(TX));
        assertThat(at(Level.WARN)).hasSize(1);
        assertThat(offer.calls).hasValue(4);
    }

    @Test
    void deliveryLogsInfoWithUuidAndProducts() {
        store.put(order(1, 1, 3));
        offer.behaviour = products -> Optional.of(delivered(new Fulfilment("Shop", 3, Map.of())));
        check();
        assertThat(at(Level.INFO)).singleElement().satisfies(e -> assertThat(e.getFormattedMessage())
                .contains(TX, P.toString(), "[1, 3]", SERVER)
                .doesNotContain("TestBuyer"));
        assertThat(at(Level.TRACE)).isNotEmpty();
    }

    @Test
    void storeFailureBeforeClaimKeepsPending() {
        store.failLoad = new IllegalStateException("agora down");
        check();
        assertThat(store.removed).isEmpty();
        assertThat(at(Level.ERROR)).singleElement().satisfies(e -> {
            assertThat(e.getFormattedMessage()).contains(TX, P.toString());
            assertThat(e.getThrowableProxy().getMessage()).isEqualTo("agora down");
        });
    }

    @Test
    void failureAfterClaimBeforeEventReleases() {
        store.put(order(1, 1));
        store.failLoadAfterClaim = true;
        check();
        assertThat(offer.calls).hasValue(0);
        assertThat(calls).containsExactly("claim", "release");
        assertThat(store.removed).isEmpty();
        assertThat(at(Level.ERROR)).singleElement().satisfies(e -> assertThat(e.getFormattedMessage())
                .doesNotContain("claim is kept"));
    }

    @Test
    void failureInEventKeepsClaim() {
        store.put(order(1, 1));
        offer.behaviour = products -> {
            throw new IllegalStateException("boom");
        };
        check();
        assertThat(calls).containsExactly("claim");
        assertThat(store.get().claimed()).containsExactly(P);
        assertThat(at(Level.ERROR)).singleElement().satisfies(e -> assertThat(e.getFormattedMessage())
                .contains("claim is kept", "manual resolution", "Hängender Claim"));
    }

    @Test
    void failedAttemptWriteStillRunsActions() {
        store.put(order(1, 1, 3));
        store.failAttempts = true;
        offer.behaviour = products -> Optional.of(delivered(new Fulfilment("Shop", 3, Map.of())));
        check();
        assertThat(calls).contains("markDelivered", "actions.run", "removePending");
        assertThat(at(Level.ERROR)).hasSize(2); // Shop attempt and Pantebex attempt for product 1
    }

    @Test
    void playerGoneBeforeEventReleasesClaim() {
        store.put(order(1, 1));
        offer.behaviour = products -> Optional.empty();
        check();
        assertThat(calls).containsExactly("claim", "release");
        assertThat(store.attempts).isEmpty();
        assertThat(store.removed).isEmpty();
        assertThat(logs.list).extracting(ILoggingEvent::getLevel).containsOnly(Level.DEBUG, Level.TRACE);
        assertThat(at(Level.DEBUG)).isNotEmpty();
    }

    @Test
    void nullPendingSetIsNoop() {
        var delivery = delivery(r -> {
            throw new AssertionError("nothing may be scheduled");
        });
        delivery.check(P, null);
        delivery.check(P, Set.of());
        assertThat(store.loads).hasValue(0);
        assertThat(logs.list).isEmpty();
    }

    static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // --- fakes ---

    /** One order, claim rule as spec section 7 step 2. */
    final class FakeOrderStore implements OrderStore {
        private final Map<String, Order> orders = new HashMap<>();
        final List<String> removed = new CopyOnWriteArrayList<>();
        final List<List<Long>> marked = new CopyOnWriteArrayList<>();
        final List<Attempt> attempts = new CopyOnWriteArrayList<>();
        final AtomicInteger loads = new AtomicInteger();
        int claimCalls;
        @Nullable Runnable beforeClaim;
        @Nullable RuntimeException failLoad;
        boolean failLoadAfterClaim;
        boolean failAttempts;

        synchronized void put(Order o) {
            orders.put(o.transactionId(), o);
        }

        synchronized Order get() {
            return orders.get(TX);
        }

        @Override
        public synchronized Optional<Order> load(String tx) {
            loads.incrementAndGet();
            if (failLoad != null) throw failLoad;
            if (failLoadAfterClaim && claimCalls > 0) throw new IllegalStateException("reload failed");
            return Optional.ofNullable(orders.get(tx));
        }

        @Override
        public synchronized boolean claim(String tx, UUID player) {
            calls.add("claim");
            claimCalls++;
            if (beforeClaim != null) beforeClaim.run();
            var o = orders.get(tx);
            if (o == null || o.status() != 1 || o.claimed().contains(player)) return false;
            orders.put(tx, with(o, add(o.claimed(), player), o.delivered()));
            return true;
        }

        @Override
        public synchronized void release(String tx, UUID player) {
            calls.add("release");
            var o = orders.get(tx);
            orders.put(tx, with(o, remove(o.claimed(), player), o.delivered()));
        }

        @Override
        public synchronized void markDelivered(String tx, UUID player, Collection<Long> productIds) {
            calls.add("markDelivered");
            marked.add(List.copyOf(productIds));
            var o = orders.get(tx);
            var delivered = new HashSet<>(o.delivered());
            productIds.forEach(id -> delivered.add(Order.deliveredKey(player, id)));
            orders.put(tx, with(o, remove(o.claimed(), player), delivered));
        }

        @Override
        public void removePending(UUID player, String tx) {
            calls.add("removePending");
            removed.add(tx);
        }

        @Override
        public void writeAttempt(Attempt attempt) {
            calls.add("attempt");
            if (failAttempts) throw new IllegalStateException("attempt store down");
            attempts.add(attempt);
        }

        @Override
        public void declareIndexes() {}

        private static Order with(Order o, Set<UUID> claimed, Set<String> delivered) {
            return new Order(o.transactionId(), o.status(), o.recipients(), Set.copyOf(claimed),
                    Set.copyOf(delivered), o.raw());
        }

        private static <T> Set<T> add(Set<T> s, T v) {
            var out = new HashSet<>(s);
            out.add(v);
            return out;
        }

        private static <T> Set<T> remove(Set<T> s, T v) {
            var out = new HashSet<>(s);
            out.remove(v);
            return out;
        }
    }

    static final class FakeOffer implements OrderOffer {
        final AtomicInteger calls = new AtomicInteger();
        Function<List<OrderProduct>, Optional<Outcome>> behaviour = products -> Optional.of(delivered());
        List<String> plugins = List.of();

        @Override
        public Optional<Outcome> offer(UUID player, String tx, List<OrderProduct> products, JsonObject raw) {
            calls.incrementAndGet();
            return behaviour.apply(products);
        }

        @Override
        public List<String> listenerPlugins() {
            return plugins;
        }
    }

    final class FakeActions implements ActionPort {
        final List<List<Planned>> runs = new ArrayList<>();
        Map<String, String> ctx = Map.of();

        @Override
        public void run(UUID player, String tx, List<Planned> products, BiConsumer<Long, Map<String, String>> done) {
            calls.add("actions.run");
            runs.add(products);
            products.forEach(p -> done.accept(p.product().id(), new LinkedHashMap<>(ctx)));
        }
    }
}
