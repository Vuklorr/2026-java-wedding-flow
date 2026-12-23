package io.github.vuklorr.notificationservice.service.impl;

import io.github.vuklorr.notificationservice.dto.NotificationResponse;
import io.github.vuklorr.notificationservice.entity.NotificationType;
import io.github.vuklorr.notificationservice.event.TaskCreatedEvent;
import io.github.vuklorr.notificationservice.exception.InvalidEventException;
import io.github.vuklorr.notificationservice.exception.NotificationNotFoundException;
import io.github.vuklorr.notificationservice.model.Notification;
import io.github.vuklorr.notificationservice.repository.NotificationRepository;
import io.github.vuklorr.notificationservice.service.NotificationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Slf4j
@Service
public class NotificationServiceImpl implements NotificationService {

    private final NotificationRepository notificationRepository;

    public NotificationServiceImpl(NotificationRepository notificationRepository) {
        this.notificationRepository = notificationRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<NotificationResponse> readAllNotificationsByWeddingId(int weddingId) {
        return notificationRepository
                .findByWeddingIdOrderByCreatedAtDesc(weddingId)
                .stream()
                .map(this::getNotificationResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public NotificationResponse readNotificationById(long id) {
        Notification notification = findNotificationOrThrow(id);
        return getNotificationResponse(notification);
    }

    @Override
    @Transactional
    public NotificationResponse markAsRead(long id) {
        Notification notification = findNotificationOrThrow(id);

        if (notification.getReadAt() == null) {
            notification.setReadAt(Instant.now());
        }
        return getNotificationResponse(notification);
    }

    @Override
    @Transactional
    public void deleteNotification(long id) {
        Notification notification = findNotificationOrThrow(id);
        notificationRepository.delete(notification);
    }

    @Override
    @Transactional
    public void createFromTaskCreated(TaskCreatedEvent event) {
        if (taskCreatedEventIsNotValid(event)) {
            throw new InvalidEventException("Invalid TASK_CREATED event");
        }


        if (notificationRepository.existsByEventId(event.eventId())) {
            log.info("Event already processed: {}", event.eventId());
            return;
        }

        Notification notification = new Notification();
        notification.setEventId(event.eventId());
        notification.setWeddingId(event.weddingId());
        notification.setType(NotificationType.TASK_CREATED);
        notification.setTitle("Создана новая задача");
        notification.setMessage(event.payload().taskName());

        notificationRepository.save(notification);
    }

    private NotificationResponse getNotificationResponse(Notification notification) {
        return new NotificationResponse(
                   notification.getId(),
                   notification.getEventId(),
                   notification.getWeddingId(),
                   notification.getType(),
                   notification.getTitle(),
                   notification.getMessage(),
                   notification.getCreatedAt(),
                   notification.getReadAt(),
            notification.getReadAt() != null
        );
    }

    private Notification findNotificationOrThrow(long id) {
        return notificationRepository.findById(id)
                .orElseThrow(() -> new NotificationNotFoundException(id));
    }

    private boolean taskCreatedEventIsNotValid(TaskCreatedEvent event) {
        return event == null
                || event.eventId() == null
                || !"TASK_CREATED".equals(event.eventType())
                || event.eventVersion() != 1
                || event.occurredAt() == null
                || event.weddingId() <= 0
                || event.payload() == null
                || event.payload().taskId() == null
                || event.payload().taskId() <= 0
                || event.payload().taskName() == null
                || event.payload().taskName().isBlank();
    }
}
