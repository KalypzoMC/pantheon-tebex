package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.grpc.Status;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

class WorkerTest {
    @TempDir
    Path dir;

    InboxTest.TestClock clock = new InboxTest.TestClock();
    Inbox inbox;
    FakeOrderWrites writes = new FakeOrderWrites();
    Worker worker;
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    Logger workerLog = (Logger) LoggerFactory.getLogger(Worker.class);

    @BeforeEach
    void setUp() throws SQLException {
        inbox = new Inbox(dir.resolve("inbox.db"), clock);
        worker = new Worker(inbox, new Processor(writes, clock), clock);
        logs.start();
        workerLog.addAppender(logs);
        workerLog.setLevel(Level.DEBUG);
    }

    @AfterEach
    void tearDown() {
        workerLog.detachAppender(logs);
        worker.close();
        inbox.close();
    }

    /** Inserts a webhook like production: minimised body. */
    void insert(String fixture) throws SQLException {
        var w = ProcessorTest.fixture(fixture);
        var type = w.get("type").getAsString();
        inbox.insert(w.get("id").getAsString(), type, TebexPayload.transactionId(type, w),
                TebexPayload.minimize(w).toString());
    }

    long count(Level level) {
        return logs.list.stream().filter(e -> e.getLevel() == level).count();
    }

    @Test
    void completedEntryIsDone() throws Exception {
        insert("payment-completed.json");
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().pending()).isZero();
        assertThat(count(Level.INFO)).isEqualTo(1);
        assertThat(worker.runOnce()).isFalse();
    }

    @Test
    void transientErrorRetriesWithDoublingBackoff() throws Exception {
        insert("payment-completed.json");
        writes.failNext(3, Status.Code.UNAVAILABLE, null);
        for (long seconds : new long[] {1, 2, 4}) {
            assertThat(worker.runOnce()).isTrue();
            clock.advance(Duration.ofSeconds(seconds).minusMillis(1));
            assertThat(worker.runOnce()).isFalse();
            clock.advance(Duration.ofMillis(1));
        }
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void backoffNeverExceedsFiveMinutes() throws Exception {
        insert("payment-completed.json");
        var seq = inbox.next().orElseThrow().seq();
        for (int i = 0; i < 20; i++) {
            inbox.retry(seq, Duration.ZERO, "x");
        }
        writes.failNext(1, Status.Code.UNAVAILABLE, null);
        assertThat(worker.runOnce()).isTrue();
        clock.advance(Duration.ofMinutes(5).minusMillis(1));
        assertThat(worker.runOnce()).isFalse();
        clock.advance(Duration.ofMillis(1));
        assertThat(inbox.next()).isPresent();
    }

    @Test
    void refundForMissingOrderRetriesThenDiesAfterSevenDays() throws Exception {
        insert("payment-refunded.json");
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats()).extracting(Inbox.Stats::dead).isEqualTo(0L);
        assertThat(inbox.stats().pending()).isEqualTo(1);
        clock.advance(Duration.ofDays(7).plusSeconds(1));
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().dead()).isEqualTo(1);
        assertThat(inbox.stats().pending()).isZero();
        assertThat(count(Level.ERROR)).isEqualTo(1);
    }

    @Test
    void refundInBackoffIsDueRightAfterItsOrder() throws Exception {
        insert("payment-refunded.json");
        assertThat(worker.runOnce()).isTrue(); // order missing: backoff
        insert("payment-completed.json");
        assertThat(worker.runOnce()).isTrue(); // completed goes first
        assertThat(worker.runOnce()).isTrue(); // refund due without waiting for its backoff
        assertThat(inbox.stats().pending()).isZero();
        assertThat(writes.orders.get("tbx-13032326a67685-c8b8ac").status()).isNotEqualTo(1L);
    }

    @Test
    void cancelledIsTransient() throws Exception {
        insert("payment-completed.json");
        writes.failNext(1, Status.Code.CANCELLED, null);
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().dead()).isZero();
        assertThat(inbox.stats().pending()).isEqualTo(1);
    }

    @Test
    void errorInLoopKeepsThreadAlive() throws Exception {
        insert("payment-completed.json");
        writes.failNext(1, new AssertionError("boom"));
        worker.start();
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3))
                .until(() -> inbox.stats().pending() == 0);
        assertThat(count(Level.ERROR)).isEqualTo(1);
        assertThat(worker.isAlive()).isTrue();
    }

    @Test
    void invalidArgumentIsDeadImmediately() throws Exception {
        insert("payment-completed.json");
        writes.failNext(1, Status.Code.INVALID_ARGUMENT, null);
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().dead()).isEqualTo(1);
    }

    @Test
    void unparsableBodyIsDeadImmediately() throws Exception {
        inbox.insert("bad", "payment.completed", "tbx-1", "{nope");
        assertThat(worker.runOnce()).isTrue();
        assertThat(inbox.stats().dead()).isEqualTo(1);
        assertThat(count(Level.ERROR)).isEqualTo(1);
    }

    @Test
    void transientErrorWarnsOnceThenDebug() throws Exception {
        insert("payment-completed.json");
        writes.failNext(3, Status.Code.UNAVAILABLE, null);
        for (int i = 0; i < 3; i++) {
            assertThat(worker.runOnce()).isTrue();
            clock.advance(Duration.ofMinutes(10));
        }
        assertThat(count(Level.WARN)).isEqualTo(1);
        assertThat(count(Level.DEBUG)).isEqualTo(2);
    }

    @Test
    void unauthenticatedIsErrorEveryTime() throws Exception {
        insert("payment-completed.json");
        writes.failNext(2, Status.Code.UNAUTHENTICATED, null);
        for (int i = 0; i < 2; i++) {
            assertThat(worker.runOnce()).isTrue();
            clock.advance(Duration.ofMinutes(10));
        }
        assertThat(count(Level.ERROR)).isEqualTo(2);
    }

    @Test
    void partialFailureReprocessesWholeEntry() throws Exception {
        insert("payment-completed.json");
        writes.failNext(1, Status.Code.UNAVAILABLE, "addPending");
        assertThat(worker.runOnce()).isTrue();
        clock.advance(Duration.ofSeconds(1));
        assertThat(worker.runOnce()).isTrue();
        assertThat(writes.createCalls).isEqualTo(2);
        assertThat(writes.calls("addPending")).hasSize(1);
        assertThat(inbox.stats().pending()).isZero();
    }

    @Test
    void staleWarningAtMostOncePerMinute() throws Exception {
        insert("payment-completed.json");
        clock.advance(Duration.ofSeconds(301));
        worker.checkStale();
        worker.checkStale();
        assertThat(count(Level.WARN)).isEqualTo(1);
        clock.advance(Duration.ofSeconds(61));
        worker.checkStale();
        assertThat(count(Level.WARN)).isEqualTo(2);
    }

    @Test
    void threadProcessesAfterWake() throws Exception {
        worker.start();
        insert("payment-completed.json");
        worker.wake();
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(3))
                .until(() -> inbox.stats().pending() == 0);
    }
}
