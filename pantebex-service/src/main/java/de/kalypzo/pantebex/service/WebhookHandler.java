package de.kalypzo.pantebex.service;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** {@code POST /tebex/webhook}: checks, verifies and stores a Tebex webhook. Never logs IPs or payload data. */
final class WebhookHandler implements HttpHandler {
    private static final Logger log = LoggerFactory.getLogger(WebhookHandler.class);
    private static final int MAX_BODY = 1024 * 1024;

    private final ServiceConfig config;
    private final Inbox inbox;
    private final Runnable onStored;

    WebhookHandler(ServiceConfig config, Inbox inbox, Runnable onStored) {
        this.config = config;
        this.inbox = inbox;
        this.onStored = onStored;
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try (ex) {
            if (!ex.getRequestMethod().equals("POST")) {
                reply(ex, 405, "Method not allowed");
            } else if (!ex.getRequestURI().getPath().equals("/tebex/webhook")) {
                reply(ex, 404, "Unknown path");
            } else if (!ipAllowed(ex)) {
                reply(ex, 404, "Sender not allowed");
            } else {
                webhook(ex);
            }
        }
    }

    private void webhook(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (raw.length > MAX_BODY) {
            reply(ex, 413, "Body too large");
            return;
        }
        if (!Signature.valid(config.webhookSecret(), raw, ex.getRequestHeaders().getFirst("X-Signature"))) {
            log.warn("Webhook rejected: invalid signature");
            send(ex, 403);
            return;
        }
        JsonObject json;
        String id;
        String type;
        try {
            json = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
            id = string(json, "id");
            type = string(json, "type");
        } catch (RuntimeException e) {
            reply(ex, 400, "Malformed webhook");
            return;
        }
        if (type.equals(TebexPayload.VALIDATION)) {
            log.info("Validation webhook answered");
            byte[] echo = ("{\"id\":" + new com.google.gson.JsonPrimitive(id) + "}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, echo.length);
            ex.getResponseBody().write(echo);
            return;
        }
        if (!TebexPayload.STORED.contains(type)) {
            log.debug("Webhook ignored: id={} type={}", id, type);
            send(ex, 200);
            return;
        }
        String tx = TebexPayload.transactionId(type, json);
        try {
            if (inbox.insert(id, type, tx, TebexPayload.minimize(json).toString())) {
                log.info("Webhook accepted: id={} type={} tx={}", id, type, tx);
                onStored.run();
            } else {
                log.debug("Webhook duplicate: id={}", id);
            }
        } catch (SQLException | IllegalStateException e) {
            log.error("Webhook not stored: id={}", id, e);
            send(ex, 503);
            return;
        }
        send(ex, 200);
    }

    /** Throws (RuntimeException) unless {@code key} is a JSON string. */
    private static String string(JsonObject json, String key) {
        var e = json.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key);
        }
        return e.getAsString();
    }

    private boolean ipAllowed(HttpExchange ex) {
        if (config.ipAllowlist().isEmpty()) {
            return true;
        }
        @Nullable String ip;
        if (config.ipHeader() != null) {
            ip = ex.getRequestHeaders().getFirst(config.ipHeader());
            if (ip != null) {
                ip = ip.split(",", 2)[0].trim();
            }
        } else {
            ip = ex.getRemoteAddress().getAddress().getHostAddress();
        }
        return ip != null && config.ipAllowlist().contains(ip);
    }

    private void reply(HttpExchange ex, int status, String reason) throws IOException {
        log.debug("Webhook request answered {}: {}", status, reason);
        send(ex, status);
    }

    private static void send(HttpExchange ex, int status) throws IOException {
        ex.sendResponseHeaders(status, -1);
    }
}
