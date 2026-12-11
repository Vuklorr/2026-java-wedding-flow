package io.github.vuklorr.planningservice;

import io.github.vuklorr.planningservice.client.WeddingClient;
import io.github.vuklorr.planningservice.dto.CreateWeddingTaskRequest;
import io.github.vuklorr.planningservice.dto.WeddingTaskResponse;
import io.github.vuklorr.planningservice.event.TaskCreatedEvent;
import io.github.vuklorr.planningservice.listener.TaskCreatedEventListener;
import io.github.vuklorr.planningservice.producer.PlanningEventProducer;
import io.github.vuklorr.planningservice.repository.WeddingTaskRepository;
import io.github.vuklorr.planningservice.service.WeddingTaskService;
import io.github.vuklorr.planningservice.service.impl.WeddingTaskServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest
@Testcontainers
@Import({WeddingTaskServiceImpl.class, TaskCreatedEventListener.class})
// Do not let a test-managed transaction hide a missing @Transactional on the service.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class WeddingTaskEventTransactionTest {

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("test_planning_events_db")
            .withUsername("test")
            .withPassword("test");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired
    private WeddingTaskService service;

    @Autowired
    private WeddingTaskRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private WeddingClient weddingClient;

    @MockitoBean
    private PlanningEventProducer producer;

    @Test
    void standaloneCreateShouldCommitAndInvokeProducer() {
        WeddingTaskResponse response = service.createWeddingTask(request("Standalone commit"), 501);

        assertTrue(repository.findById(response.id()).isPresent());
        ArgumentCaptor<TaskCreatedEvent> captor = ArgumentCaptor.forClass(TaskCreatedEvent.class);
        verify(producer).publishTaskCreated(captor.capture());
        assertEquals(response.id(), captor.getValue().payload().taskId());
        assertEquals(response.name(), captor.getValue().payload().taskName());
        verifyNoMoreInteractions(producer);
    }

    @Test
    void eventShouldReachProducerOnlyAfterCommit() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        WeddingTaskResponse response = template.execute(status -> {
            WeddingTaskResponse created = service.createWeddingTask(request("Outer commit"), 502);
            verifyNoInteractions(producer);
            return created;
        });

        assertNotNull(response);
        assertTrue(repository.findById(response.id()).isPresent());
        ArgumentCaptor<TaskCreatedEvent> captor = ArgumentCaptor.forClass(TaskCreatedEvent.class);
        verify(producer).publishTaskCreated(captor.capture());
        assertEquals(response.id(), captor.getValue().payload().taskId());
        verifyNoMoreInteractions(producer);
    }

    @Test
    void rollbackShouldNotPersistTaskOrInvokeProducer() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        WeddingTaskResponse response = template.execute(status -> {
            WeddingTaskResponse created = service.createWeddingTask(request("Rollback"), 503);
            verifyNoInteractions(producer);
            status.setRollbackOnly();
            return created;
        });

        assertNotNull(response);
        assertTrue(repository.findById(response.id()).isEmpty());
        verifyNoInteractions(producer);
    }

    private static CreateWeddingTaskRequest request(String name) {
        return new CreateWeddingTaskRequest(name, null, null, null);
    }
}
