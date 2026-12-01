package io.github.vuklorr.notificationservice;

import io.github.vuklorr.notificationservice.entity.NotificationType;
import io.github.vuklorr.notificationservice.repository.NotificationRepository;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
class NotificationKafkaIntegrationTest {
    private static final String TOPIC = "planning.events";
    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("test_notification_kafka_db").withUsername("test").withPassword("test");
    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.kafka.consumer.group-id", () -> "notification-integration-test");
    }

    @Autowired private NotificationRepository repository;

    @Test
    void kafkaEventShouldCreateExactlyOneNotificationWhenDeliveredTwice() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID markerId = UUID.randomUUID();
        int weddingId = 501;
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all"))) {
            send(producer, eventId, weddingId, 42, "Book a venue");
            await(() -> repository.existsByEventId(eventId));
            send(producer, eventId, weddingId, 42, "Book a venue");
            // All records use partition 0. Processing the following marker establishes
            // that the listener has moved past the duplicate before counting rows.
            send(producer, markerId, weddingId, 43, "Marker");
            await(() -> repository.existsByEventId(markerId));
        }
        var notifications = repository.findByWeddingIdOrderByCreatedAtDesc(weddingId);
        assertEquals(2, notifications.size());
        var matching = notifications.stream().filter(n -> eventId.equals(n.getEventId())).toList();
        assertEquals(1, matching.size());
        var notification = matching.getFirst();
        assertEquals(NotificationType.TASK_CREATED, notification.getType());
        assertEquals("Создана новая задача", notification.getTitle());
        assertEquals("Book a venue", notification.getMessage());
        assertNotNull(notification.getCreatedAt());
        assertNull(notification.getReadAt());
    }

    private static void send(KafkaProducer<String, String> producer, UUID id, int weddingId,
                             int taskId, String taskName) throws Exception {
        String json = """
                {"eventId":"%s","eventType":"TASK_CREATED","eventVersion":1,
                 "occurredAt":"2026-11-30T12:00:00Z","weddingId":%d,
                 "payload":{"taskId":%d,"taskName":"%s"}}
                """.formatted(id, weddingId, taskId, taskName);
        producer.send(new ProducerRecord<>(TOPIC, 0, String.valueOf(weddingId), json))
                .get(30, TimeUnit.SECONDS);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                fail("Kafka event was not persisted within 30 seconds");
            }
            Thread.sleep(100);
        }
    }
}
