package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProcessorTest {
    static final UUID BUYER = UUID.fromString("0f3c1d2e-4a5b-46c7-8899-00aabbccddee");
    static final Instant RECEIVED = Instant.parse("2026-01-01T00:00:00Z");

    final FakeOrderWrites writes = new FakeOrderWrites();
    final Processor processor = new Processor(writes, new InboxTest.TestClock());

    static JsonObject fixture(String name) {
        try (var in = ProcessorTest.class.getResourceAsStream("/webhooks/" + name)) {
            return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Mirrors production: the inbox holds the minimised body. */
    static Inbox.Entry entry(JsonObject webhook) {
        var type = webhook.get("type").getAsString();
        return new Inbox.Entry(1, webhook.get("id").getAsString(), type, TebexPayload.transactionId(type, webhook),
                TebexPayload.minimize(webhook).toString(), RECEIVED, 0);
    }

    static JsonObject withType(JsonObject w, String type) {
        var c = w.deepCopy();
        c.addProperty("type", type);
        return c;
    }

    void completed(String fixture) throws Exception {
        processor.process(entry(fixture(fixture)));
    }

    @Test
    void completedCreatesOrderAndAddsPendingPerRecipient() throws Exception {
        var e = entry(fixture("payment-completed.json"));
        processor.process(e);
        var tx = e.transactionId();
        assertThat(writes.orders).containsOnlyKeys(tx);
        var o = writes.orders.get(tx);
        assertThat(o.status()).isEqualTo(1);
        assertThat(o.raw()).isEqualTo(e.body());
        assertThat(o.receivedAt()).isEqualTo(RECEIVED);
        assertThat(o.recipients()).containsExactly(BUYER);
        assertThat(writes.calls("create").get(0).idemKey()).isEqualTo("pantebex:create:" + tx);
        assertThat(writes.calls("addPending")).extracting(FakeOrderWrites.Call::player).containsExactly(BUYER);
        assertThat(writes.calls("addPending").get(0).idemKey()).isEqualTo("pantebex:pending:" + tx + ":" + BUYER);
    }

    @Test
    void secondCompletedForSameTransactionOnlyReAddsPending() throws Exception {
        completed("payment-completed-gems.json");
        completed("payment-completed-duplicate.json");
        assertThat(writes.orders).hasSize(1);
        var adds = writes.calls("addPending");
        assertThat(adds).hasSize(2);
        assertThat(adds.get(0).idemKey()).isEqualTo(adds.get(1).idemKey());
    }

    @Test
    void completedWithoutRecipientsIsStoredEmpty() throws Exception {
        var w = fixture("payment-completed.json");
        var s = w.getAsJsonObject("subject");
        s.getAsJsonObject("customer").getAsJsonObject("username").addProperty("id", "not-a-uuid");
        s.getAsJsonArray("products").forEach(p -> p.getAsJsonObject().remove("username"));
        processor.process(entry(w));
        assertThat(writes.orders.values()).singleElement().satisfies(o -> assertThat(o.recipients()).isEmpty());
        assertThat(writes.calls("addPending")).isEmpty();
    }

    @Test
    void refundSetsStatusFromSubjectAndRemovesPending() throws Exception {
        var completed = fixture("payment-completed.json");
        processor.process(entry(completed));
        var refund = fixture("payment-refunded.json");
        refund.getAsJsonObject("subject").addProperty("transaction_id", entry(completed).transactionId());
        var e = entry(refund);
        processor.process(e);
        var tx = e.transactionId();
        assertThat(writes.orders.get(tx).status()).isEqualTo(2);
        var rm = writes.calls("removePending");
        assertThat(rm).extracting(FakeOrderWrites.Call::player).containsExactly(BUYER);
        assertThat(rm.get(0).idemKey()).isEqualTo("pantebex:unpending:" + e.webhookId() + ":" + BUYER);
        assertThat(writes.calls("setStatus").get(0).idemKey()).isEqualTo("pantebex:status:" + e.webhookId());
    }

    /** Existing order whose stored status (9) differs from every target, plus a dispute entry with its own id. */
    private Inbox.Entry disputeEntry(String type, String id) throws Exception {
        var completed = fixture("payment-completed.json");
        processor.process(entry(completed));
        var tx = entry(completed).transactionId();
        var o = writes.orders.get(tx);
        writes.orders.put(tx, new FakeOrderWrites.Order(o.raw(), 9, o.receivedAt(), o.recipients()));
        var w = withType(completed, type);
        w.addProperty("id", id); // subject still says status.id = 1
        return entry(w);
    }

    @Test
    void disputeOpenedAndLostSetStatusThree() throws Exception {
        for (var type : List.of("payment.dispute.opened", "payment.dispute.lost")) {
            var e = disputeEntry(type, "id-" + type);
            writes.calls.clear();
            processor.process(e);
            var set = writes.calls("setStatus");
            assertThat(set).hasSize(1);
            assertThat(set.get(0).value()).isEqualTo(3L);
            assertThat(set.get(0).idemKey()).isEqualTo("pantebex:status:id-" + type);
            assertThat(writes.calls("removePending")).hasSize(1);
            writes.orders.clear();
        }
    }

    @Test
    void disputeWonSetsStatusOneAndReAddsPending() throws Exception {
        var e = disputeEntry("payment.dispute.won", "won-1");
        writes.calls.clear();
        processor.process(e);
        var set = writes.calls("setStatus");
        assertThat(set).hasSize(1);
        assertThat(set.get(0).value()).isEqualTo(1L);
        assertThat(set.get(0).idemKey()).isEqualTo("pantebex:status:won-1");
        assertThat(writes.orders.get(e.transactionId()).status()).isEqualTo(1);
        var adds = writes.calls("addPending");
        assertThat(adds).hasSize(1);
        assertThat(adds.get(0).idemKey()).isEqualTo("pantebex:repending:won-1:" + BUYER);
    }

    @Test
    void recurringEndedRemovesPendingOfLastPaymentOnly() throws Exception {
        var completed = fixture("payment-completed.json");
        processor.process(entry(completed));
        var tx = entry(completed).transactionId();
        var w = new JsonObject();
        w.addProperty("id", "rec-1");
        w.addProperty("type", "recurring-payment.ended");
        var subject = new JsonObject();
        var last = new JsonObject();
        last.addProperty("transaction_id", tx);
        subject.add("last_payment", last);
        w.add("subject", subject);
        processor.process(entry(w));
        assertThat(writes.calls("removePending")).hasSize(1);
        assertThat(writes.calls("setStatus")).isEmpty();
        assertThat(writes.orders.get(tx).status()).isEqualTo(1);
    }

    @Test
    void recurringEndedWithoutLastPaymentIsPermanent() {
        var w = new JsonObject();
        w.addProperty("id", "rec-2");
        w.addProperty("type", "recurring-payment.ended");
        w.add("subject", new JsonObject());
        assertThatThrownBy(() -> processor.process(entry(w))).isInstanceOf(PermanentException.class);
    }

    @Test
    void disputeWithoutTransactionIdIsPermanent() {
        var w = withType(fixture("payment-completed.json"), "payment.dispute.opened");
        w.getAsJsonObject("subject").remove("transaction_id");
        assertThatThrownBy(() -> processor.process(entry(w))).isInstanceOf(PermanentException.class);
    }

    @Test
    void refundForMissingOrderThrowsOrderMissing() {
        assertThatThrownBy(() -> processor.process(entry(fixture("payment-refunded.json"))))
                .isInstanceOf(OrderMissingException.class);
        assertThat(writes.calls).isEmpty();
    }

    @Test
    void unparsableBodyIsPermanent() {
        var e = new Inbox.Entry(1, "x", "payment.completed", "tbx-1", "{not json", RECEIVED, 0);
        assertThatThrownBy(() -> processor.process(e)).isInstanceOf(PermanentException.class);
    }

    @Test
    void unsupportedTypeIsNoop() throws Exception {
        processor.process(new Inbox.Entry(1, "x", "basket.authenticated", null, "{}", RECEIVED, 0));
        assertThat(writes.calls).isEmpty();
    }
}
