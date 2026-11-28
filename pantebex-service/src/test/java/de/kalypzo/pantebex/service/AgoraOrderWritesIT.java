package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.kalypzo.agora.AgoraServer;
import de.kalypzo.agora.config.AgoraConfig;
import de.kalypzo.agora.proto.v1.Heartbeat;
import de.kalypzo.agora.proto.v1.Hello;
import de.kalypzo.agora.proto.v1.LoadPlayerRequest;
import de.kalypzo.agora.proto.v1.NodeKind;
import de.kalypzo.agora.proto.v1.Row;
import de.kalypzo.agora.proto.v1.ServiceMessage;
import de.kalypzo.agora.proto.v1.Welcome;
import de.kalypzo.pantheon.agora.AgoraConnection;
import de.kalypzo.pantheon.agora.ConnectionListener;
import de.kalypzo.pantheon.agora.NodeConfig;
import de.kalypzo.pantheon.agora.NodeStateSupplier;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

class AgoraOrderWritesIT {

    private static PostgreSQLContainer pg;
    private static AgoraServer server;
    private static AgoraConnection connection;
    private static AgoraConnection wrongToken;
    private static AgoraOrderWrites writes;

    @BeforeAll
    static void start() throws Exception {
        pg = new PostgreSQLContainer("postgres:17-alpine");
        pg.start();
        Path tokens = Files.createTempFile("agora-tokens", "");
        Files.writeString(tokens, "pantebex=tok-pantebex\n");
        server = AgoraServer.start(new AgoraConfig(0, pg.getJdbcUrl(), pg.getUsername(), pg.getPassword(), 4, tokens,
                Duration.ZERO));
        connection = connect("tok-pantebex");
        wrongToken = connect("nope");
        writes = new AgoraOrderWrites(connection);
    }

    @AfterAll
    static void stop() {
        if (connection != null) connection.close();
        if (wrongToken != null) wrongToken.close();
        if (server != null) server.close();
        if (pg != null) pg.stop();
    }

    private static AgoraConnection connect(String token) throws Exception {
        NodeConfig config = NodeConfig.fromEnv(Map.of(NodeConfig.ENV_ADDRESS, "localhost:" + server.port(),
                NodeConfig.ENV_NODE_ID, "pantebex", NodeConfig.ENV_TOKEN, token));
        return new AgoraConnection(config, NodeKind.PAPER, new NodeStateSupplier() {
            public Hello hello() {
                return Hello.getDefaultInstance();
            }

            public Heartbeat heartbeat() {
                return Heartbeat.getDefaultInstance();
            }
        }, new ConnectionListener() {
            public void onWelcome(Welcome welcome) {
            }

            public void onMessage(ServiceMessage message) {
            }

            public void onDisconnected(Status status) {
            }

            public void onFatal(Status status) {
            }
        });
    }

    private static String tx() {
        return "tbx-" + UUID.randomUUID();
    }

    private static String key() {
        return UUID.randomUUID().toString();
    }

    private static List<String> pending(UUID player) throws Exception {
        for (Row row : connection.stub().loadPlayer(LoadPlayerRequest.newBuilder().setPlayer(player.toString()).build()).get()
                .getRowsList()) {
            if (row.getRef().getPlayerRow().getNamespace().equals("pantebex")) {
                return row.getDataMap().get("pending_orders").getListValue().getValuesList().stream()
                        .map(v -> v.getStringValue()).toList();
            }
        }
        return List.of();
    }

    @Test
    void createThenCreateAgainReportsExisting() {
        String tx = tx();
        assertThat(writes.createOrder(tx, "{}", 0, Instant.now(), List.of(UUID.randomUUID()), key())).isTrue();
        assertThat(writes.createOrder(tx, "{}", 0, Instant.now(), List.of(UUID.randomUUID()), key())).isFalse();
    }

    @Test
    void recipientsRoundTrip() {
        String tx = tx();
        List<UUID> in = List.of(UUID.randomUUID(), UUID.randomUUID());
        writes.createOrder(tx, "{}", 0, Instant.now(), in, key());
        assertThat(writes.recipients(tx)).contains(in);
        assertThat(writes.recipients(tx())).isEqualTo(Optional.empty());
    }

    @Test
    void setStatusKeepsOrder() {
        String tx = tx();
        List<UUID> in = List.of(UUID.randomUUID());
        writes.createOrder(tx, "{}", 0, Instant.now(), in, key());
        writes.setStatus(tx, 2, key());
        assertThat(writes.recipients(tx)).contains(in);
    }

    @Test
    void pendingAddAndRemove() throws Exception {
        UUID p = UUID.randomUUID();
        String tx = tx();
        writes.addPending(p, tx, key());
        assertThat(pending(p)).containsExactly(tx);
        writes.removePending(p, tx, key());
        assertThat(pending(p)).isEmpty();
    }

    @Test
    void addPendingForUnknownPlayerWorks() throws Exception {
        UUID p = UUID.randomUUID();
        String tx = tx();
        writes.addPending(p, tx, key());
        assertThat(pending(p)).contains(tx);
    }

    @Test
    void wrongTokenIsUnauthenticated() {
        assertThatThrownBy(() -> new AgoraOrderWrites(wrongToken).addPending(UUID.randomUUID(), tx(), key()))
                .isInstanceOfSatisfying(StatusRuntimeException.class,
                        e -> assertThat(e.getStatus().getCode()).isEqualTo(Status.Code.UNAUTHENTICATED));
    }
}
