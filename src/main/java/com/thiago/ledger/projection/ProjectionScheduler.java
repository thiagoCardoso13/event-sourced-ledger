package com.thiago.ledger.projection;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty("ledger.projector.enabled")
public class ProjectionScheduler {

    private final Projector projector;

    public ProjectionScheduler(Projector projector) {
        this.projector = projector;
    }

    @Scheduled(fixedDelayString = "${ledger.projector.delay-ms}")
    void catchUp() {
        while (projector.projectBatch() > 0) {
            // Drain the backlog before sleeping again.
        }
    }
}
