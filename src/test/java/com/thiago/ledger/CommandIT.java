package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.thiago.ledger.command.CommandResult;
import com.thiago.ledger.domain.Rejection;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

class CommandIT extends IntegrationTest {

    @Test
    void transferWritesBothSidesOrNeither() {
        UUID from = account(500);
        UUID to = account(0);
        ledger.close(key(), account(0));

        ledger.transfer(key(), from, to, 200);
        assertThatThrownBy(() -> ledger.transfer(key(), from, UUID.randomUUID(), 100)).isInstanceOf(Rejection.class);
        assertThatThrownBy(() -> ledger.transfer(key(), from, to, 301)).isInstanceOf(Rejection.class);

        project();
        assertThat(queries.account(from).balance()).isEqualTo(300);
        assertThat(queries.account(to).balance()).isEqualTo(200);
        assertThat(queries.events(from)).hasSize(3);
        assertThat(audit.run().problems()).isEmpty();
    }

    @Test
    void repeatingACommandWithTheSameKeyHasNoEffect() {
        UUID id = account(100);
        String key = key();

        CommandResult first = ledger.withdraw(key, id, 30);
        CommandResult second = ledger.withdraw(key, id, 30);

        assertThat(second.replayed()).isTrue();
        assertThat(second.position()).isEqualTo(first.position());
        assertThat(queries.events(id)).hasSize(3);
        assertThatThrownBy(() -> ledger.withdraw(key, id, 31)).isInstanceOfSatisfying(Rejection.class,
                e -> assertThat(e.reason()).isEqualTo(Rejection.Reason.KEY_REUSED));
    }

    @Test
    void aRejectedCommandDoesNotUseUpItsKey() {
        UUID id = account(0);
        String key = key();
        assertThatThrownBy(() -> ledger.withdraw(key, id, 10)).isInstanceOf(Rejection.class);

        ledger.deposit(key(), id, 10);

        assertThat(ledger.withdraw(key, id, 10).replayed()).isFalse();
    }

    @Test
    void theDatabaseRefusesToRewriteHistory() {
        account(100);
        for (String sql : new String[] {"UPDATE events SET version = version", "DELETE FROM events", "TRUNCATE events"}) {
            assertThatThrownBy(() -> db.sql(sql).update())
                    .isInstanceOf(DataAccessException.class)
                    .hasMessageContaining("append-only");
        }
    }

    @Test
    void snapshotsAreOnlyACache() {
        UUID id = account(1);
        for (int i = 0; i < 30; i++) {
            ledger.deposit(key(), id, 1);
        }
        assertThat(db.sql("SELECT version FROM snapshots WHERE stream_id = ?").param(id).query(Integer.class).single())
                .isEqualTo(30);

        ledger.withdraw(key(), id, 31);
        db.sql("DELETE FROM snapshots").update();

        assertThatThrownBy(() -> ledger.withdraw(key(), id, 1)).isInstanceOf(Rejection.class);
    }
}
