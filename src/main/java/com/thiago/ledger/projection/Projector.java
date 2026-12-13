package com.thiago.ledger.projection;

import com.thiago.ledger.domain.AccountEvent;
import com.thiago.ledger.eventstore.EventStore;
import com.thiago.ledger.eventstore.StoredEvent;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds the read model. Views and checkpoint change in the same transaction, so every event is
 * applied exactly once even if the process dies half way.
 */
@Component
public class Projector {

    static final int BATCH = 500;

    private final EventStore store;
    private final JdbcClient db;

    public Projector(EventStore store, JdbcClient db) {
        this.store = store;
        this.db = db;
    }

    /** Applies the next batch and returns how many events it held. */
    @Transactional
    public int projectBatch() {
        // FOR UPDATE: with several instances running, only one projects at a time.
        long position = lockCheckpoint();
        List<StoredEvent> events = store.readAfter(position, Long.MAX_VALUE, BATCH);
        events.forEach(this::apply);
        if (!events.isEmpty()) {
            moveCheckpoint(events.getLast().position());
        }
        return events.size();
    }

    /**
     * Throws the read model away and replays every event. It runs in one transaction with DELETE
     * (not TRUNCATE), so readers keep seeing the old rows until the new ones are committed.
     */
    @Transactional
    public long rebuild() {
        lockCheckpoint();
        db.sql("DELETE FROM statement_view").update();
        db.sql("DELETE FROM account_view").update();
        moveCheckpoint(0);
        long total = 0;
        for (int n = projectBatch(); n > 0; n = projectBatch()) {
            total += n;
        }
        return total;
    }

    private long lockCheckpoint() {
        return db.sql("SELECT position FROM projection_checkpoint WHERE id = 1 FOR UPDATE").query(Long.class).single();
    }

    private void moveCheckpoint(long position) {
        db.sql("UPDATE projection_checkpoint SET position = ? WHERE id = 1").param(position).update();
    }

    private void apply(StoredEvent stored) {
        UUID id = stored.streamId();
        switch (stored.event()) {
            case AccountEvent.Opened e -> db.sql("""
                            INSERT INTO account_view (account_id, owner, balance, closed, version)
                            VALUES (?, ?, 0, false, ?)""")
                    .params(id, e.owner(), stored.version())
                    .update();
            case AccountEvent.Closed e -> db.sql("UPDATE account_view SET closed = true, version = ? WHERE account_id = ?")
                    .params(stored.version(), id)
                    .update();
            case AccountEvent.Deposited e -> move(stored, null);
            case AccountEvent.Withdrawn e -> move(stored, null);
            case AccountEvent.TransferSent e -> move(stored, e.transferId());
            case AccountEvent.TransferReceived e -> move(stored, e.transferId());
        }
    }

    private void move(StoredEvent stored, UUID transferId) {
        long delta = stored.event().delta();
        long balance = db.sql("""
                        UPDATE account_view SET balance = balance + ?, version = ?
                        WHERE account_id = ? RETURNING balance""")
                .params(delta, stored.version(), stored.streamId())
                .query(Long.class)
                .single();
        db.sql("""
                        INSERT INTO statement_view
                            (global_seq, account_id, kind, amount, balance_after, transfer_id, occurred_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""")
                .params(stored.position(), stored.streamId(), stored.type(), delta, balance, transferId,
                        stored.occurredAt().atOffset(ZoneOffset.UTC))
                .update();
    }
}
