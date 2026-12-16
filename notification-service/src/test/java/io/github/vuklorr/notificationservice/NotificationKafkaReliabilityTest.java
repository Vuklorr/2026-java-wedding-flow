package io.github.vuklorr.notificationservice;

import io.github.vuklorr.notificationservice.event.TaskCreatedEvent;
import io.github.vuklorr.notificationservice.event.TaskCreatedPayload;
import io.github.vuklorr.notificationservice.exception.InvalidEventException;
import io.github.vuklorr.notificationservice.repository.NotificationRepository;
import io.github.vuklorr.notificationservice.service.impl.NotificationServiceImpl;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Testcontainers
@Import(NotificationKafkaReliabilityTest.Topics.class)
class NotificationKafkaReliabilityTest {
    private static final String TOPIC = "planning.events";
    private static final String DLT = TOPIC + ".DLT";
    private static final int PARTITION = 1;
    private static final int WEDDING_ID = 601;
    private static final Instant TIME = Instant.parse("2026-12-12T10:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("test_notification_reliability_db")
            .withUsername("test").withPassword("test");

    @Container
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.kafka.consumer.group-id", () -> "notification-reliability-test");
    }

    // Create the source topic explicitly; the real KafkaConsumerConfig creates the DLT.
    @TestConfiguration(proxyBeanMethods = false)
    static class Topics {
        @Bean
        NewTopic reliabilityPlanningEvents() {
            return TopicBuilder.name(TOPIC).partitions(3).replicas(1).build();
        }
    }

    @Autowired private NotificationRepository repository;
    @MockitoSpyBean private NotificationServiceImpl service;
    private NotificationServiceImpl spy;

    @BeforeEach
    void unwrapSpy() {
        // Stub/verify the underlying Mockito spy, not the Spring transaction proxy.
        spy = AopTestUtils.getUltimateTargetObject(service);
    }

    @Test
    void invalidEventShouldGoDirectlyToDltWithoutRetry() throws Exception {
        TaskCreatedEvent invalid = event(2, "Invalid version");
        try (var producer = producer(); var consumer = dltConsumer()) {
            RecordMetadata original = send(producer, invalid);
            TaskCreatedEvent marker = marker(producer);
            await(() -> repository.existsByEventId(marker.eventId()));
            ConsumerRecord<String, String> dead = awaitDlt(consumer, invalid.eventId());
            assertDlt(dead, original, invalid, InvalidEventException.class);
            verify(spy, times(1)).createFromTaskCreated(invalid);
            assertFalse(repository.existsByEventId(invalid.eventId()));
        }
    }

    @Test
    void temporaryFailureShouldRetryTwiceThenPersistWithoutDlt() throws Exception {
        TaskCreatedEvent event = event(1, "Temporary failure");
        // Fail only this event's first two calls. The third uses real service and PostgreSQL.
        doThrow(new TransientDataAccessResourceException("Simulated temporary failure 1"))
                .doThrow(new TransientDataAccessResourceException("Simulated temporary failure 2"))
                .doCallRealMethod().when(spy).createFromTaskCreated(event);

        try (var producer = producer(); var consumer = dltConsumer()) {
            send(producer, event);
            TaskCreatedEvent marker = marker(producer);
            await(() -> repository.existsByEventId(marker.eventId()));
            verify(spy, times(3)).createFromTaskCreated(event);
            var matching = repository.findByWeddingIdOrderByCreatedAtDesc(WEDDING_ID).stream()
                    .filter(n -> event.eventId().equals(n.getEventId())).toList();
            assertEquals(1, matching.size());
            assertEquals(event.payload().taskName(), matching.getFirst().getMessage());
            assertNull(findDlt(consumer, event.eventId(), Duration.ofSeconds(2)),
                    "A successfully retried event must not be sent to DLT");
        }
    }

    @Test
    void persistentFailureShouldRetryTwiceThenGoToDlt() throws Exception {
        TaskCreatedEvent event = event(1, "Persistent failure");
        doThrow(new TransientDataAccessResourceException("Simulated persistent failure"))
                .when(spy).createFromTaskCreated(event);

        try (var producer = producer(); var consumer = dltConsumer()) {
            RecordMetadata original = send(producer, event);
            TaskCreatedEvent marker = marker(producer);
            await(() -> repository.existsByEventId(marker.eventId()));
            ConsumerRecord<String, String> dead = awaitDlt(consumer, event.eventId());
            assertDlt(dead, original, event, TransientDataAccessResourceException.class);
            verify(spy, times(3)).createFromTaskCreated(event);
            assertFalse(repository.existsByEventId(event.eventId()));
        }
    }

    private static TaskCreatedEvent event(int version, String name) {
        return new TaskCreatedEvent(UUID.randomUUID(), "TASK_CREATED", version, TIME,
                WEDDING_ID, new TaskCreatedPayload(42, name));
    }

    private static KafkaProducer<String, String> producer() {
        return new KafkaProducer<>(Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.ACKS_CONFIG, "all"));
    }

    private static KafkaConsumer<String, String> dltConsumer() {
        var consumer = new KafkaConsumer<String, String>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "dlt-test-" + UUID.randomUUID(),
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"));
        var partition = new TopicPartition(DLT, PARTITION);
        consumer.assign(List.of(partition));
        consumer.seekToBeginning(List.of(partition));
        return consumer;
    }

    private static RecordMetadata send(KafkaProducer<String, String> producer,
                                       TaskCreatedEvent event) throws Exception {
        String json = """
                {"eventId":"%s","eventType":"%s","eventVersion":%d,
                 "occurredAt":"%s","weddingId":%d,
                 "payload":{"taskId":%d,"taskName":"%s"}}
                """.formatted(event.eventId(), event.eventType(), event.eventVersion(),
                event.occurredAt(), event.weddingId(), event.payload().taskId(), event.payload().taskName());
        return producer.send(new ProducerRecord<>(TOPIC, PARTITION,
                String.valueOf(event.weddingId()), json)).get(30, TimeUnit.SECONDS);
    }

    private static TaskCreatedEvent marker(KafkaProducer<String, String> producer) throws Exception {
        // Same partition: processing the marker proves that the previous record was handled.
        TaskCreatedEvent marker = event(1, "Marker");
        send(producer, marker);
        return marker;
    }

    private static ConsumerRecord<String, String> findDlt(KafkaConsumer<String, String> consumer,
                                                         UUID eventId, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            for (var record : consumer.poll(Duration.ofMillis(200))) {
                if (record.value() != null && record.value().contains(eventId.toString())) {
                    return record;
                }
            }
        } while (System.nanoTime() < deadline);
        return null;
    }

    private static ConsumerRecord<String, String> awaitDlt(KafkaConsumer<String, String> consumer, UUID id) {
        var record = findDlt(consumer, id, Duration.ofSeconds(30));
        assertNotNull(record, "Expected DLT record for event " + id);
        return record;
    }

    private static void assertDlt(ConsumerRecord<String, String> dead, RecordMetadata original,
                                  TaskCreatedEvent event, Class<? extends Throwable> expectedCause) {
        assertEquals(DLT, dead.topic());
        assertEquals(original.partition(), dead.partition());
        assertEquals(String.valueOf(event.weddingId()), dead.key());
        assertTrue(dead.value().contains(event.eventId().toString()));
        assertEquals(TOPIC, textHeader(dead, KafkaHeaders.DLT_ORIGINAL_TOPIC));
        assertEquals(original.partition(), ByteBuffer.wrap(header(dead, KafkaHeaders.DLT_ORIGINAL_PARTITION)).getInt());
        assertEquals(original.offset(), ByteBuffer.wrap(header(dead, KafkaHeaders.DLT_ORIGINAL_OFFSET)).getLong());
        String exception = textHeader(dead, KafkaHeaders.DLT_EXCEPTION_FQCN);
        String stack = textHeader(dead, KafkaHeaders.DLT_EXCEPTION_STACKTRACE);
        assertTrue(expectedCause.getName().equals(exception) || stack.contains(expectedCause.getName()),
                "DLT headers must contain the original exception type");
    }

    private static byte[] header(ConsumerRecord<String, String> record, String name) {
        var header = record.headers().lastHeader(name);
        assertNotNull(header, "Missing DLT header: " + name);
        return header.value();
    }

    private static String textHeader(ConsumerRecord<String, String> record, String name) {
        return new String(header(record, name), StandardCharsets.UTF_8);
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) {
                fail("Kafka event was not persisted within 60 seconds");
            }
            Thread.sleep(100);
        }
    }
}
