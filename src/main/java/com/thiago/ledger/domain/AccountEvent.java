package com.thiago.ledger.domain;

import java.util.UUID;

/** Facts about one account. Amounts are positive integers in cents. */
public sealed interface AccountEvent {

    record Opened(String owner, long overdraftLimit) implements AccountEvent {}

    record Deposited(long amount) implements AccountEvent {}

    record Withdrawn(long amount) implements AccountEvent {}

    record TransferSent(UUID transferId, UUID to, long amount) implements AccountEvent {}

    record TransferReceived(UUID transferId, UUID from, long amount) implements AccountEvent {}

    record Closed() implements AccountEvent {}

    /** How this event moves the balance of its account. */
    default long delta() {
        return switch (this) {
            case Deposited e -> e.amount();
            case TransferReceived e -> e.amount();
            case Withdrawn e -> -e.amount();
            case TransferSent e -> -e.amount();
            case Opened e -> 0;
            case Closed e -> 0;
        };
    }
}
