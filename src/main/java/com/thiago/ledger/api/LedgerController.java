package com.thiago.ledger.api;

import com.thiago.ledger.command.CommandResult;
import com.thiago.ledger.command.LedgerService;
import com.thiago.ledger.domain.Account;
import com.thiago.ledger.eventstore.StoredEvent;
import com.thiago.ledger.projection.Projector;
import com.thiago.ledger.query.Audit;
import com.thiago.ledger.query.Queries;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LedgerController {

    static final String KEY = "Idempotency-Key";

    public record OpenAccount(@NotNull UUID accountId, @NotBlank @Size(max = 100) String owner,
                              @PositiveOrZero long overdraftLimit) {}

    public record Amount(@Positive long amount) {}

    public record Transfer(@NotNull UUID from, @NotNull UUID to, @Positive long amount) {}

    private final LedgerService ledger;
    private final Queries queries;
    private final Audit audit;
    private final Projector projector;

    public LedgerController(LedgerService ledger, Queries queries, Audit audit, Projector projector) {
        this.ledger = ledger;
        this.queries = queries;
        this.audit = audit;
        this.projector = projector;
    }

    @PostMapping("/accounts")
    ResponseEntity<CommandResult> open(@RequestHeader(KEY) String key, @Valid @RequestBody OpenAccount body) {
        return written(ledger.open(key, body.accountId(), body.owner(), body.overdraftLimit()));
    }

    @PostMapping("/accounts/{id}/deposits")
    ResponseEntity<CommandResult> deposit(@RequestHeader(KEY) String key, @PathVariable UUID id,
                                          @Valid @RequestBody Amount body) {
        return written(ledger.deposit(key, id, body.amount()));
    }

    @PostMapping("/accounts/{id}/withdrawals")
    ResponseEntity<CommandResult> withdraw(@RequestHeader(KEY) String key, @PathVariable UUID id,
                                           @Valid @RequestBody Amount body) {
        return written(ledger.withdraw(key, id, body.amount()));
    }

    @PostMapping("/transfers")
    ResponseEntity<CommandResult> transfer(@RequestHeader(KEY) String key, @Valid @RequestBody Transfer body) {
        return written(ledger.transfer(key, body.from(), body.to(), body.amount()));
    }

    @PostMapping("/accounts/{id}/closure")
    ResponseEntity<CommandResult> close(@RequestHeader(KEY) String key, @PathVariable UUID id) {
        return written(ledger.close(key, id));
    }

    /**
     * Served by the read model, which may lag. A client that needs to read its own write passes the
     * position returned by the command and gets 503 until the projector has reached it.
     */
    @GetMapping("/accounts/{id}")
    ResponseEntity<?> account(@PathVariable UUID id, @RequestParam(defaultValue = "0") long minPosition) {
        if (queries.checkpoint() < minPosition) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .header("Retry-After", "1")
                    .body(Map.of("detail", "read model has not reached position " + minPosition));
        }
        return ResponseEntity.ok(queries.account(id));
    }

    @GetMapping("/accounts/{id}/statement")
    List<Queries.StatementLine> statement(@PathVariable UUID id, @RequestParam(defaultValue = "50") int limit) {
        return queries.statement(id, Math.clamp(limit, 1, 500));
    }

    @GetMapping("/accounts/{id}/events")
    List<StoredEvent> events(@PathVariable UUID id) {
        return queries.events(id);
    }

    @GetMapping("/accounts/{id}/versions/{version}")
    Account at(@PathVariable UUID id, @PathVariable int version) {
        return queries.at(id, version);
    }

    @GetMapping("/admin/audit")
    Audit.Report audit() {
        return audit.run();
    }

    @PostMapping("/admin/projections/rebuild")
    Map<String, Long> rebuild() {
        return Map.of("eventsReplayed", projector.rebuild());
    }

    @GetMapping("/admin/stats")
    Map<String, Long> stats() {
        return Map.of("conflicts", ledger.conflicts(), "projectedPosition", queries.checkpoint());
    }

    private static ResponseEntity<CommandResult> written(CommandResult result) {
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED).body(result);
    }
}
