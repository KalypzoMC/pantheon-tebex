package de.kalypzo.pantebex.paper;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.kalypzo.pantebex.api.OrderProduct;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderTest {
    static final UUID BUYER = UUID.fromString("0f3c1d2e-4a5b-46c7-8899-00aabbccddee");
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    static String line(long id, int qty, UUID owner) {
        return "{\"id\":" + id + ",\"name\":\"P" + id + "\",\"quantity\":" + qty + ",\"username\":{\"id\":\"" + owner
                + "\"}}";
    }

    static Order order(Set<String> delivered, JsonObject raw) {
        return new Order("tx", 1, List.of(A, B), Set.of(), delivered, raw);
    }

    static JsonObject raw(String... lines) {
        return json("{\"subject\":{\"products\":[" + String.join(",", lines) + "]}}");
    }

    @Test
    void openReturnsOnlyProductsOfThatRecipient() {
        var o = order(Set.of(), raw(line(1, 1, A), line(2, 1, B)));
        assertThat(o.open(A)).extracting(OrderProduct::id).containsExactly(1L);
    }

    @Test
    void sameProductLinesAreMerged() {
        var o = order(Set.of(), raw(line(7, 1, A), line(7, 2, A)));
        assertThat(o.open(A)).extracting(OrderProduct::quantity).containsExactly(3);
    }

    @Test
    void variablesOfFirstLineWinAndOddShapesAreSkipped() {
        var first = "{\"id\":7,\"name\":\"P\",\"quantity\":1,\"username\":{\"id\":\"" + A
                + "\"},\"variables\":[{\"identifier\":\"k\",\"option\":\"v\"},{\"identifier\":3},\"x\"]}";
        var o = order(Set.of(), raw(first, line(7, 1, A)));
        assertThat(o.open(A).get(0).variables()).isEqualTo(Map.of("k", "v"));
    }

    @Test
    void deliveredProductsAreNotOpen() {
        var o = order(Set.of(A + ":1"), raw(line(1, 1, A)));
        assertThat(o.open(A)).isEmpty();
    }

    @Test
    void unusableRawMeansNothingOpen() {
        assertThat(order(Set.of(), new JsonObject()).open(A)).isEmpty();
    }

    @Test
    void realPayloadProduct() throws IOException {
        JsonObject raw;
        try (var in = OrderTest.class.getResourceAsStream("/webhooks/payment-completed.json")) {
            raw = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
        }
        var o = new Order("tx", 1, List.of(BUYER), Set.of(), Set.of(), raw);
        assertThat(o.open(BUYER)).containsExactly(new OrderProduct(7157412, "VIP [Permanent]", 1, Map.of()));
    }

    @Test
    void customerIsRecipientWhenProductHasNoUsername() {
        var raw = json("{\"subject\":{\"customer\":{\"username\":{\"id\":\"" + A
                + "\"}},\"products\":[{\"id\":5,\"name\":\"N\",\"quantity\":1}]}}");
        assertThat(order(Set.of(), raw).open(A)).extracting(OrderProduct::id).containsExactly(5L);
    }
}
