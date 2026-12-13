package com.thiago.ledger.query;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.thiago.ledger.domain.Account;
import com.thiago.ledger.domain.AccountEvent;
import com.thiago.ledger.eventstore.EventStore;
import com.thiago.ledger.eventstore.StoredEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Recomputes everything from the events and compares it with what the system believes. */
@Service
public class Audit {

    public record Report(long position, long events, int accounts, long deposited, long withdrawn, long totalBalance,
                         List<String> problems) {
        @JsonProperty
        public boolean consistent() {
            return problems.isEmpty();
        }
    }

    private static final int PAGE = 5_000;

    private final EventStore store;
    private final JdbcClient db;
    private final Queries queries;

    public Audit(EventStore store, JdbcClient db, Queries queries) {
        this.store = store;
        this.db = db;
        this.queries = queries;
    }

    /** REPEATABLE READ: events and views are seen as of one instant, even with writes going on. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report run() {
        long checkpoint = queries.checkpoint();
        Map<UUID, Account> accounts = new HashMap<>();
        Map<UUID, Long> inTransit = new HashMap<>();
        List<String> problems = new ArrayList<>();
        long count = 0;
        long deposited = 0;
        long withdrawn = 0;
        long position = 0;
        List<StoredEvent> page;
        do {
            page = store.readAfter(position, checkpoint, PAGE);
            for (StoredEvent stored : page) {
                position = stored.position();
                count++;
                Account before = accounts.getOrDefault(stored.streamId(), Account.empty(stored.streamId()));
                if (stored.version() != before.version() + 1) {
                    problems.add("gap in stream " + stored.streamId() + " at version " + stored.version());
                }
                Account after = before.apply(stored.event());
                accounts.put(after.id(), after);
                if (after.balance() < -after.overdraftLimit()) {
                    problems.add("account " + after.id() + " went past its overdraft limit");
                }
                switch (stored.event()) {
                    case AccountEvent.Deposited e -> deposited += e.amount();
                    case AccountEvent.Withdrawn e -> withdrawn += e.amount();
                    case AccountEvent.TransferSent e -> inTransit.merge(e.transferId(), -e.amount(), Long::sum);
                    case AccountEvent.TransferReceived e -> inTransit.merge(e.transferId(), e.amount(), Long::sum);
                    default -> { }
                }
            }
        } while (!page.isEmpty());

        inTransit.forEach((transfer, difference) -> {
            if (difference != 0) {
                problems.add("transfer " + transfer + " does not balance");
            }
        });
        long total = accounts.values().stream().mapToLong(Account::balance).sum();
        if (total != deposited - withdrawn) {
            problems.add("money was created or lost: balances " + total + ", expected " + (deposited - withdrawn));
        }
        compareWithReadModel(accounts, problems);
        return new Report(checkpoint, count, accounts.size(), deposited, withdrawn, total, problems);
    }

    private void compareWithReadModel(Map<UUID, Account> expected, List<String> problems) {
        Map<UUID, Account> missing = new HashMap<>(expected);
        db.sql("SELECT account_id, balance, closed, version FROM account_view").query(rs -> {
            UUID id = rs.getObject("account_id", UUID.class);
            Account account = missing.remove(id);
            if (account == null || account.balance() != rs.getLong("balance") || account.closed() != rs.getBoolean("closed")
                    || account.version() != rs.getInt("version")) {
                problems.add("read model differs from events for account " + id);
            }
        });
        missing.keySet().forEach(id -> problems.add("read model is missing account " + id));
    }
}
