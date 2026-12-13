package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.thiago.ledger.command.LedgerService;
import com.thiago.ledger.domain.Rejection;
import com.thiago.ledger.eventstore.EventStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class ConcurrencyIT extends IntegrationTest {

    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        UUID id = account(1000);
        AtomicInteger accepted = new AtomicInteger();

        inParallel(40, i -> () -> {
            try {
                ledger.withdraw(key(), id, 100);
                accepted.incrementAndGet();
            } catch (Rejection expected) {
                assertThat(expected.reason()).isEqualTo(Rejection.Reason.NOT_ALLOWED);
            }
            return null;
        });

        project();
        assertThat(accepted).hasValue(10);
        assertThat(queries.account(id).balance()).isZero();
    }

    @Test
    void streamLocksAvoidTheRetriesThatOptimisticConcurrencyNeeds() throws Exception {
        UUID id = account(1000);
        long before = ledger.conflicts();
        inParallel(100, i -> () -> ledger.withdraw(key(), id, 1));
        assertThat(ledger.conflicts()).isEqualTo(before);

        var optimistic = new LedgerService(store, db, tx, false);
        inParallel(100, i -> () -> optimistic.withdraw(key(), id, 1));
        assertThat(optimistic.conflicts()).isPositive();

        project();
        assertThat(queries.account(id).balance()).isEqualTo(800);
    }

    @Test
    void oppositeTransfersDoNotDeadlock() throws Exception {
        UUID a = account(1000);
        UUID b = account(1000);
        inParallel(100, i -> () -> ledger.transfer(key(), i % 2 == 0 ? a : b, i % 2 == 0 ? b : a, 1));
        project();
        assertThat(queries.account(a).balance()).isEqualTo(1000);
    }

    @Autowired EventStore store;
    @Autowired TransactionTemplate tx;

    @Test
    void randomTransfersKeepTheTotalWhileTheProjectorRuns() throws Exception {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(account(10_000));
        }
        AtomicBoolean done = new AtomicBoolean();
        try (var background = Executors.newSingleThreadExecutor()) {
            Future<?> projecting = background.submit(() -> {
                while (!done.get()) {
                    projector.projectBatch();
                }
            });
            try {
                inParallel(300, i -> () -> {
                    Random random = new Random(i);
                    UUID from = ids.get(random.nextInt(ids.size()));
                    UUID to = ids.get((ids.indexOf(from) + 1 + random.nextInt(ids.size() - 1)) % ids.size());
                    try {
                        ledger.transfer(key(), from, to, 1 + random.nextInt(5_000));
                    } catch (Rejection insufficientFunds) {
                        assertThat(insufficientFunds.reason()).isEqualTo(Rejection.Reason.NOT_ALLOWED);
                    }
                    return null;
                });
            } finally {
                done.set(true);
            }
            projecting.get();
        }

        project();
        assertThat(ids.stream().mapToLong(id -> queries.account(id).balance()).sum()).isEqualTo(50_000);
        assertThat(audit.run().problems()).isEmpty();
    }

    @Test
    void twoRequestsWithTheSameKeyAtOnceActOnce() throws Exception {
        UUID id = account(1000);
        for (int round = 0; round < 10; round++) {
            String key = key();
            inParallel(8, i -> () -> ledger.withdraw(key, id, 10));
        }
        project();
        assertThat(queries.account(id).balance()).isEqualTo(900);
    }

    private interface Task {
        Callable<Object> at(int index);
    }

    private static void inParallel(int count, Task task) throws Exception {
        List<Callable<Object>> calls = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            calls.add(task.at(i));
        }
        try (var pool = Executors.newFixedThreadPool(16)) {
            for (Future<Object> result : pool.invokeAll(calls)) {
                result.get();
            }
        }
    }
}
