package com.thiago.ledger.command;

import com.thiago.ledger.domain.Account;
import com.thiago.ledger.domain.Rejection;
import com.thiago.ledger.eventstore.ConcurrencyConflict;
import com.thiago.ledger.eventstore.EventStore;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** The command side: load, decide, append, all in one transaction, retried on conflict. */
@Service
public class LedgerService {

    static final int MAX_ATTEMPTS = 50;

    private final EventStore store;
    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final AtomicLong conflicts = new AtomicLong();

    private final boolean streamLocks;

    public LedgerService(EventStore store, JdbcClient db, TransactionTemplate tx,
                         @Value("${ledger.stream-locks}") boolean streamLocks) {
        this.streamLocks = streamLocks;
        this.store = store;
        this.db = db;
        this.tx = tx;
    }

    public CommandResult open(String key, UUID id, String owner, long overdraftLimit) {
        return execute(key, "open " + id + " " + overdraftLimit + " " + owner, () -> {
            lock(id);
            Account account = store.load(id);
            return store.append(account, account.open(owner, overdraftLimit));
        });
    }

    public CommandResult deposit(String key, UUID id, long amount) {
        return execute(key, "deposit " + id + " " + amount, () -> {
            lock(id);
            Account account = store.load(id);
            return store.append(account, account.deposit(amount));
        });
    }

    public CommandResult withdraw(String key, UUID id, long amount) {
        return execute(key, "withdraw " + id + " " + amount, () -> {
            lock(id);
            Account account = store.load(id);
            return store.append(account, account.withdraw(amount));
        });
    }

    /** Both sides are written or neither is: money cannot be in flight. */
    public CommandResult transfer(String key, UUID from, UUID to, long amount) {
        return execute(key, "transfer " + from + " " + to + " " + amount, () -> {
            UUID transferId = UUID.randomUUID();
            lock(from, to);
            Account source = store.load(from);
            Account target = store.load(to);
            var sent = source.send(transferId, to, amount);
            var received = target.receive(transferId, from, amount);
            store.append(source, sent);
            return store.append(target, received);
        });
    }

    public CommandResult close(String key, UUID id) {
        return execute(key, "close " + id, () -> {
            lock(id);
            Account account = store.load(id);
            return store.append(account, account.close());
        });
    }

    private void lock(UUID... streams) {
        if (streamLocks) {
            store.lock(streams);
        }
    }

    /** Number of times a command had to be decided again since start-up. */
    public long conflicts() {
        return conflicts.get();
    }

    private CommandResult execute(String key, String request, Supplier<Long> decide) {
        for (int attempt = 1; ; attempt++) {
            try {
                return tx.execute(status -> once(key, request, decide));
            } catch (ConcurrencyConflict e) {
                conflicts.incrementAndGet();
                if (attempt == MAX_ATTEMPTS) {
                    throw e;
                }
                pause(attempt);
            }
        }
    }

    private CommandResult once(String key, String request, Supplier<Long> decide) {
        // A concurrent request with the same key waits here until the first one commits or rolls back.
        int claimed = db.sql("INSERT INTO commands (idempotency_key, request) VALUES (?, ?) ON CONFLICT DO NOTHING")
                .params(key, request)
                .update();
        if (claimed == 0) {
            var first = db.sql("SELECT request, position FROM commands WHERE idempotency_key = ?")
                    .param(key)
                    .query((rs, row) -> new Previous(rs.getString("request"), rs.getLong("position")))
                    .single();
            if (!first.request().equals(request)) {
                throw new Rejection(Rejection.Reason.KEY_REUSED, "idempotency key was used for another request");
            }
            return new CommandResult(first.position(), true);
        }
        long position = decide.get();
        db.sql("UPDATE commands SET position = ? WHERE idempotency_key = ?").params(position, key).update();
        return new CommandResult(position, false);
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, 2L + Math.min(attempt, 20)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while retrying", e);
        }
    }

    private record Previous(String request, long position) {}
}
