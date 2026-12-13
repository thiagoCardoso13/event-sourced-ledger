package com.thiago.ledger.eventstore;

import com.thiago.ledger.domain.AccountEvent;
import java.time.Instant;
import java.util.UUID;

public record StoredEvent(long position, UUID streamId, int version, String type, Instant occurredAt,
                          AccountEvent event) {}
