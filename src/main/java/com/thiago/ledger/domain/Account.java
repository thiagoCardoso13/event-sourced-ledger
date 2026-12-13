package com.thiago.ledger.domain;

import java.util.List;
import java.util.UUID;

/**
 * The write-side state of an account: a fold over its events. Decision methods check the rules
 * and return the new event without changing anything.
 */
public record Account(UUID id, String owner, long overdraftLimit, long balance, boolean closed, int version) {

    public static final long MAX_AMOUNT = 100_000_000_000L;

    public static Account empty(UUID id) {
        return new Account(id, null, 0, 0, false, 0);
    }

    public boolean exists() {
        return version > 0;
    }

    public Account apply(AccountEvent event) {
        int next = version + 1;
        return switch (event) {
            case AccountEvent.Opened e -> new Account(id, e.owner(), e.overdraftLimit(), 0, false, next);
            case AccountEvent.Closed e -> new Account(id, owner, overdraftLimit, balance, true, next);
            default -> new Account(id, owner, overdraftLimit, Math.addExact(balance, event.delta()), closed, next);
        };
    }

    public Account replay(List<AccountEvent> events) {
        Account state = this;
        for (AccountEvent event : events) {
            state = state.apply(event);
        }
        return state;
    }

    public AccountEvent open(String newOwner, long limit) {
        require(!exists(), Rejection.Reason.ALREADY_EXISTS, "account already exists");
        require(newOwner != null && !newOwner.isBlank(), Rejection.Reason.INVALID, "owner is required");
        require(limit >= 0 && limit <= MAX_AMOUNT, Rejection.Reason.INVALID, "invalid overdraft limit");
        return new AccountEvent.Opened(newOwner.strip(), limit);
    }

    public AccountEvent deposit(long amount) {
        requireUsable(amount);
        return new AccountEvent.Deposited(amount);
    }

    public AccountEvent withdraw(long amount) {
        requireUsable(amount);
        requireFunds(amount);
        return new AccountEvent.Withdrawn(amount);
    }

    public AccountEvent send(UUID transferId, UUID to, long amount) {
        requireUsable(amount);
        require(!id.equals(to), Rejection.Reason.INVALID, "cannot transfer to the same account");
        requireFunds(amount);
        return new AccountEvent.TransferSent(transferId, to, amount);
    }

    public AccountEvent receive(UUID transferId, UUID from, long amount) {
        requireUsable(amount);
        return new AccountEvent.TransferReceived(transferId, from, amount);
    }

    public AccountEvent close() {
        requireOpen();
        require(balance == 0, Rejection.Reason.NOT_ALLOWED, "balance must be zero to close");
        return new AccountEvent.Closed();
    }

    private void requireOpen() {
        require(exists(), Rejection.Reason.NOT_FOUND, "account " + id + " does not exist");
        require(!closed, Rejection.Reason.NOT_ALLOWED, "account " + id + " is closed");
    }

    private void requireUsable(long amount) {
        requireOpen();
        require(amount > 0 && amount <= MAX_AMOUNT, Rejection.Reason.INVALID, "invalid amount");
    }

    private void requireFunds(long amount) {
        require(balance - amount >= -overdraftLimit, Rejection.Reason.NOT_ALLOWED, "insufficient funds");
    }

    private static void require(boolean condition, Rejection.Reason reason, String message) {
        if (!condition) {
            throw new Rejection(reason, message);
        }
    }
}
