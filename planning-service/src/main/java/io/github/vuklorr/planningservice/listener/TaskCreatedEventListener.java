package io.github.vuklorr.planningservice.listener;

import io.github.vuklorr.planningservice.event.TaskCreatedEvent;
import io.github.vuklorr.planningservice.producer.PlanningEventProducer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class TaskCreatedEventListener {
    private final PlanningEventProducer planningEventProducer;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleTaskCreated(TaskCreatedEvent event) {
        planningEventProducer.publishTaskCreated(event);
    }
}
