package com.thiago.ledger.domain;

/** A command that breaks a business rule. Nothing is written. */
public class Rejection extends RuntimeException {

    public enum Reason { INVALID, NOT_FOUND, ALREADY_EXISTS, NOT_ALLOWED, KEY_REUSED }

    private final Reason reason;

    public Rejection(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
