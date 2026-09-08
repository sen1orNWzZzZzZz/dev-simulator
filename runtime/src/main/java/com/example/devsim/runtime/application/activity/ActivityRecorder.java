package com.example.devsim.runtime.application.activity;

import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 操作事件统一入库口（ADR-002 D5）。所有来源的 payload 一律先过 {@link ActivityRedactor}。
 * <p>
 * 平台事件（CHECK_ENGINE/LIFECYCLE）在<b>调用方事务内</b>插入：与状态变更同 tx 提交/回滚，
 * 不产生幻影事件（崩溃语义与 outbox 一致）。shell 事件走 {@link #ingestShellBatch}，
 * 用原生 ON CONFLICT DO NOTHING 幂等去重——不能用 save+catch DIVE（异常会毒化批量事务）。
 */
@Component
@Profile("!cli")
public class ActivityRecorder {

    private static final Logger log = LoggerFactory.getLogger(ActivityRecorder.class);

    // source
    public static final String SOURCE_CHECK_ENGINE = "CHECK_ENGINE";
    public static final String SOURCE_LIFECYCLE = "LIFECYCLE";
    public static final String SOURCE_UI = "UI";
    public static final String SOURCE_SHELL_HOOK = "SHELL_HOOK";
    // trust
    public static final String TRUST_PLATFORM = "PLATFORM";
    public static final String TRUST_USER_REPORTED = "USER_REPORTED";
    public static final String TRUST_UNTRUSTED = "UNTRUSTED";

    private static final int MAX_EVENT_FIELD = 64;

    private final TaskActivityEventRepository events;
    private final ActivityRedactor redactor;
    private final ObjectMapper mapper;

    public ActivityRecorder(TaskActivityEventRepository events, ActivityRedactor redactor, ObjectMapper mapper) {
        this.events = events;
        this.redactor = redactor;
        this.mapper = mapper;
    }

    /** 平台事件：eventId 平台生成（同 tx 单次写入，不会冲突）。tenantId 来自父实例行（ADR-003）。 */
    public void record(UUID tenantId, UUID instanceId, String userId, String stepKey, String eventType,
                       String source, String trust, Map<String, Object> payload) {
        events.save(new TaskActivityEventEntity(
                UUID.randomUUID(), tenantId, instanceId, userId, stepKey, eventType, source, trust,
                UUID.randomUUID().toString(), payloadJson(payload), Instant.now()));
    }

    /** UI 上报事件：eventId 客户端生成（双击/重试幂等，重复静默跳过）。 */
    public void recordUi(UUID tenantId, UUID instanceId, String userId, String stepKey,
                         String eventType, String eventId, Map<String, Object> payload) {
        if (eventId == null || eventId.length() > MAX_EVENT_FIELD) {
            eventId = UUID.randomUUID().toString();
        }
        events.insertIgnore(UUID.randomUUID(), tenantId, instanceId, userId, stepKey, eventType,
                SOURCE_UI, TRUST_USER_REPORTED, eventId, payloadJson(payload), Instant.now());
    }

    /**
     * shell hook JSONL 批量入库（每实例每轮一个事务）。坏行跳过计数；
     * 逐行 insertIgnore 保证采集器重读/容器内残留重放不产生重复行。
     */
    @Transactional
    public int ingestShellBatch(UUID tenantId, UUID instanceId, String userId, String jsonl) {
        int ingested = 0;
        for (String line : jsonl.split("\n")) {
            if (line.isBlank()) {
                continue;
            }
            try {
                ingested += ingestShellLine(tenantId, instanceId, userId, line);
            } catch (Exception e) {
                // UNTRUSTED 输入：单行畸形不影响整批
                log.debug("activity shell line skipped ({}): {}", instanceId, e.getMessage());
            }
        }
        return ingested;
    }

    private int ingestShellLine(UUID tenantId, UUID instanceId, String userId, String line)
            throws Exception {
        JsonNode node = mapper.readTree(line);
        String eventId = text(node, "eventId");
        String type = text(node, "type");
        long ts = node.path("ts").asLong(0);
        if (eventId == null || eventId.length() > MAX_EVENT_FIELD
                || type == null || type.length() > MAX_EVENT_FIELD || ts <= 0) {
            return 0;
        }
        Instant occurredAt = Instant.ofEpochMilli(ts);
        Map<String, Object> payload = new LinkedHashMap<>();
        switch (type) {
            case "terminal.command.started" -> {
                String command = decodeB64(text(node, "cmdB64"));
                String cwd = decodeB64(text(node, "cwdB64"));
                if (command == null) {
                    return 0;
                }
                ActivityRedactor.CommandView view = redactor.redactCommand(command);
                if (view.sensitive()) {
                    payload.put("sensitive", true);
                    payload.put("commandCategory", view.category());
                    payload.put("argCount", view.argCount());
                    payload.put("digest", view.digest());
                } else {
                    payload.put("command", view.command());
                }
                if (cwd != null) {
                    payload.put("cwd", cwd);
                }
            }
            case "terminal.command.completed" -> {
                payload.put("cmdId", text(node, "cmdId"));
                payload.put("exitCode", node.path("exitCode").asInt());
            }
            case "terminal.capture-suspended" -> {
                // hook 侧缓冲已满的标记事件，无额外 payload
            }
            default -> {
                return 0; // 未知类型不入库
            }
        }
        return events.insertIgnore(UUID.randomUUID(), tenantId, instanceId, userId, null, type,
                SOURCE_SHELL_HOOK, TRUST_UNTRUSTED, eventId,
                redactor.capPayloadJson(mapper.writeValueAsString(payload)), occurredAt);
    }

    private String payloadJson(Map<String, Object> payload) {
        try {
            return redactor.capPayloadJson(
                    mapper.writeValueAsString(redactor.sanitizePayload(payload)));
        } catch (Exception e) {
            return "{\"serializationError\":true}";
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() ? v.asText() : null;
    }

    private static String decodeB64(String b64) {
        if (b64 == null) {
            return null;
        }
        try {
            return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
