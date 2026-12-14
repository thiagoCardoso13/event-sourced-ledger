# Event-sourced ledger

A bank ledger where the **events are the only source of truth**: accounts, deposits, withdrawals and
transfers, with CQRS, replay and consistency checks. Java 21, Spring Boot, PostgreSQL, plain SQL.

The point is not only to use event sourcing, but to show what it costs.

![A recorded run: without the ordering lock the read model ends with wrong balances](docs/demo.gif)

## How it works

```
command ─▶ load stream ─▶ decide ─▶ append events        (one transaction)
                                         │
                                    events table  ◀── audit replays it all and compares
                                         │
                                    projector (async) ─▶ account_view, statement_view ─▶ queries
```

- **Append-only:** a database trigger rejects `UPDATE`, `DELETE` and `TRUNCATE` on the events.
- **Optimistic concurrency:** `UNIQUE (stream_id, version)`; the loser reloads and decides again.
- **No retry storms:** commands on the same account also queue on an advisory lock. With optimistic
  concurrency alone, a busy account spent most of its time redoing work and some requests gave up.
- **Atomic transfers:** both sides are appended in one transaction, so money is never in flight.
- **Idempotency:** every command needs an `Idempotency-Key`, stored in the same transaction.
- **Exactly-once projection:** views and checkpoint are updated together.
- **Snapshots:** a disposable cache for long streams.
- **Rebuild:** the read model can be thrown away and replayed while readers are still served.
- **Time travel:** any past state of an account can be reconstructed.

## The bug this project reproduces on purpose

A sequence hands out positions at insert time, but rows become visible at commit time. A projector that
remembers "I have read up to 11" never sees position 10 if it commits later. Nothing fails; the balance
is just wrong.

The fix here is an advisory lock that serialises appends, so position order equals commit order. It is
not free: commits can no longer be grouped. [`OrderingIT`](src/test/java/com/thiago/ledger/OrderingIT.java)
reproduces the bug deterministically, and the [report](https://thiagocardoso13.github.io/event-sourced-ledger/)
measures both the damage and the price.

## Run it

Needs Docker.

```bash
docker compose --profile app up --build
```

```bash
ID=$(uuidgen)
curl -X POST localhost:8080/accounts -H "Idempotency-Key: $(uuidgen)" -H "Content-Type: application/json" \
  -d "{\"accountId\":\"$ID\",\"owner\":\"Ana\",\"overdraftLimit\":0}"
curl -X POST localhost:8080/accounts/$ID/deposits -H "Idempotency-Key: $(uuidgen)" \
  -H "Content-Type: application/json" -d '{"amount":5000}'
curl localhost:8080/accounts/$ID
curl localhost:8080/admin/audit
```

Amounts are in cents.

| Method and path | What it does |
|---|---|
| `POST /accounts` | Open an account |
| `POST /accounts/{id}/deposits`, `/withdrawals`, `/closure` | Commands on one account |
| `POST /transfers` | Move money between two accounts |
| `GET /accounts/{id}?minPosition=N` | Balance; `503` until the read model reaches your write |
| `GET /accounts/{id}/statement` | Statement from the read model |
| `GET /accounts/{id}/events`, `/versions/{n}` | History and past states |
| `GET /admin/audit` | Replays every event and reports any inconsistency |
| `POST /admin/projections/rebuild` | Rebuilds the read model |

## Test and measure

```bash
./mvnw verify
```

The integration tests use a real PostgreSQL (Testcontainers): concurrent withdrawals against one balance,
300 random transfers with the projector running, the same key sent in parallel, a drifted read model
and the lost-event race.

```bash
./mvnw package -DskipTests && python3 scripts/report.py
```

The script deletes this project's local database, runs the load tests and rewrites `docs/`.

## Trade-offs and limits

- A transfer touches two streams in one transaction, so both accounts must live in the same database.
  Across databases this would need a saga and compensating events.
- Ordered appends put a ceiling on write throughput. Alternatives are partitioning the log or reading
  by transaction snapshot (`pg_snapshot_xmin`), both more complex.
- The read model lags behind the writes; `minPosition` makes that explicit to the client.
- There is no authentication, only one currency and no event versioning. The `/admin` endpoints are open:
  this is a study project, not something to expose.
