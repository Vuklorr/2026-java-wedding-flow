package io.github.vuklorr.notificationservice;

import io.github.vuklorr.notificationservice.dto.NotificationResponse;
import io.github.vuklorr.notificationservice.entity.NotificationType;
import io.github.vuklorr.notificationservice.event.TaskCreatedEvent;
import io.github.vuklorr.notificationservice.event.TaskCreatedPayload;
import io.github.vuklorr.notificationservice.exception.InvalidEventException;
import io.github.vuklorr.notificationservice.exception.NotificationNotFoundException;
import io.github.vuklorr.notificationservice.model.Notification;
import io.github.vuklorr.notificationservice.repository.NotificationRepository;
import io.github.vuklorr.notificationservice.service.impl.NotificationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NotificationServiceTest {
    private static final Instant TIME = Instant.parse("2026-11-30T12:00:00Z");
    private static final UUID EVENT_ID = UUID.fromString("d11f76a9-4923-418c-9011-8906ceab04c2");
    private NotificationRepository repository;
    private NotificationServiceImpl service;

    @BeforeEach
    void setUp() {
        repository = mock(NotificationRepository.class);
        service = new NotificationServiceImpl(repository);
    }

    @Test
    void validEventShouldCreateNotification() {
        service.createFromTaskCreated(event());
        ArgumentCaptor<Notification> captor = ArgumentCaptor.forClass(Notification.class);
        var order = inOrder(repository);
        order.verify(repository).existsByEventId(EVENT_ID);
        order.verify(repository).save(captor.capture());
        Notification saved = captor.getValue();
        assertAll(
                () -> assertEquals(EVENT_ID, saved.getEventId()),
                () -> assertEquals(5, saved.getWeddingId()),
                () -> assertEquals(NotificationType.TASK_CREATED, saved.getType()),
                () -> assertEquals("Создана новая задача", saved.getTitle()),
                () -> assertEquals("Book a venue", saved.getMessage()),
                () -> assertNull(saved.getReadAt())
        );
    }

    @Test
    void duplicateEventShouldNotCreateNotification() {
        when(repository.existsByEventId(EVENT_ID)).thenReturn(true);
        service.createFromTaskCreated(event());
        verify(repository).existsByEventId(EVENT_ID);
        verifyNoMoreInteractions(repository);
    }

    @ParameterizedTest
    @MethodSource("invalidEvents")
    void invalidEventShouldThrowException(TaskCreatedEvent invalid) {
        assertThrows(InvalidEventException.class, () -> service.createFromTaskCreated(invalid));
        verifyNoInteractions(repository);
    }

    static Stream<TaskCreatedEvent> invalidEvents() {
        TaskCreatedPayload payload = new TaskCreatedPayload(42, "Book a venue");
        return Stream.of(
                new TaskCreatedEvent(null, "TASK_CREATED", 1, TIME, 5, payload),
                new TaskCreatedEvent(EVENT_ID, null, 1, TIME, 5, payload),
                new TaskCreatedEvent(EVENT_ID, "PAYMENT_ADDED", 1, TIME, 5, payload),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 2, TIME, 5, payload),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, null, 5, payload),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 0, payload),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, -1, payload),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, null),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(null, "Task")),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(0, "Task")),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(-1, "Task")),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(42, null)),
                new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(42, "   "))
        );
    }

    @Test
    void nullEventShouldThrowException() {
        assertThrows(InvalidEventException.class, () -> service.createFromTaskCreated(null));
        verifyNoInteractions(repository);
    }

    @Test
    void readNotificationsShouldReturnDtoList() {
        when(repository.findByWeddingIdOrderByCreatedAtDesc(5)).thenReturn(List.of(notification(2L), notification(1L)));
        var result = service.readAllNotificationsByWeddingId(5);
        assertEquals(List.of(2L, 1L), result.stream().map(NotificationResponse::id).toList());
        assertTrue(result.stream().allMatch(n -> n.weddingId() == 5));
        verify(repository).findByWeddingIdOrderByCreatedAtDesc(5);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void missingWeddingNotificationsShouldReturnEmptyList() {
        when(repository.findByWeddingIdOrderByCreatedAtDesc(99)).thenReturn(List.of());
        assertTrue(service.readAllNotificationsByWeddingId(99).isEmpty());
    }

    @Test
    void readExistingNotificationShouldReturnDto() {
        when(repository.findById(1L)).thenReturn(Optional.of(notification(1L)));
        var result = service.readNotificationById(1L);
        assertEquals(new NotificationResponse(1L, EVENT_ID, 5, NotificationType.TASK_CREATED,
                "Создана новая задача", "Book a venue", TIME, null, false), result);
    }

    @Test
    void missingNotificationShouldThrowException() {
        when(repository.findById(999L)).thenReturn(Optional.empty());
        assertThrows(NotificationNotFoundException.class, () -> service.readNotificationById(999L));
    }

    @Test
    void markAsReadShouldSetReadAt() {
        Notification notification = notification(1L);
        when(repository.findById(1L)).thenReturn(Optional.of(notification));
        Instant before = Instant.now();
        var result = service.markAsRead(1L);
        Instant after = Instant.now();
        assertNotNull(result.readAt());
        assertTrue(result.isRead());
        assertEquals(notification.getReadAt(), result.readAt());
        assertFalse(result.readAt().isBefore(before));
        assertFalse(result.readAt().isAfter(after));
    }

    @Test
    void alreadyReadNotificationShouldPreserveReadAt() {
        Notification notification = notification(1L);
        notification.setReadAt(TIME.plusSeconds(60));
        when(repository.findById(1L)).thenReturn(Optional.of(notification));
        var result = service.markAsRead(1L);
        assertEquals(TIME.plusSeconds(60), result.readAt());
        assertTrue(result.isRead());
    }

    @Test
    void markMissingNotificationShouldThrowException() {
        when(repository.findById(999L)).thenReturn(Optional.empty());
        assertThrows(NotificationNotFoundException.class, () -> service.markAsRead(999L));
        verify(repository, never()).save(any());
    }

    @Test
    void deleteExistingNotificationShouldCallRepository() {
        Notification notification = notification(1L);
        when(repository.findById(1L)).thenReturn(Optional.of(notification));
        service.deleteNotification(1L);
        verify(repository).delete(notification);
    }

    @Test
    void deleteMissingNotificationShouldThrowException() {
        when(repository.findById(999L)).thenReturn(Optional.empty());
        assertThrows(NotificationNotFoundException.class, () -> service.deleteNotification(999L));
        verify(repository, never()).delete(any());
    }

    private static TaskCreatedEvent event() {
        return new TaskCreatedEvent(EVENT_ID, "TASK_CREATED", 1, TIME, 5, new TaskCreatedPayload(42, "Book a venue"));
    }

    private static Notification notification(long id) {
        return new Notification(id, EVENT_ID, 5, NotificationType.TASK_CREATED,
                "Создана новая задача", "Book a venue", TIME, null);
    }
}
