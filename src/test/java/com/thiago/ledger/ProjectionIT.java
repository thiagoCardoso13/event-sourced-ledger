package com.thiago.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.thiago.ledger.query.Queries;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectionIT extends IntegrationTest {

    @Test
    void rebuildingGivesTheSameReadModel() {
        UUID id = account(700);
        ledger.withdraw(key(), id, 200);
        ledger.transfer(key(), id, account(0), 100);
        project();
        List<Queries.StatementLine> before = queries.statement(id, 10);

        long replayed = projector.rebuild();

        assertThat(replayed).isEqualTo(audit.run().events());
        assertThat(queries.statement(id, 10)).isEqualTo(before);
        assertThat(before).extracting(Queries.StatementLine::balanceAfter).containsExactly(400L, 500L, 700L);
    }

    @Test
    void auditFindsAReadModelThatDriftedAndRebuildRepairsIt() {
        UUID id = account(100);
        project();
        db.sql("UPDATE account_view SET balance = balance + 1 WHERE account_id = ?").param(id).update();

        assertThat(audit.run().problems()).containsExactly("read model differs from events for account " + id);

        projector.rebuild();
        assertThat(audit.run().consistent()).isTrue();
    }

    @Test
    void pastStatesCanBeReconstructed() {
        UUID id = account(100);
        ledger.withdraw(key(), id, 100);
        ledger.close(key(), id);

        assertThat(queries.at(id, 2).balance()).isEqualTo(100);
        assertThat(queries.at(id, 3).closed()).isFalse();
        assertThat(queries.at(id, 4).closed()).isTrue();
    }
}
