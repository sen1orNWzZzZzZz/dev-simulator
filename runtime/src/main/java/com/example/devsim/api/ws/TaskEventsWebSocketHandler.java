package com.example.devsim.api.ws;

import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.events.EventPublisher.TaskEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * /ws/task-events/{instanceId} — server push of step-status / check-result /
 * sandbox-status / lease-warning events (docs §12.3). Fed by the in-process event bus.
 * Read-only channel: owner, instructors and platform admins may subscribe.
 */
@Component
@Profile("!cli")
public class TaskEventsWebSocketHandler extends AbstractWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(TaskEventsWebSocketHandler.class);

    private final Map<UUID, Set<WebSocketSession>> sessionsByInstance = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;
    private final TaskInstanceRepository instances;

    public TaskEventsWebSocketHandler(ObjectMapper objectMapper, TaskInstanceRepository instances) {
        this.objectMapper = objectMapper;
        this.instances = instances;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        UUID instanceId = instanceId(session);
        var instance = instances.findById(instanceId);
        if (instance.isEmpty() || !AuthHandshakeInterceptor.canAccess(session.getAttributes(), instance.get())) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("no access to this instance"));
            return;
        }
        sessionsByInstance.computeIfAbsent(instanceId, k -> new CopyOnWriteArraySet<>()).add(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session,
                                      org.springframework.web.socket.CloseStatus status) {
        Set<WebSocketSession> sessions = sessionsByInstance.get(instanceId(session));
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                sessionsByInstance.remove(instanceId(session));
            }
        }
    }

    @EventListener
    public void onTaskEvent(TaskEvent event) {
        Set<WebSocketSession> sessions = sessionsByInstance.get(event.taskInstanceId());
        if (sessions == null || sessions.isEmpty()) {
            return;
        }
        final String json;
        try {
            json = objectMapper.writeValueAsString(Map.of(
                    "type", event.eventType(), "payload", event.payload()));
        } catch (Exception e) {
            log.warn("Event serialization failed: {}", e.getMessage());
            return;
        }
        for (WebSocketSession session : sessions) {
            try {
                synchronized (session) {
                    if (session.isOpen()) {
                        session.sendMessage(new TextMessage(json));
                    }
                }
            } catch (IOException e) {
                log.debug("WS push failed: {}", e.getMessage());
            }
        }
    }

    private static UUID instanceId(WebSocketSession session) {
        String path = session.getUri() == null ? "" : session.getUri().getPath();
        return UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
    }
}
