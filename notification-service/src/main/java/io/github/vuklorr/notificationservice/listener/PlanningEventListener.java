package io.github.vuklorr.notificationservice.listener;

import io.github.vuklorr.notificationservice.event.TaskCreatedEvent;
import io.github.vuklorr.notificationservice.service.NotificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class PlanningEventListener {

    private final NotificationService notificationService;

    public PlanningEventListener(
            NotificationService notificationService
    ) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = "planning.events")
    public void handleTaskCreated(TaskCreatedEvent event) {
        log.info("Received event: {}", event.eventId());

        notificationService.createFromTaskCreated(event);
    }
}