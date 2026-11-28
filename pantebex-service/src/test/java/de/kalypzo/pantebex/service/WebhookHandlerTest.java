package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class WebhookHandlerTest {
    static final String SECRET = "test-secret";
    static final String ALLOWED_IP = "18.209.80.3";

    @TempDir
    Path dir;

    Inbox inbox;
    HttpServer server;
    HttpClient client = HttpClient.newHttpClient();
    AtomicInteger stored = new AtomicInteger();
    volatile boolean workerAlive = true;
    String base;

    @BeforeEach
    void setUp() throws Exception {
        inbox = new Inbox(dir.resolve("inbox.db"), Clock.systemUTC());
        start(Set.of(), null);
    }

    void start(Set<String> allowlist, String ipHeader) throws Exception {
        if (server != null) server.stop(0);
        var config = new ServiceConfig(null, SECRET.getBytes(StandardCharsets.UTF_8), 0, allowlist, ipHeader, dir);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", new WebhookHandler(config, inbox, stored::incrementAndGet));
        server.createContext("/health", new HealthHandler(inbox, () -> workerAlive));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        inbox.close();
    }

    static String fixture(String name) throws Exception {
        return Files.readString(Path.of("src/test/resources/webhooks/" + name));
    }

    static String sign(String body) throws Exception {
        // header = HMAC over body hash; reuse the production verifier through a known-good computation
        var hash = java.util.HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8)));
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return java.util.HexFormat.of().formatHex(mac.doFinal(hash.getBytes(StandardCharsets.US_ASCII)));
    }

    HttpResponse<String> post(String body, String signature, String... headers) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(base + "/tebex/webhook"))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (signature != null) b.header("X-Signature", signature);
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> signed(String body, String... headers) throws Exception {
        return post(body, sign(body), headers);
    }

    HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void validRequestIsStoredAnd200() throws Exception {
        var body = fixture("payment-completed.json");
        var r = signed(body);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).isEmpty();
        assertThat(inbox.stats().pending()).isEqualTo(1);
        assertThat(stored.get()).isEqualTo(1);
        var entry = inbox.next().orElseThrow();
        assertThat(entry.body())
                .isEqualTo(TebexPayload.minimize(JsonParser.parseString(body).getAsJsonObject()).toString())
                .doesNotContain("buyer@example.com");
    }

    @Test
    void validationWebhookEchoesId() throws Exception {
        var r = signed("{\"id\":\"abc\",\"type\":\"validation.webhook\",\"subject\":{}}");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).isEqualTo("{\"id\":\"abc\"}");
        assertThat(r.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void badSignatureIs403AndNotStored() throws Exception {
        assertThat(post(fixture("payment-completed.json"), "deadbeef").statusCode()).isEqualTo(403);
        assertThat(post(fixture("payment-completed.json"), null).statusCode()).isEqualTo(403);
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void unknownIpIs404() throws Exception {
        start(Set.of(ALLOWED_IP), "CF-Connecting-IP");
        assertThat(signed(fixture("payment-completed.json"), "CF-Connecting-IP", "1.2.3.4").statusCode())
                .isEqualTo(404);
        assertThat(signed(fixture("payment-completed.json")).statusCode()).isEqualTo(404); // header missing
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void allowedIpViaHeaderPasses() throws Exception {
        start(Set.of(ALLOWED_IP), "CF-Connecting-IP");
        assertThat(signed(fixture("payment-completed.json"), "CF-Connecting-IP", ALLOWED_IP).statusCode())
                .isEqualTo(200);
    }

    @Test
    void connectionAddressUsedWithoutHeader() throws Exception {
        start(Set.of("127.0.0.1"), null);
        assertThat(signed(fixture("payment-completed.json")).statusCode()).isEqualTo(200);
        start(Set.of(ALLOWED_IP), null);
        assertThat(signed(fixture("payment-completed.json")).statusCode()).isEqualTo(404);
    }

    @Test
    void oversizedBodyIs413() throws Exception {
        assertThat(signed("x".repeat(1024 * 1024 + 1)).statusCode()).isEqualTo(413);
    }

    @Test
    void invalidJsonIs400() throws Exception {
        assertThat(signed("not json").statusCode()).isEqualTo(400);
    }

    @Test
    void missingIdIs400() throws Exception {
        assertThat(signed("{\"type\":\"payment.completed\"}").statusCode()).isEqualTo(400);
        assertThat(signed("{\"id\":5,\"type\":\"payment.completed\"}").statusCode()).isEqualTo(400);
    }

    @Test
    void getIs405() throws Exception {
        assertThat(get("/tebex/webhook").statusCode()).isEqualTo(405);
    }

    @Test
    void otherPathIs404() throws Exception {
        var r = client.send(HttpRequest.newBuilder(URI.create(base + "/other"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(404);
    }

    @Test
    void unsupportedTypeIs200AndNotStored() throws Exception {
        assertThat(signed(fixture("basket-authenticated.json")).statusCode()).isEqualTo(200);
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void duplicateIs200() throws Exception {
        var body = fixture("payment-completed.json");
        assertThat(signed(body).statusCode()).isEqualTo(200);
        assertThat(signed(body).statusCode()).isEqualTo(200);
        assertThat(inbox.stats().pending()).isEqualTo(1);
    }

    @Test
    void healthReportsCounts() throws Exception {
        signed(fixture("payment-completed.json"));
        var r = get("/health");
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type")).contains("application/json");
        assertThat(r.body()).isEqualTo("{\"pending\":1,\"oldestPendingSeconds\":0,\"dead\":0}");
    }

    @Test
    void healthIs503WhenInboxClosed() throws Exception {
        inbox.close();
        assertThat(get("/health").statusCode()).isEqualTo(503);
    }

    @Test
    void healthIs503WhenWorkerDead() throws Exception {
        workerAlive = false;
        assertThat(get("/health").statusCode()).isEqualTo(503);
    }

    @Test
    void healthRejectsPost() throws Exception {
        var r = client.send(HttpRequest.newBuilder(URI.create(base + "/health"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).isEqualTo(405);
    }

    @Test
    void healthMatchesExactPath() throws Exception {
        assertThat(get("/healthz").statusCode()).isEqualTo(404);
        assertThat(get("/health/x").statusCode()).isEqualTo(404);
    }

    @Test
    void healthIs503WhenWriteFailsAndRecovers() throws Exception {
        try (var other = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("inbox.db"));
                var st = other.createStatement()) {
            st.execute("CREATE TRIGGER block BEFORE INSERT ON inbox BEGIN SELECT RAISE(ABORT, 'full'); END");
            assertThat(signed(fixture("payment-completed.json")).statusCode()).isEqualTo(503);
            assertThat(get("/health").statusCode()).isEqualTo(503);
            st.execute("DROP TRIGGER block");
        }
        assertThat(signed(fixture("payment-completed.json")).statusCode()).isEqualTo(200);
        assertThat(get("/health").statusCode()).isEqualTo(200);
    }

    @Test
    void logsContainNoPersonalData() throws Exception {
        var pantebex = (Logger) LoggerFactory.getLogger("de.kalypzo.pantebex");
        var old = pantebex.getLevel();
        var logs = new ListAppender<ILoggingEvent>();
        logs.start();
        pantebex.setLevel(Level.TRACE);
        pantebex.addAppender(logs);
        try {
            start(Set.of(ALLOWED_IP), "CF-Connecting-IP");
            var body = fixture("payment-completed.json");
            var sig = sign(body);
            assertThat(post(body, sig, "CF-Connecting-IP", ALLOWED_IP).statusCode()).isEqualTo(200);
            assertThat(post(body, "badbadbad", "CF-Connecting-IP", ALLOWED_IP).statusCode()).isEqualTo(403);
            assertThat(post(body, sig, "CF-Connecting-IP", "198.51.100.9").statusCode()).isEqualTo(404);
            assertThat(post("not json", sign("not json"), "CF-Connecting-IP", ALLOWED_IP).statusCode())
                    .isEqualTo(400);
            var big = "x".repeat(1024 * 1024 + 1);
            assertThat(post(big, sign(big), "CF-Connecting-IP", ALLOWED_IP).statusCode()).isEqualTo(413);

            var writes = new FakeOrderWrites();
            var worker = new Worker(inbox, new Processor(writes, Clock.systemUTC()), Clock.systemUTC());
            while (worker.runOnce()) {
                // drain
            }
            assertThat(writes.createCalls).isEqualTo(1);

            var forbidden = new String[] {"buyer@example.com", "203.0.113.7", "198.51.100.9", "TestBuyer",
                    "0f3c1d2e4a5b46c7889900aabbccddee", "0f3c1d2e-4a5b-46c7-8899-00aabbccddee", SECRET, sig,
                    "badbadbad"};
            assertThat(logs.list).isNotEmpty();
            for (var e : logs.list) {
                var text = e.getFormattedMessage()
                        + (e.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(e.getThrowableProxy()));
                assertThat(text).doesNotContain(forbidden);
            }
        } finally {
            pantebex.detachAppender(logs);
            pantebex.setLevel(old);
        }
    }
}
