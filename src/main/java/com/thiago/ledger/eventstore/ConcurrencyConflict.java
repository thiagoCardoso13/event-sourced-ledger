package com.thiago.ledger.eventstore;

/** Another command appended to the same stream first. Reload and decide again. */
public class ConcurrencyConflict extends RuntimeException {
    public ConcurrencyConflict(String message, Throwable cause) {
        super(message, cause);
    }
}
