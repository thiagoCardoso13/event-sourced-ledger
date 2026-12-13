package com.thiago.ledger.eventstore;

import com.thiago.ledger.domain.Account;
import com.thiago.ledger.domain.AccountEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class EventStore {

    /** Key of the advisory lock that serialises appends. */
    static final long APPEND_LOCK = 7_319_001L;

    /** First key of the per-stream locks; the two-key form cannot collide with APPEND_LOCK. */
    static final int STREAM_LOCKS = 1;

    private final JdbcClient db;
    private final EventCodec codec;
    private final boolean orderedAppends;
    private final int snapshotEvery;

    public EventStore(JdbcClient db, EventCodec codec,
                      @Value("${ledger.ordered-appends}") boolean orderedAppends,
                      @Value("${ledger.snapshot-every}") int snapshotEvery) {
        this.db = db;
        this.codec = codec;
        this.orderedAppends = orderedAppends;
        this.snapshotEvery = snapshotEvery;
    }

    /**
     * Makes commands on the same streams queue until commit, instead of all deciding from the same
     * version and all but one failing. Taken in key order, so two transfers cannot deadlock. The unique
     * (stream_id, version) constraint remains the guarantee; this only avoids wasted work.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(UUID... streams) {
        Arrays.stream(streams).mapToInt(UUID::hashCode).distinct().sorted().forEach(key ->
                db.sql("SELECT pg_advisory_xact_lock(?, ?)").params(STREAM_LOCKS, key).query((rs, row) -> 0).single());
    }

    /** Current state of a stream: latest snapshot plus the events after it. */
    public Account load(UUID id) {
        Account start = db.sql("SELECT state::text FROM snapshots WHERE stream_id = ?")
                .param(id)
                .query(String.class)
                .optional()
                .map(state -> codec.read(state, Account.class))
                .orElseGet(() -> Account.empty(id));
        return start.replay(events(id, start.version(), Integer.MAX_VALUE).stream().map(StoredEvent::event).toList());
    }

    public List<StoredEvent> events(UUID id, int afterVersion, int upToVersion) {
        return db.sql("""
                        SELECT global_seq, stream_id, version, type, payload::text, occurred_at FROM events
                        WHERE stream_id = ? AND version > ? AND version <= ? ORDER BY version""")
                .params(id, afterVersion, upToVersion)
                .query(this::map)
                .list();
    }

    public List<StoredEvent> readAfter(long position, long upTo, int limit) {
        return db.sql("""
                        SELECT global_seq, stream_id, version, type, payload::text, occurred_at FROM events
                        WHERE global_seq > ? AND global_seq <= ? ORDER BY global_seq LIMIT ?""")
                .params(position, upTo, limit)
                .query(this::map)
                .list();
    }

    /**
     * Appends one event on top of the state it was decided from. If the stream moved on meanwhile,
     * the unique (stream_id, version) constraint fails the whole transaction.
     *
     * @return the global position of the new event
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public long append(Account state, AccountEvent event) {
        if (orderedAppends) {
            // Held until commit: nobody can take a higher position and commit before us, so a
            // reader that has seen position N never finds a new row below N afterwards.
            db.sql("SELECT pg_advisory_xact_lock(?)").param(APPEND_LOCK).query((rs, row) -> 0).single();
        }
        Account next = state.apply(event);
        long position;
        try {
            position = db.sql("""
                            INSERT INTO events (stream_id, version, type, payload)
                            VALUES (?, ?, ?, ?::jsonb) RETURNING global_seq""")
                    .params(state.id(), next.version(), codec.type(event), codec.encode(event))
                    .query(Long.class)
                    .single();
        } catch (DuplicateKeyException e) {
            throw new ConcurrencyConflict("stream " + state.id() + " changed concurrently", e);
        }
        if (snapshotEvery > 0 && next.version() % snapshotEvery == 0) {
            db.sql("""
                            INSERT INTO snapshots (stream_id, version, state) VALUES (?, ?, ?::jsonb)
                            ON CONFLICT (stream_id) DO UPDATE SET version = excluded.version, state = excluded.state
                            WHERE snapshots.version < excluded.version""")
                    .params(state.id(), next.version(), codec.encode(next))
                    .update();
        }
        return position;
    }

    private StoredEvent map(ResultSet rs, int row) throws SQLException {
        String type = rs.getString("type");
        return new StoredEvent(rs.getLong("global_seq"), rs.getObject("stream_id", UUID.class), rs.getInt("version"),
                type, rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                codec.decode(type, rs.getString("payload")));
    }
}
