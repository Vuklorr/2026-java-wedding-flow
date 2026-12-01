package io.github.vuklorr.notificationservice;

import io.github.vuklorr.notificationservice.controller.NotificationController;
import io.github.vuklorr.notificationservice.dto.NotificationResponse;
import io.github.vuklorr.notificationservice.entity.NotificationType;
import io.github.vuklorr.notificationservice.exception.NotificationNotFoundException;
import io.github.vuklorr.notificationservice.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(NotificationController.class)
class NotificationControllerTest {
    private static final UUID EVENT_ID = UUID.fromString("d11f76a9-4923-418c-9011-8906ceab04c2");
    private static final Instant TIME = Instant.parse("2026-11-30T12:00:00Z");

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private NotificationService service;

    @Test
    void listShouldReturnNotifications() throws Exception {
        when(service.readAllNotificationsByWeddingId(5)).thenReturn(List.of(response(false)));
        mockMvc.perform(get("/weddings/{weddingId}/notifications", 5))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].weddingId").value(5))
                .andExpect(jsonPath("$[0].type").value("TASK_CREATED"))
                .andExpect(jsonPath("$[0].isRead").value(false));
        verify(service).readAllNotificationsByWeddingId(5);
    }

    @Test
    void emptyListShouldReturn200() throws Exception {
        when(service.readAllNotificationsByWeddingId(99)).thenReturn(List.of());
        mockMvc.perform(get("/weddings/{weddingId}/notifications", 99))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        verify(service).readAllNotificationsByWeddingId(99);
    }

    @Test
    void readShouldReturnNotification() throws Exception {
        when(service.readNotificationById(1L)).thenReturn(response(false));
        mockMvc.perform(get("/notifications/{id}", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(1))
                .andExpect(jsonPath("$.eventId").value(EVENT_ID.toString()))
                .andExpect(jsonPath("$.message").value("Book a venue"))
                .andExpect(jsonPath("$.isRead").value(false));
        verify(service).readNotificationById(1L);
    }

    @Test
    void readMissingShouldReturn404() throws Exception {
        when(service.readNotificationById(999L)).thenThrow(new NotificationNotFoundException(999L));
        mockMvc.perform(get("/notifications/{id}", 999))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("Notification id: 999 not found"));
    }

    @Test
    void patchShouldReturnReadNotification() throws Exception {
        when(service.markAsRead(1L)).thenReturn(response(true));
        mockMvc.perform(patch("/notifications/{id}/read", 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isRead").value(true))
                .andExpect(jsonPath("$.readAt").isNotEmpty());
        verify(service).markAsRead(1L);
    }

    @Test
    void patchMissingShouldReturn404() throws Exception {
        when(service.markAsRead(999L)).thenThrow(new NotificationNotFoundException(999L));
        mockMvc.perform(patch("/notifications/{id}/read", 999))
                .andExpect(status().isNotFound());
    }

    @Test
    void deleteShouldReturn204() throws Exception {
        mockMvc.perform(delete("/notifications/{id}", 1))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
        verify(service).deleteNotification(1L);
    }

    @Test
    void deleteMissingShouldReturn404() throws Exception {
        doThrow(new NotificationNotFoundException(999L)).when(service).deleteNotification(999L);
        mockMvc.perform(delete("/notifications/{id}", 999))
                .andExpect(status().isNotFound());
    }

    @Test
    void invalidPathIdShouldReturn400() throws Exception {
        mockMvc.perform(get("/notifications/not-a-number")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    private static NotificationResponse response(boolean read) {
        return new NotificationResponse(1L, EVENT_ID, 5, NotificationType.TASK_CREATED,
                "Создана новая задача", "Book a venue", TIME, read ? TIME.plusSeconds(60) : null, read);
    }
}
