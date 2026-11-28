package de.kalypzo.pantebex.service;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.function.BooleanSupplier;

/** {@code GET /health}: inbox counts as JSON, 503 if the inbox is not usable or the worker thread died. */
final class HealthHandler implements HttpHandler {
    private final Inbox inbox;
    private final BooleanSupplier workerAlive;

    HealthHandler(Inbox inbox, BooleanSupplier workerAlive) {
        this.inbox = inbox;
        this.workerAlive = workerAlive;
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!exchange.getRequestURI().getPath().equals("/health")) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            Inbox.Stats stats;
            try {
                if (!inbox.writable() || !workerAlive.getAsBoolean()) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                stats = inbox.stats();
            } catch (SQLException | IllegalStateException e) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            byte[] json = ("{\"pending\":" + stats.pending() + ",\"oldestPendingSeconds\":"
                    + stats.oldestPendingSeconds() + ",\"dead\":" + stats.dead() + "}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            exchange.getResponseBody().write(json);
        }
    }
}
