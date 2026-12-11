package io.github.vuklorr.notificationservice;

import io.github.vuklorr.notificationservice.entity.NotificationType;
import io.github.vuklorr.notificationservice.model.Notification;
import io.github.vuklorr.notificationservice.repository.NotificationRepository;
import io.github.vuklorr.notificationservice.service.NotificationService;
import io.github.vuklorr.notificationservice.service.impl.NotificationServiceImpl;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@Testcontainers
@Import(NotificationServiceImpl.class)
class NotificationRepositoryTest {
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("test_notification_db").withUsername("test").withPassword("test");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private NotificationRepository repository;
    @Autowired private NotificationService service;
    @Autowired private EntityManager entityManager;

    @Test
    void saveShouldPersistFieldsAndGenerateTimestamp() {
        UUID eventId = UUID.randomUUID();
        Notification saved = repository.saveAndFlush(notification(eventId, 5));
        assertNotNull(saved.getId());
        entityManager.clear();
        Notification loaded = repository.findById(saved.getId()).orElseThrow();
        assertEquals(eventId, loaded.getEventId());
        assertEquals(5, loaded.getWeddingId());
        assertEquals(NotificationType.TASK_CREATED, loaded.getType());
        assertEquals("Task created", loaded.getTitle());
        assertEquals("Book a venue", loaded.getMessage());
        assertNotNull(loaded.getCreatedAt());
        assertNull(loaded.getReadAt());
        assertTrue(repository.existsByEventId(eventId));
        assertFalse(repository.existsByEventId(UUID.randomUUID()));
    }

    @Test
    void findShouldFilterWeddingAndSortByCreatedAtDescending() {
        Notification older = repository.saveAndFlush(notification(UUID.randomUUID(), 5));
        Notification newer = repository.saveAndFlush(notification(UUID.randomUUID(), 5));
        repository.saveAndFlush(notification(UUID.randomUUID(), 6));
        // PostgreSQL now() is constant within one transaction; set distinct timestamps explicitly.
        entityManager.createNativeQuery("UPDATE notification SET created_at = TIMESTAMPTZ '2026-11-01 10:00:00+00' WHERE id = :id")
                .setParameter("id", older.getId()).executeUpdate();
        entityManager.createNativeQuery("UPDATE notification SET created_at = TIMESTAMPTZ '2026-11-02 10:00:00+00' WHERE id = :id")
                .setParameter("id", newer.getId()).executeUpdate();
        entityManager.clear();
        var result = repository.findByWeddingIdOrderByCreatedAtDesc(5);
        assertEquals(List.of(newer.getId(), older.getId()), result.stream().map(Notification::getId).toList());
    }

    @Test
    void duplicateEventIdShouldViolateUniqueConstraint() {
        UUID eventId = UUID.randomUUID();
        repository.saveAndFlush(notification(eventId, 5));
        assertThrows(DataIntegrityViolationException.class,
                () -> repository.saveAndFlush(notification(eventId, 6)));
    }

    @Test
    void markAsReadShouldPersistThroughDirtyChecking() {
        long id = repository.saveAndFlush(notification(UUID.randomUUID(), 5)).getId();
        entityManager.clear();
        service.markAsRead(id);
        repository.flush();
        entityManager.clear();
        var first = repository.findById(id).orElseThrow().getReadAt();
        assertNotNull(first);
        service.markAsRead(id);
        repository.flush();
        entityManager.clear();
        assertEquals(first, repository.findById(id).orElseThrow().getReadAt());
    }

    @Test
    void deleteShouldRemoveNotification() {
        long id = repository.saveAndFlush(notification(UUID.randomUUID(), 5)).getId();
        entityManager.clear();
        service.deleteNotification(id);
        repository.flush();
        entityManager.clear();
        assertTrue(repository.findById(id).isEmpty());
    }

    private static Notification notification(UUID eventId, int weddingId) {
        Notification notification = new Notification();
        notification.setEventId(eventId);
        notification.setWeddingId(weddingId);
        notification.setType(NotificationType.TASK_CREATED);
        notification.setTitle("Task created");
        notification.setMessage("Book a venue");
        return notification;
    }
}
