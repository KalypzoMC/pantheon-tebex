package de.kalypzo.pantebex.service;

import com.sun.net.httpserver.HttpServer;
import de.kalypzo.agora.proto.v1.Heartbeat;
import de.kalypzo.agora.proto.v1.Hello;
import de.kalypzo.agora.proto.v1.NodeKind;
import de.kalypzo.agora.proto.v1.ServiceMessage;
import de.kalypzo.agora.proto.v1.Welcome;
import de.kalypzo.pantheon.agora.AgoraConnection;
import de.kalypzo.pantheon.agora.ConnectionListener;
import de.kalypzo.pantheon.agora.NodeStateSupplier;
import io.grpc.Status;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.time.Clock;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.bridge.SLF4JBridgeHandler;

/** Entry point: wires config, inbox, Agora connection, worker and HTTP server. */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws Exception {
        SLF4JBridgeHandler.removeHandlersForRootLogger();
        SLF4JBridgeHandler.install();
        Logger log = LoggerFactory.getLogger(Main.class);

        ServiceConfig config;
        try {
            config = ServiceConfig.fromEnv(System.getenv());
            Files.createDirectories(config.dataDir());
            var probe = Files.createTempFile(config.dataDir(), "probe", ".tmp");
            Files.delete(probe);
        } catch (ConfigException | java.io.IOException e) {
            log.error("Startup aborted: {}", e.getMessage());
            System.exit(1);
            return;
        }

        var clock = Clock.systemUTC();
        var inbox = new Inbox(config.dataDir().resolve("inbox.db"), clock);
        // The stream is never started: only unary calls are used (see AgoraOrderWrites).
        var connection = new AgoraConnection(config.agora(), NodeKind.PAPER, new NodeStateSupplier() {
            public Hello hello() {
                return Hello.getDefaultInstance();
            }

            public Heartbeat heartbeat() {
                return Heartbeat.getDefaultInstance();
            }
        }, new ConnectionListener() {
            public void onWelcome(Welcome welcome) {}

            public void onMessage(ServiceMessage message) {}

            public void onDisconnected(Status status) {}

            public void onFatal(Status status) {}
        });
        var worker = new Worker(inbox, new Processor(new AgoraOrderWrites(connection), clock), clock);
        // JDK HttpServer has no read/write timeout by default; a stalled client would pin one of the 4 pool threads.
        System.setProperty("sun.net.httpserver.maxReqTime", "30");
        System.setProperty("sun.net.httpserver.maxRspTime", "30");
        var server = HttpServer.create(new InetSocketAddress("0.0.0.0", config.port()), 0);
        server.createContext("/", new WebhookHandler(config, inbox, worker::wake));
        server.createContext("/health", new HealthHandler(inbox, worker::isAlive));
        server.setExecutor(Executors.newFixedThreadPool(4));

        // Worker stops before the gRPC connection, so no in-flight call is cancelled (it would only be retried later).
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop(1);
            worker.close();
            connection.close();
            inbox.close();
        }, "pantebex-shutdown"));

        worker.start();
        server.start();
        log.info("Pantebex started: port={} node={} ipAllowlist={} ipSource={}", config.port(),
                config.agora().nodeId(), config.ipAllowlist().isEmpty() ? "off" : "on",
                config.ipHeader() == null ? "connection" : config.ipHeader());
    }
}
