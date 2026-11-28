package de.kalypzo.pantebex.service;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Applies one inbox entry to Agora. Every step is idempotent, so a failed entry is simply processed again. */
final class Processor {
    private static final Logger log = LoggerFactory.getLogger(Processor.class);
    private static final long STATUS_COMPLETE = 1;
    private static final long STATUS_CHARGEBACK = 3;

    private final OrderWrites writes;

    Processor(OrderWrites writes, Clock clock) {
        this.writes = writes;
    }

    void process(Inbox.Entry e) throws OrderMissingException, PermanentException {
        if (!TebexPayload.STORED.contains(e.type())) {
            return;
        }
        var subject = parse(e).getAsJsonObject("subject");
        if (subject == null) {
            throw new PermanentException("missing subject");
        }
        switch (e.type()) {
            case "payment.completed" -> completed(e, subject);
            case "payment.refunded" -> setStatusAndRemove(e, requireTx(e), statusId(subject));
            case "payment.dispute.opened", "payment.dispute.lost" ->
                setStatusAndRemove(e, requireTx(e), STATUS_CHARGEBACK);
            case "payment.dispute.won" -> {
                var tx = requireTx(e);
                var recipients = existing(tx);
                writes.setStatus(tx, STATUS_COMPLETE, "pantebex:status:" + e.webhookId());
                for (UUID u : recipients) {
                    writes.addPending(u, tx, "pantebex:repending:" + e.webhookId() + ":" + u);
                }
            }
            case "recurring-payment.ended" -> {
                var tx = requireTx(e);
                for (UUID u : existing(tx)) {
                    writes.removePending(u, tx, "pantebex:unpending:" + e.webhookId() + ":" + u);
                }
            }
            default -> throw new IllegalStateException("unhandled stored type " + e.type());
        }
    }

    private void completed(Inbox.Entry e, JsonObject subject) throws PermanentException {
        var tx = requireTx(e);
        var recipients = TebexPayload.recipients(subject);
        if (recipients.isEmpty()) {
            log.warn("Order without readable recipient: tx={} id={}", tx, e.webhookId());
        }
        // The boolean is informational: a replay may report true, and re-adding pending is harmless.
        writes.createOrder(tx, e.body(), statusId(subject), e.receivedAt(), recipients, "pantebex:create:" + tx);
        for (UUID u : recipients) {
            writes.addPending(u, tx, "pantebex:pending:" + tx + ":" + u);
        }
    }

    private void setStatusAndRemove(Inbox.Entry e, String tx, long status) throws OrderMissingException {
        var recipients = existing(tx);
        writes.setStatus(tx, status, "pantebex:status:" + e.webhookId());
        for (UUID u : recipients) {
            writes.removePending(u, tx, "pantebex:unpending:" + e.webhookId() + ":" + u);
        }
    }

    private List<UUID> existing(String tx) throws OrderMissingException {
        return writes.recipients(tx).orElseThrow(() -> new OrderMissingException("order " + tx + " not found"));
    }

    private static JsonObject parse(Inbox.Entry e) throws PermanentException {
        try {
            return JsonParser.parseString(e.body()).getAsJsonObject();
        } catch (RuntimeException ex) {
            throw new PermanentException("unparsable body (" + ex.getClass().getSimpleName() + ")");
        }
    }

    private static String requireTx(Inbox.Entry e) throws PermanentException {
        @Nullable String tx = e.transactionId();
        if (tx == null) {
            throw new PermanentException("missing transaction_id");
        }
        return tx;
    }

    private static long statusId(JsonObject subject) throws PermanentException {
        var status = subject.get("status");
        var id = status != null && status.isJsonObject() ? status.getAsJsonObject().get("id") : null;
        try {
            return id.getAsLong();
        } catch (RuntimeException ex) { // NPE for missing id too
            throw new PermanentException("missing status.id");
        }
    }
}
