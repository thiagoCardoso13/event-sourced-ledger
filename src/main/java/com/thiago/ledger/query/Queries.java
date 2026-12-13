package com.thiago.ledger.query;

import com.thiago.ledger.domain.Account;
import com.thiago.ledger.domain.AccountEvent;
import com.thiago.ledger.domain.Rejection;
import com.thiago.ledger.eventstore.EventStore;
import com.thiago.ledger.eventstore.StoredEvent;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** The query side. Balances come from the read model; history comes straight from the events. */
@Service
public class Queries {

    public record AccountView(UUID accountId, String owner, long balance, boolean closed, int version) {}

    public record StatementLine(long position, String kind, long amount, long balanceAfter, UUID transferId,
                                OffsetDateTime occurredAt) {}

    private final JdbcClient db;
    private final EventStore store;

    public Queries(JdbcClient db, EventStore store) {
        this.db = db;
        this.store = store;
    }

    public long checkpoint() {
        return db.sql("SELECT position FROM projection_checkpoint WHERE id = 1").query(Long.class).single();
    }

    public AccountView account(UUID id) {
        return db.sql("SELECT account_id, owner, balance, closed, version FROM account_view WHERE account_id = ?")
                .param(id)
                .query((rs, row) -> new AccountView(rs.getObject("account_id", UUID.class), rs.getString("owner"),
                        rs.getLong("balance"), rs.getBoolean("closed"), rs.getInt("version")))
                .optional()
                .orElseThrow(() -> notFound(id));
    }

    public List<StatementLine> statement(UUID id, int limit) {
        account(id);
        return db.sql("""
                        SELECT global_seq, kind, amount, balance_after, transfer_id, occurred_at
                        FROM statement_view WHERE account_id = ? ORDER BY global_seq DESC LIMIT ?""")
                .params(id, limit)
                .query((rs, row) -> new StatementLine(rs.getLong("global_seq"), rs.getString("kind"),
                        rs.getLong("amount"), rs.getLong("balance_after"), rs.getObject("transfer_id", UUID.class),
                        rs.getObject("occurred_at", OffsetDateTime.class)))
                .list();
    }

    public List<StoredEvent> events(UUID id) {
        List<StoredEvent> events = store.events(id, 0, Integer.MAX_VALUE);
        if (events.isEmpty()) {
            throw notFound(id);
        }
        return events;
    }

    /** Time travel: the account as it was right after its event number {@code version}. */
    public Account at(UUID id, int version) {
        List<AccountEvent> events = store.events(id, 0, version).stream().map(StoredEvent::event).toList();
        if (events.isEmpty()) {
            throw notFound(id);
        }
        return Account.empty(id).replay(events);
    }

    private static Rejection notFound(UUID id) {
        return new Rejection(Rejection.Reason.NOT_FOUND, "account " + id + " does not exist");
    }
}
