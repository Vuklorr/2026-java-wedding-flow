package io.github.vuklorr.notificationservice.event;

public record TaskCreatedPayload(
        Integer taskId,
        String taskName
) {
}
