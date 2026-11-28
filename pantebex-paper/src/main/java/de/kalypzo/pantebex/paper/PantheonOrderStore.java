package de.kalypzo.pantebex.paper;

import static de.kalypzo.pantebex.paper.PantebexFields.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.kalypzo.pantheon.Pantheon;
import de.kalypzo.pantheon.data.Condition;
import de.kalypzo.pantheon.data.Doc;
import de.kalypzo.pantheon.data.Store;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Thin 1:1 mapping of {@link OrderStore} onto Pantheon stores. Reads, {@code claim}, {@code writeAttempt} and
 * {@code declareIndexes} join their futures; {@code release}, {@code markDelivered} and {@code removePending} are
 * fire-and-forget RemoteDoc operations.
 */
public final class PantheonOrderStore implements OrderStore {
    private final Pantheon pantheon;
    private final Store orders;
    private final Store attempts;

    public PantheonOrderStore(Pantheon pantheon) {
        this.pantheon = pantheon;
        this.orders = pantheon.store(PANTEBEX, ORDERS_STORE);
        this.attempts = pantheon.store(PANTEBEX, ATTEMPTS_STORE);
    }

    @Override
    public Optional<Order> load(String tx) {
        return orders.load(tx).join().map(d -> toOrder(tx, d));
    }

    @Override
    public boolean claim(String tx, UUID player) {
        return orders.doc(tx).atomic()
                .require(STATUS, Condition.eq(1L))
                .require(CLAIMED, Condition.not(Condition.contains(player)))
                .add(CLAIMED, player)
                .commit().join();
    }

    @Override
    public void release(String tx, UUID player) {
        orders.doc(tx).remove(CLAIMED, player);
    }

    @Override
    public void markDelivered(String tx, UUID player, Collection<Long> productIds) {
        // relies on Pantheon's per-document write order (DocWriter queues ops per document in call order):
        // the delivered keys land before the claim is removed
        var doc = orders.doc(tx);
        for (var id : productIds) doc.add(DELIVERED, Order.deliveredKey(player, id));
        doc.remove(CLAIMED, player);
    }

    @Override
    public void removePending(UUID player, String tx) {
        pantheon.players().data(player).remove(PENDING_ORDERS, tx);
    }

    @Override
    public void writeAttempt(Attempt a) {
        attempts.create(UUID.randomUUID().toString(), d -> {
            d.set(A_TRANSACTION_ID, a.transactionId());
            d.set(A_PRODUCT_ID, a.productId());
            d.set(A_PLAYER, a.player());
            d.set(A_TYPE, a.type());
            d.set(A_PLUGIN, a.plugin());
            d.set(A_CLASS_NAME, a.className() == null ? "" : a.className());
            d.set(A_CTX, new Ctx(a.ctx()));
            d.set(A_SERVER, a.server());
            d.set(A_TIMESTAMP, a.timestamp());
        }).join();
    }

    @Override
    public void declareIndexes() {
        // one after the other: concurrent CREATE INDEX on one table deadlocks in Agora
        attempts.index(A_TRANSACTION_ID).join();
        attempts.index(A_PLAYER).join();
    }

    private static Order toOrder(String tx, Doc d) {
        var recipients = d.get(RECIPIENTS).stream().map(UUID::fromString).toList();
        return new Order(tx, d.get(STATUS), recipients, d.get(CLAIMED), d.get(DELIVERED),
                parse(d.get(RAW)));
    }

    private static JsonObject parse(String raw) {
        try {
            return JsonParser.parseString(raw).getAsJsonObject();
        } catch (RuntimeException e) {
            return new JsonObject(); // unparsable raw: no products
        }
    }
}
