package com.thiago.ledger;

import com.thiago.ledger.command.LedgerService;
import com.thiago.ledger.projection.Projector;
import com.thiago.ledger.query.Audit;
import com.thiago.ledger.query.Queries;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One PostgreSQL for all tests. Events cannot be deleted, so each test works on its own accounts.
 * The background projector is off: tests decide when the read model catches up.
 */
@SpringBootTest(properties = {"ledger.projector.enabled=false", "ledger.snapshot-every=10"})
abstract class IntegrationTest {

    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired LedgerService ledger;
    @Autowired Projector projector;
    @Autowired Queries queries;
    @Autowired Audit audit;
    @Autowired JdbcClient db;

    static String key() {
        return UUID.randomUUID().toString();
    }

    UUID account(long balance) {
        UUID id = UUID.randomUUID();
        ledger.open(key(), id, "Test", 0);
        if (balance > 0) {
            ledger.deposit(key(), id, balance);
        }
        return id;
    }

    void project() {
        while (projector.projectBatch() > 0) {
            // catch up
        }
    }
}
