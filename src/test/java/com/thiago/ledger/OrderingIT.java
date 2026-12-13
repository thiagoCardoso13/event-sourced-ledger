package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.thiago.ledger.domain.Account;
import com.thiago.ledger.eventstore.EventCodec;
import com.thiago.ledger.eventstore.EventStore;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A sequence hands out numbers at insert time, but rows become visible at commit time. A projector
 * that remembers "I have read up to N" can therefore skip a lower number that commits later.
 */
class OrderingIT extends IntegrationTest {

    @Autowired EventStore store;
    @Autowired EventCodec codec;
    @Autowired TransactionTemplate tx;

    @Test
    void withoutTheLockTheProjectorSilentlyLosesAnEvent() throws Exception {
        EventStore unordered = new EventStore(db, codec, false, 0);
        UUID slow = UUID.randomUUID();
        UUID fast = UUID.randomUUID();
        project();
        var inserted = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<?> slowTransaction = pool.submit(() -> tx.executeWithoutResult(status -> {
                open(unordered, slow);
                inserted.countDown();
                await(commit);
            }));
            await(inserted);
            tx.executeWithoutResult(status -> open(unordered, fast));
            project();
            commit.countDown();
            slowTransaction.get();
        }
        project();

        assertThat(db.sql("SELECT count(*) FROM account_view WHERE account_id IN (?, ?)")
                .params(slow, fast).query(Integer.class).single()).isEqualTo(1);
        assertThat(audit.run().problems()).containsExactly("read model is missing account " + slow);

        projector.rebuild();
        assertThat(audit.run().problems()).isEmpty();
    }

    @Test
    void withTheLockALaterAppendWaitsForTheEarlierCommit() throws Exception {
        var inserted = new CountDownLatch(1);
        var commit = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Future<?> first = pool.submit(() -> tx.executeWithoutResult(status -> {
                open(store, UUID.randomUUID());
                inserted.countDown();
                await(commit);
            }));
            await(inserted);
            Future<?> second = pool.submit(() -> tx.executeWithoutResult(status -> open(store, UUID.randomUUID())));

            try {
                second.get(500, TimeUnit.MILLISECONDS);
                throw new AssertionError("the second append did not wait");
            } catch (TimeoutException expected) {
                commit.countDown();
            }
            first.get();
            second.get(5, TimeUnit.SECONDS);
        }
        project();
        assertThat(audit.run().problems()).isEmpty();
    }

    private static void open(EventStore target, UUID id) {
        Account account = Account.empty(id);
        target.append(account, account.open("Test", 0));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out");
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
