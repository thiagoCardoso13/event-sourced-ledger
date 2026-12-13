# Plan: event-sourced bank ledger

## Goal
A ledger where the events are the only source of truth, and the trade-off between consistency
and complexity is visible and measured, not just described.

## Scope
- Accounts: open, deposit, withdraw, transfer, close. One currency, amounts in cents.
- Java 21, Spring Boot, PostgreSQL. Plain SQL: no event sourcing framework.
- CQRS: commands append events; an asynchronous projector builds the read model.

## Decisions
| Topic | Decision | Price paid |
|---|---|---|
| Concurrent writes to one account | Unique (stream, version), plus a lock per account | Commands on one account run one at a time |
| Transfers | Both events appended in one database transaction | Both accounts must live in one database |
| Projector ordering | Advisory lock so sequence order equals commit order | Commits are serialised |
| Retried requests | Idempotency key stored in the same transaction | One more table |
| Long streams | Snapshots every N events | A cache that must be disposable |

## Proof
- Unit tests of the aggregate (given events, when command, then events).
- Integration tests on a real PostgreSQL: concurrency, idempotency, replay, audit.
- A test that reproduces the lost-event bug of a naive projector.
- A script that measures throughput and replay time and writes the report.

## Out of scope
Authentication, several currencies, sagas across databases, event upcasting.
