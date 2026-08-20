package com.example.devsim.shared.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.devsim.shared.outbox.OutboxEventEntity;
import com.example.devsim.shared.outbox.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;

/**
 * Transactional event publication: writes the outbox row in the caller's transaction
 * and publishes an in-process {@link TaskEvent} for WS push. M1 consumes in-process;
 * the outbox table is the future-proofing for an external publisher.
 */
@Component
@Profile("!cli") // CLI 模式无 JPA/DataSource，不装配
public class EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(EventPublisher.class);

    private final OutboxEventRepository outbox;
    private final ApplicationEventPublisher spring;
    private final ObjectMapper objectMapper;

    public EventPublisher(OutboxEventRepository outbox, ApplicationEventPublisher spring, ObjectMapper objectMapper) {
        this.outbox = outbox;
        this.spring = spring;
        this.objectMapper = objectMapper;
    }

    public void publish(String aggregateType, UUID aggregateId, String eventType, Map<String, Object> payload) {
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            json = "{\"serializationError\":true}";
        }
        OutboxEventEntity row = new OutboxEventEntity(UUID.randomUUID(), aggregateType, aggregateId, eventType, json);
        row.markPublished();
        outbox.save(row);
        spring.publishEvent(new TaskEvent(eventType, aggregateId, payload));
        log.debug("event {} on {} {}", eventType, aggregateType, aggregateId);
    }

    /** In-process event consumed by the WebSocket push layer. */
    public record TaskEvent(String eventType, UUID taskInstanceId, Map<String, Object> payload) {
    }
}
