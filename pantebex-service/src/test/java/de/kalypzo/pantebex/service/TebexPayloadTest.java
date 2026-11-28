package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TebexPayloadTest {

    static final UUID BUYER = UUID.fromString("0f3c1d2e-4a5b-46c7-8899-00aabbccddee");

    static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    static JsonObject fixture(String name) throws IOException {
        try (var in = TebexPayloadTest.class.getResourceAsStream("/webhooks/" + name)) {
            return json(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void recipientsFromRealPayload() throws IOException {
        assertThat(TebexPayload.recipients(fixture("payment-completed.json").getAsJsonObject("subject")))
                .containsExactly(BUYER);
    }

    @Test
    void minimizeKeepsOnlyListedFields() throws IOException {
        var min = TebexPayload.minimize(fixture("payment-completed.json"));
        assertThat(min.keySet()).containsExactlyInAnyOrder("id", "type", "date", "subject");
        var subject = min.getAsJsonObject("subject");
        assertThat(subject.keySet()).containsExactlyInAnyOrder("transaction_id", "status", "customer", "products");
        assertThat(subject.getAsJsonObject("status").keySet()).containsExactly("id");
        assertThat(subject.getAsJsonObject("customer").getAsJsonObject("username").keySet()).containsExactly("id");
        assertThat(subject.getAsJsonObject("customer").keySet()).containsExactly("username");
        var product = subject.getAsJsonArray("products").get(0).getAsJsonObject();
        assertThat(product.keySet()).containsExactlyInAnyOrder("id", "name", "quantity", "username", "variables");
        assertThat(product.getAsJsonObject("username").keySet()).containsExactly("id");
        assertThat(product.get("quantity").getAsJsonPrimitive().isNumber()).isTrue();
        var text = min.toString();
        assertThat(text).doesNotContain("buyer@example.com", "203.0.113.7", "TestBuyer", "29.99");
    }

    @Test
    void minimizeKeepsWhatProcessingNeeds() throws IOException {
        for (var name : List.of("payment-completed.json", "payment-refunded.json", "payment-completed-gems.json")) {
            var x = fixture(name);
            var type = x.get("type").getAsString();
            var min = TebexPayload.minimize(x);
            assertThat(TebexPayload.transactionId(type, min)).isEqualTo(TebexPayload.transactionId(type, x));
            assertThat(TebexPayload.recipients(min.getAsJsonObject("subject")))
                    .isEqualTo(TebexPayload.recipients(x.getAsJsonObject("subject")));
        }
        var r = json("{\"type\":\"recurring-payment.ended\",\"subject\":{\"last_payment\":"
                + "{\"transaction_id\":\"tbx-r1\",\"customer\":{\"email\":\"a@b\"}}}}");
        var min = TebexPayload.minimize(r);
        assertThat(TebexPayload.transactionId("recurring-payment.ended", min)).isEqualTo("tbx-r1");
        assertThat(min.toString()).doesNotContain("a@b");
    }

    @Test
    void minimizeToleratesOddTypes() {
        var min = TebexPayload.minimize(json("{\"id\":1,\"subject\":{\"status\":5,\"customer\":[],\"products\":[1,{\"id\":2}]}}"));
        assertThat(min.getAsJsonObject("subject").has("status")).isFalse();
        assertThat(min.getAsJsonObject("subject").has("customer")).isFalse();
        assertThat(min.getAsJsonObject("subject").getAsJsonArray("products")).hasSize(1);
    }

    @Test
    void parseUuidAcceptsBothForms() {
        assertThat(TebexPayload.parseUuid("0f3c1d2e4a5b46c7889900aabbccddee")).isEqualTo(BUYER);
        assertThat(TebexPayload.parseUuid("0f3c1d2e-4a5b-46c7-8899-00aabbccddee")).isEqualTo(BUYER);
        assertThatThrownBy(() -> TebexPayload.parseUuid("1234")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void productUsernameWinsOverCustomer() {
        var a = "11111111111111111111111111111111";
        var b = "22222222222222222222222222222222";
        var c = "33333333333333333333333333333333";
        var subject = json("{\"customer\":{\"username\":{\"id\":\"" + c + "\"}},\"products\":["
                + "{\"username\":{\"id\":\"" + a + "\"}},{\"username\":{\"id\":\"" + b + "\"}},"
                + "{\"username\":{\"id\":\"" + a + "\"}}]}");
        assertThat(TebexPayload.recipients(subject))
                .containsExactly(TebexPayload.parseUuid(a), TebexPayload.parseUuid(b));
    }

    @Test
    void missingProductUsernameFallsBackToCustomer() {
        var c = "33333333333333333333333333333333";
        var subject = json("{\"customer\":{\"username\":{\"id\":\"" + c + "\"}},\"products\":[{\"id\":1}]}");
        assertThat(TebexPayload.recipients(subject)).containsExactly(TebexPayload.parseUuid(c));
    }

    @Test
    void unreadableRecipientIsSkipped() {
        var a = "11111111111111111111111111111111";
        var subject = json("{\"products\":[{\"username\":{\"id\":\"abc\"}},{\"username\":{\"id\":\"" + a + "\"}}]}");
        assertThat(TebexPayload.recipients(subject)).containsExactly(TebexPayload.parseUuid(a));
    }

    @Test
    void transactionIdOfRecurringEndedIsLastPayment() {
        assertThat(TebexPayload.transactionId("recurring-payment.ended",
                json("{\"subject\":{\"last_payment\":{\"transaction_id\":\"tbx-r1\"}}}"))).isEqualTo("tbx-r1");
        assertThat(TebexPayload.transactionId("recurring-payment.ended", json("{\"subject\":{}}"))).isNull();
        assertThat(TebexPayload.transactionId("payment.completed", json("{\"subject\":{\"transaction_id\":5}}"))).isNull();
    }
}
