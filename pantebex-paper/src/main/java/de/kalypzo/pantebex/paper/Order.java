package de.kalypzo.pantebex.paper;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.kalypzo.pantebex.api.OrderProduct;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** An order as stored by the service; {@code raw} is the minimised Tebex webhook. */
public record Order(String transactionId, long status, List<UUID> recipients, Set<UUID> claimed,
        Set<String> delivered, JsonObject raw) {

    public static String deliveredKey(UUID player, long productId) {
        return player + ":" + productId;
    }

    /** Products of this recipient, lines of the same id merged, minus delivered ones. Never throws on odd raw. */
    public List<OrderProduct> open(UUID player) {
        var merged = new LinkedHashMap<Long, OrderProduct>();
        var subject = obj(raw, "subject");
        var products = subject == null ? null : subject.get("products");
        if (products == null || !products.isJsonArray()) return List.of();
        var fallback = usernameId(obj(subject, "customer"));
        for (var e : products.getAsJsonArray()) {
            if (!e.isJsonObject()) continue;
            var p = e.getAsJsonObject();
            var own = usernameId(p);
            if (!player.equals(parse(own != null ? own : fallback))) continue;
            var id = number(p, "id");
            if (id == null || delivered.contains(deliveredKey(player, id))) continue;
            var qty = number(p, "quantity");
            int quantity = qty == null ? 1 : qty.intValue();
            var name = p.get("name");
            var prev = merged.get(id);
            merged.put(id, prev != null
                    ? new OrderProduct(id, prev.name(), prev.quantity() + quantity, prev.variables())
                    : new OrderProduct(id, name != null && name.isJsonPrimitive() ? name.getAsString() : "",
                            quantity, variables(p.get("variables"))));
        }
        return new ArrayList<>(merged.values());
    }

    private static Map<String, String> variables(@Nullable JsonElement e) {
        var out = new LinkedHashMap<String, String>();
        if (e == null || !e.isJsonArray()) return out;
        for (var v : e.getAsJsonArray()) {
            if (!v.isJsonObject()) continue;
            var o = v.getAsJsonObject();
            var key = string(o, "identifier");
            var option = string(o, "option");
            if (key != null && option != null) out.put(key, option);
        }
        return out;
    }

    private static @Nullable Long number(JsonObject o, String key) {
        var e = o.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return null;
        return e.getAsLong();
    }

    private static @Nullable String string(JsonObject o, String key) {
        var e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private static @Nullable JsonObject obj(@Nullable JsonObject parent, String key) {
        var e = parent == null ? null : parent.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static @Nullable String usernameId(@Nullable JsonObject holder) {
        var u = obj(holder, "username");
        return u == null ? null : string(u, "id");
    }

    /** 32 hex digits or dashed form; null if unreadable. Same rule as the service (copied, spec section 1). */
    private static @Nullable UUID parse(@Nullable String id) {
        if (id == null) return null;
        if (id.length() == 32 && id.chars().allMatch(c -> Character.digit(c, 16) >= 0)) {
            id = id.substring(0, 8) + "-" + id.substring(8, 12) + "-" + id.substring(12, 16) + "-"
                    + id.substring(16, 20) + "-" + id.substring(20);
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
