package de.kalypzo.pantebex.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Reads and minimises Tebex webhook payloads. Never throws for missing or oddly typed fields. */
final class TebexPayload {

    static final Set<String> STORED = Set.of("payment.completed", "payment.refunded", "payment.dispute.opened",
            "payment.dispute.lost", "payment.dispute.won", "recurring-payment.ended");
    static final String VALIDATION = "validation.webhook";

    private TebexPayload() {}

    /** transaction_id for ordering; recurring-payment.ended: subject.last_payment.transaction_id. */
    static @Nullable String transactionId(String type, JsonObject webhook) {
        var subject = obj(webhook, "subject");
        var holder = type.equals("recurring-payment.ended") ? obj(subject, "last_payment") : subject;
        var id = holder == null ? null : holder.get("transaction_id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : null;
    }

    /** Per product products[].username.id, else customer.username.id; distinct, in order. */
    static List<UUID> recipients(JsonObject paymentSubject) {
        var fallback = usernameId(obj(paymentSubject, "customer"));
        var ids = new LinkedHashSet<UUID>();
        var products = paymentSubject.get("products");
        if (products != null && products.isJsonArray()) {
            for (var p : products.getAsJsonArray()) {
                var id = p.isJsonObject() ? usernameId(p.getAsJsonObject()) : null;
                addParsed(ids, id != null ? id : fallback);
            }
        }
        return new ArrayList<>(ids);
    }

    /** 32 hex digits or dashed form. */
    static UUID parseUuid(String id) {
        if (id.length() == 32 && id.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
            id = id.substring(0, 8) + "-" + id.substring(8, 12) + "-" + id.substring(12, 16) + "-"
                    + id.substring(16, 20) + "-" + id.substring(20);
        }
        return UUID.fromString(id); // dashed form is validated loosely by the JDK; fine for Tebex input
    }

    /** Copy with only the fields listed in spec §3 "Datensparsamkeit"; missing fields stay missing. */
    static JsonObject minimize(JsonObject webhook) {
        var out = new JsonObject();
        copy(webhook, out, "id", "type", "date");
        var subject = obj(webhook, "subject");
        if (subject == null) return out;
        var s = new JsonObject();
        copy(subject, s, "transaction_id");
        put(s, "status", pick(obj(subject, "status"), "id"));
        var customer = obj(subject, "customer");
        var cu = customer == null ? null : pick(obj(customer, "username"), "id");
        if (cu != null) {
            var c = new JsonObject();
            c.add("username", cu);
            s.add("customer", c);
        }
        var products = subject.get("products");
        if (products != null && products.isJsonArray()) {
            var arr = new JsonArray();
            for (var p : products.getAsJsonArray()) {
                if (!p.isJsonObject()) continue;
                var po = p.getAsJsonObject();
                var m = new JsonObject();
                copy(po, m, "id", "name", "quantity", "variables");
                put(m, "username", pick(obj(po, "username"), "id"));
                arr.add(m);
            }
            s.add("products", arr);
        }
        var last = obj(subject, "last_payment");
        if (last != null) {
            var l = new JsonObject();
            copy(last, l, "transaction_id");
            s.add("last_payment", l);
        }
        out.add("subject", s);
        return out;
    }

    private static @Nullable JsonObject obj(@Nullable JsonObject parent, String key) {
        var e = parent == null ? null : parent.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static @Nullable String usernameId(@Nullable JsonObject holder) {
        var u = obj(holder, "username");
        var id = u == null ? null : u.get("id");
        return id != null && id.isJsonPrimitive() && id.getAsJsonPrimitive().isString() ? id.getAsString() : null;
    }

    private static void addParsed(Set<UUID> ids, @Nullable String id) {
        if (id == null) return;
        try {
            ids.add(parseUuid(id));
        } catch (IllegalArgumentException ignored) {
            // unreadable recipient is skipped
        }
    }

    /** New object with the given keys of {@code src} (null if src is null). */
    private static @Nullable JsonObject pick(@Nullable JsonObject src, String... keys) {
        if (src == null) return null;
        var o = new JsonObject();
        copy(src, o, keys);
        return o;
    }

    private static void put(JsonObject dst, String key, @Nullable JsonElement value) {
        if (value != null) dst.add(key, value);
    }

    private static void copy(JsonObject src, JsonObject dst, String... keys) {
        for (var k : keys) {
            var e = src.get(k);
            // scalars only (variables is copied as-is): a nested object here would smuggle in unlisted data
            if (e != null && (e.isJsonPrimitive() || k.equals("variables"))) dst.add(k, e);
        }
    }
}
