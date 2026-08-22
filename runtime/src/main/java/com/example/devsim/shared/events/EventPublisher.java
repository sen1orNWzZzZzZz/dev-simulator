package com.example.devsim.shared.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.devsim.shared.outbox.OutboxEventEntity;
import com.example.devsim.shared.outbox.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
        // WS 推送延迟到事务提交后：提交前推送会让客户端收到幻影事件（外层回滚时状态并未变更）
        TaskEvent event = new TaskEvent(eventType, aggregateId, payload);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    spring.publishEvent(event);
                }
            });
        } else {
            spring.publishEvent(event); // 无事务上下文（如异步 provisioner）直接推
        }
        log.debug("event {} on {} {}", eventType, aggregateType, aggregateId);
    }

    /** In-process event consumed by the WebSocket push layer. */
    public record TaskEvent(String eventType, UUID taskInstanceId, Map<String, Object> payload) {
    }
}
