package de.kalypzo.pantebex.service;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Durable SQLite inbox of verified webhooks. One connection, all methods synchronized. */
final class Inbox implements AutoCloseable {
    private static final long CLEANUP_AFTER_MILLIS = Duration.ofDays(30).toMillis();

    // A pending payment.completed goes before every other type of the same transaction, otherwise by seq.
    private static final String NEXT_SQL = """
            SELECT seq, webhook_id, type, transaction_id, body, received_at, attempts FROM inbox i
            WHERE i.state = 'pending' AND i.next_try_at <= ?
              AND NOT EXISTS (SELECT 1 FROM inbox o WHERE o.state = 'pending' AND o.seq <> i.seq
                AND o.transaction_id = i.transaction_id
                AND ((o.type = 'payment.completed' AND i.type <> 'payment.completed')
                  OR ((o.type = 'payment.completed') = (i.type = 'payment.completed') AND o.seq < i.seq)))
            ORDER BY i.seq LIMIT 1""";

    private final Connection db;
    private final Clock clock;
    private volatile boolean writable = true;

    Inbox(Path dbFile, Clock clock) throws SQLException {
        this.clock = clock;
        db = DriverManager.getConnection("jdbc:sqlite:" + dbFile);
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA synchronous=FULL");
            s.execute("""
                    CREATE TABLE IF NOT EXISTS inbox (
                      seq            INTEGER PRIMARY KEY AUTOINCREMENT,
                      webhook_id     TEXT    NOT NULL UNIQUE,
                      type           TEXT    NOT NULL,
                      transaction_id TEXT,
                      body           TEXT    NOT NULL,
                      received_at    INTEGER NOT NULL,
                      state          TEXT    NOT NULL,
                      attempts       INTEGER NOT NULL DEFAULT 0,
                      next_try_at    INTEGER NOT NULL,
                      last_error     TEXT,
                      done_at        INTEGER
                    )""");
            s.execute("CREATE INDEX IF NOT EXISTS inbox_tx ON inbox (transaction_id)");
        }
    }

    /** False after the last write failed (full disk, read-only file); true again after the next successful write. */
    boolean writable() {
        return writable;
    }

    private long now() {
        return clock.millis();
    }

    /** Returns false if the webhook id already exists. */
    synchronized boolean insert(String webhookId, String type, @Nullable String transactionId, String body)
            throws SQLException {
        long now = now();
        try (PreparedStatement p = db.prepareStatement("""
                INSERT OR IGNORE INTO inbox (webhook_id, type, transaction_id, body, received_at, state, next_try_at)
                VALUES (?, ?, ?, ?, ?, 'pending', ?)""")) {
            p.setString(1, webhookId);
            p.setString(2, type);
            p.setString(3, transactionId);
            p.setString(4, body);
            p.setLong(5, now);
            p.setLong(6, now);
            boolean inserted = p.executeUpdate() == 1;
            writable = true;
            return inserted;
        } catch (SQLException e) {
            writable = false;
            throw e;
        }
    }

    synchronized Optional<Entry> next() throws SQLException {
        try (PreparedStatement p = db.prepareStatement(NEXT_SQL)) {
            p.setLong(1, now());
            try (ResultSet r = p.executeQuery()) {
                if (!r.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Entry(r.getLong(1), r.getString(2), r.getString(3), r.getString(4),
                        r.getString(5), Instant.ofEpochMilli(r.getLong(6)), r.getInt(7)));
            }
        }
    }

    synchronized void done(long seq) throws SQLException {
        update("UPDATE inbox SET state = 'done', done_at = ? WHERE seq = ?", now(), seq);
    }

    /** Makes every pending entry of the transaction due now, e.g. a refund in backoff once its order exists. */
    synchronized void wakeTransaction(String transactionId) throws SQLException {
        try (PreparedStatement p = db.prepareStatement(
                "UPDATE inbox SET next_try_at = ? WHERE transaction_id = ? AND state = 'pending'")) {
            p.setLong(1, now());
            p.setString(2, transactionId);
            p.executeUpdate();
            writable = true;
        } catch (SQLException e) {
            writable = false;
            throw e;
        }
    }

    synchronized void retry(long seq, Duration delay, String error) throws SQLException {
        try (PreparedStatement p = db.prepareStatement(
                "UPDATE inbox SET attempts = attempts + 1, next_try_at = ?, last_error = ? WHERE seq = ?")) {
            p.setLong(1, now() + delay.toMillis());
            p.setString(2, error);
            p.setLong(3, seq);
            p.executeUpdate();
            writable = true;
        } catch (SQLException e) {
            writable = false;
            throw e;
        }
    }

    synchronized void dead(long seq, String error) throws SQLException {
        try (PreparedStatement p =
                db.prepareStatement("UPDATE inbox SET state = 'dead', last_error = ? WHERE seq = ?")) {
            p.setString(1, error);
            p.setLong(2, seq);
            p.executeUpdate();
            writable = true;
        } catch (SQLException e) {
            writable = false;
            throw e;
        }
    }

    /** Deletes done entries older than 30 days; dead entries stay. */
    synchronized int cleanup() throws SQLException {
        try (PreparedStatement p = db.prepareStatement("DELETE FROM inbox WHERE state = 'done' AND done_at <= ?")) {
            p.setLong(1, now() - CLEANUP_AFTER_MILLIS);
            return p.executeUpdate();
        }
    }

    synchronized Stats stats() throws SQLException {
        try (Statement s = db.createStatement();
                ResultSet r = s.executeQuery("""
                        SELECT COUNT(CASE WHEN state = 'pending' THEN 1 END),
                               MIN(CASE WHEN state = 'pending' THEN received_at END),
                               COUNT(CASE WHEN state = 'dead' THEN 1 END) FROM inbox""")) {
            r.next();
            long oldest = r.getLong(2);
            long age = r.wasNull() ? 0 : Math.max(0, (now() - oldest) / 1000);
            return new Stats(r.getLong(1), age, r.getLong(3));
        }
    }

    private void update(String sql, long a, long b) throws SQLException {
        try (PreparedStatement p = db.prepareStatement(sql)) {
            p.setLong(1, a);
            p.setLong(2, b);
            p.executeUpdate();
            writable = true;
        } catch (SQLException e) {
            writable = false;
            throw e;
        }
    }

    @Override
    public synchronized void close() {
        try {
            db.close();
        } catch (SQLException e) {
            // nothing useful to do on shutdown
        }
    }

    record Entry(long seq, String webhookId, String type, @Nullable String transactionId, String body,
            Instant receivedAt, int attempts) {}

    record Stats(long pending, long oldestPendingSeconds, long dead) {}
}
