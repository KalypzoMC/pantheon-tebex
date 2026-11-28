package de.kalypzo.pantebex.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InboxTest {

    /** Mutable clock for tests. */
    static final class TestClock extends Clock {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TempDir
    Path dir;

    TestClock clock;
    Inbox inbox;

    @BeforeEach
    void setUp() throws SQLException {
        clock = new TestClock();
        inbox = new Inbox(dir.resolve("inbox.db"), clock);
    }

    @AfterEach
    void tearDown() {
        inbox.close();
    }

    private void add(String id, String type, String tx) throws SQLException {
        assertThat(inbox.insert(id, type, tx, "{}")).isTrue();
    }

    @Test
    void duplicateWebhookIdIsIgnored() throws SQLException {
        assertThat(inbox.insert("w1", "payment.completed", "A", "{}")).isTrue();
        assertThat(inbox.insert("w1", "payment.completed", "A", "{}")).isFalse();
        assertThat(inbox.stats().pending()).isEqualTo(1);
    }

    @Test
    void nextReturnsOldestDue() throws SQLException {
        add("w1", "payment.completed", "A");
        add("w2", "payment.completed", "B");
        var e = inbox.next().orElseThrow();
        assertThat(e.seq()).isEqualTo(1);
        assertThat(e.webhookId()).isEqualTo("w1");
        assertThat(e.attempts()).isZero();
        assertThat(e.receivedAt()).isEqualTo(clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MILLIS));
    }

    @Test
    void laterEntryOfSameTransactionWaits() throws SQLException {
        add("w1", "payment.refunded", "A");
        add("w2", "payment.dispute.opened", "A");
        inbox.retry(1, Duration.ofMinutes(5), "x");
        assertThat(inbox.next()).isEmpty();
        add("w3", "payment.completed", "B");
        assertThat(inbox.next().orElseThrow().seq()).isEqualTo(3);
    }

    @Test
    void completedGoesBeforeEarlierRefundOfSameTransaction() throws SQLException {
        add("w1", "payment.refunded", "A");
        add("w2", "payment.completed", "A");
        assertThat(inbox.next().orElseThrow().seq()).isEqualTo(2);
    }

    @Test
    void deadEntryDoesNotBlock() throws SQLException {
        add("w1", "payment.refunded", "A");
        add("w2", "payment.dispute.opened", "A");
        inbox.dead(1, "bad");
        assertThat(inbox.next().orElseThrow().seq()).isEqualTo(2);
        assertThat(inbox.stats().dead()).isEqualTo(1);
    }

    @Test
    void retrySchedulesLater() throws SQLException {
        add("w1", "payment.completed", "A");
        inbox.retry(1, Duration.ofSeconds(10), "x");
        assertThat(inbox.next()).isEmpty();
        clock.advance(Duration.ofSeconds(10));
        var e = inbox.next().orElseThrow();
        assertThat(e.attempts()).isEqualTo(1);
    }

    @Test
    void cleanupRemovesOnlyOldDone() throws SQLException {
        add("w1", "payment.completed", "A");
        add("w2", "payment.completed", "B");
        add("w3", "payment.completed", "C");
        inbox.done(1);
        inbox.dead(3, "x");
        clock.advance(Duration.ofDays(30));
        inbox.done(2);
        clock.advance(Duration.ofDays(1));
        assertThat(inbox.cleanup()).isEqualTo(1);
        assertThat(inbox.stats().dead()).isEqualTo(1);
        assertThat(inbox.cleanup()).isZero();
    }

    @Test
    void statsReportOldestPending() throws SQLException {
        add("w1", "payment.completed", "A");
        clock.advance(Duration.ofSeconds(400));
        assertThat(inbox.stats().oldestPendingSeconds()).isEqualTo(400);
        assertThat(inbox.stats().pending()).isEqualTo(1);
    }

    @Test
    void entryWithoutTransactionIdIsNotBlocked() throws SQLException {
        assertThat(inbox.insert("w1", "payment.refunded", null, "{}")).isTrue();
        assertThat(inbox.insert("w2", "payment.refunded", null, "{}")).isTrue();
        inbox.retry(1, Duration.ofMinutes(1), "x");
        assertThat(inbox.next().orElseThrow().seq()).isEqualTo(2);
    }
}
