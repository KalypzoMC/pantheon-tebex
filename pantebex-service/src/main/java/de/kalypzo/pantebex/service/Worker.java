package de.kalypzo.pantebex.service;

import io.grpc.StatusRuntimeException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.locks.LockSupport;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Single worker thread: takes due inbox entries, processes them, retries with backoff. */
final class Worker implements Runnable, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(Worker.class);
    private static final Duration MAX_BACKOFF = Duration.ofMinutes(5);
    private static final Duration MISSING_ORDER_LIMIT = Duration.ofDays(7);
    private static final Duration IDLE = Duration.ofSeconds(1);

    private final Inbox inbox;
    private final Processor processor;
    private final Clock clock;
    private volatile boolean running = true;
    private volatile Thread thread;
    private Instant lastStaleWarn = Instant.MIN;
    private Instant lastCleanup;

    Worker(Inbox inbox, Processor processor, Clock clock) {
        this.inbox = inbox;
        this.processor = processor;
        this.clock = clock;
        this.lastCleanup = clock.instant();
    }

    /** Starts the daemon thread {@code pantebex-worker}. */
    void start() {
        var t = new Thread(this, "pantebex-worker");
        t.setDaemon(true);
        thread = t;
        t.start();
    }

    /** True while the worker thread runs; {@code /health} reports 503 otherwise. */
    boolean isAlive() {
        var t = thread;
        return t != null && t.isAlive();
    }

    /** Call after every insert; otherwise the worker polls every second. */
    void wake() {
        var t = thread;
        if (t != null) {
            LockSupport.unpark(t);
        }
    }

    @Override
    public void run() {
        while (running) {
            boolean worked = false;
            try {
                worked = runOnce();
                checkStale();
                cleanupHourly();
            } catch (SQLException e) {
                log.error("Inbox not usable", e);
            } catch (Throwable e) {
                // an Error (e.g. OutOfMemoryError) must not end the thread silently
                log.error("Worker loop failed", e);
            }
            if (!worked && running) {
                LockSupport.parkNanos(IDLE.toNanos());
            }
        }
    }

    /** Processes one due entry; false if none was due. */
    boolean runOnce() throws SQLException {
        var next = inbox.next();
        if (next.isEmpty()) {
            return false;
        }
        var e = next.get();
        try {
            processor.process(e);
            inbox.done(e.seq());
            if (e.type().equals("payment.completed") && e.transactionId() != null) {
                inbox.wakeTransaction(e.transactionId());
            }
            log.info("Entry done: seq={} id={} type={} tx={} attempts={}", e.seq(), e.webhookId(), e.type(),
                    e.transactionId(), e.attempts() + 1);
        } catch (PermanentException ex) {
            dead(e, ex.getMessage());
        } catch (OrderMissingException ex) {
            if (clock.instant().isAfter(e.receivedAt().plus(MISSING_ORDER_LIMIT))) {
                dead(e, "order missing for 7 days");
            } else {
                retry(e, "order missing", false, null);
            }
        } catch (StatusRuntimeException ex) {
            var code = ex.getStatus().getCode();
            switch (code) {
                case UNAVAILABLE, DEADLINE_EXCEEDED, RESOURCE_EXHAUSTED, ABORTED, INTERNAL, CANCELLED ->
                    retry(e, code.name(), false, null);
                case UNAUTHENTICATED, PERMISSION_DENIED -> retry(e, code.name(), true, null);
                default -> dead(e, "gRPC " + code);
            }
        } catch (RuntimeException ex) {
            retry(e, ex.getClass().getSimpleName(), true, ex);
        }
        return true;
    }

    private void retry(Inbox.Entry e, String reason, boolean error, @Nullable Throwable cause) throws SQLException {
        var delay = backoff(e.attempts());
        inbox.retry(e.seq(), delay, reason);
        if (error) {
            // stack trace only for unexpected errors; a StatusRuntimeException message could carry data
            if (cause != null) {
                log.error("Entry failed, retrying: seq={} id={} type={} tx={} attempts={} reason={} delay={}s",
                        e.seq(), e.webhookId(), e.type(), e.transactionId(), e.attempts() + 1, reason,
                        delay.toSeconds(), cause);
            } else {
                log.error("Entry failed, retrying: seq={} id={} type={} tx={} attempts={} reason={} delay={}s",
                        e.seq(), e.webhookId(), e.type(), e.transactionId(), e.attempts() + 1, reason,
                        delay.toSeconds());
            }
        } else if (e.attempts() == 0) {
            log.warn("Entry failed, retrying: seq={} id={} type={} tx={} reason={} delay={}s", e.seq(),
                    e.webhookId(), e.type(), e.transactionId(), reason, delay.toSeconds());
        } else {
            log.debug("Entry failed, retrying: seq={} id={} type={} tx={} attempts={} reason={} delay={}s", e.seq(),
                    e.webhookId(), e.type(), e.transactionId(), e.attempts() + 1, reason, delay.toSeconds());
        }
    }

    private void dead(Inbox.Entry e, String reason) throws SQLException {
        inbox.dead(e.seq(), reason);
        log.error("Entry dead: seq={} id={} type={} tx={} reason={}", e.seq(), e.webhookId(), e.type(),
                e.transactionId(), reason);
    }

    static Duration backoff(int attempts) {
        return attempts >= 9 ? MAX_BACKOFF : Duration.ofSeconds(1L << attempts);
    }

    /** Warns at most once per minute while the oldest pending entry is older than 5 minutes. */
    void checkStale() throws SQLException {
        var now = clock.instant();
        var oldest = inbox.stats().oldestPendingSeconds();
        if (oldest > 300 && now.isAfter(lastStaleWarn.plus(Duration.ofMinutes(1)))) {
            lastStaleWarn = now;
            log.warn("Oldest pending inbox entry is {}s old", oldest);
        }
    }

    private void cleanupHourly() throws SQLException {
        var now = clock.instant();
        if (now.isAfter(lastCleanup.plus(Duration.ofHours(1)))) {
            lastCleanup = now;
            log.debug("Inbox cleanup removed {} entries", inbox.cleanup());
        }
    }

    @Override
    public void close() {
        running = false;
        var t = thread;
        if (t != null) {
            LockSupport.unpark(t);
            try {
                t.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
