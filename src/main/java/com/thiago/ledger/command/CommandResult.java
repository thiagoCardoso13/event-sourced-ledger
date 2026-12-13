package com.thiago.ledger.command;

/**
 * @param position global position of the last event written, so a client can wait for the read model
 * @param replayed true when the idempotency key had already been processed
 */
public record CommandResult(long position, boolean replayed) {}
