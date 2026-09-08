package com.example.devsim.runtime.application.activity;

import com.example.devsim.runtime.infrastructure.StepInstanceRepository;
import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 操作事件的 API 面（ADR-002 D5）：UI 上报（USER_REPORTED，类型白名单 + 属主校验）
 * 与时间线查询（owner 或观察角色；按单调 cursor 升序分页——即未来答疑工具
 * get_recent_operations 的后端）。
 */
@Service
@Profile("!cli")
public class TaskActivityService {

    /** 前端可上报的事件类型白名单；其余一律 400（hint.opened 预留给后续提示 UI）。 */
    private static final Set<String> UI_EVENT_TYPES = Set.of("step.selected", "hint.opened");
    private static final int MAX_LIMIT = 200;

    private final TaskInstanceRepository instances;
    private final StepInstanceRepository steps;
    private final TaskActivityEventRepository events;
    private final ActivityRecorder recorder;

    public TaskActivityService(TaskInstanceRepository instances, StepInstanceRepository steps,
                               TaskActivityEventRepository events, ActivityRecorder recorder) {
        this.instances = instances;
        this.steps = steps;
        this.events = events;
        this.recorder = recorder;
    }

    /** UI 上报：幂等（客户端 eventId），重复提交静默成功。 */
    @Transactional
    public void trackUiEvent(UUID instanceId, String userId, String eventType,
                             String stepKey, String eventId, Map<String, Object> payload) {
        if (!UI_EVENT_TYPES.contains(eventType)) {
            throw ApiException.badRequest("ACTIVITY_EVENT_NOT_ALLOWED",
                    "eventType must be one of " + UI_EVENT_TYPES);
        }
        TaskInstanceEntity instance = loadOwned(instanceId, userId);
        if (stepKey != null
                && steps.findByTaskInstanceIdAndStepKey(instanceId, stepKey).isEmpty()) {
            throw ApiException.badRequest("ACTIVITY_STEP_UNKNOWN",
                    "Step " + stepKey + " not in instance " + instanceId);
        }
        recorder.recordUi(instance.getTenantId(), instanceId, userId, stepKey, eventType, eventId,
                payload == null ? Map.of() : payload);
    }

    /** 时间线：owner 或观察角色（INSTRUCTOR/PLATFORM_ADMIN），afterCursor 增量读取。 */
    public List<ActivityEventView> timeline(UUID instanceId, String userId, String role,
                                            long afterCursor, Integer limit) {
        boolean observer = "INSTRUCTOR".equals(role) || "PLATFORM_ADMIN".equals(role);
        if (!observer) {
            loadOwned(instanceId, userId);
        } else {
            TaskInstanceEntity instance = instances.findById(instanceId)
                    .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND",
                            "Instance not found: " + instanceId));
            // ADR-003：观察角色同样不得跨租户（平台管理员豁免）
            com.example.devsim.runtime.application.TaskRuntimeService.assertTenantVisible(instance);
        }
        int capped = limit == null || limit <= 0 ? 50 : Math.min(limit, MAX_LIMIT);
        return events.findByTaskInstanceIdAndCursorGreaterThanOrderByCursorAsc(
                        instanceId, afterCursor, Limit.of(capped))
                .stream()
                .map(e -> new ActivityEventView(e.getCursor(), e.getEventType(), e.getSource(),
                        e.getTrust(), e.getStepKey(), e.getEventId(), e.getPayloadJson(), e.getOccurredAt()))
                .toList();
    }

    /** 与 TaskRuntimeService.loadOwned 同款：他人实例统一 404，不暴露存在性。 */
    private TaskInstanceEntity loadOwned(UUID instanceId, String userId) {
        TaskInstanceEntity instance = instances.findById(instanceId)
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId));
        if (userId != null && !instance.getUserId().equals(userId)) {
            throw ApiException.notFound("TASK_STATE_NOT_FOUND", "Instance not found: " + instanceId);
        }
        com.example.devsim.runtime.application.TaskRuntimeService.assertTenantVisible(instance);
        return instance;
    }

    /** eventId 透出供调用方做 started/completed 配对（completed payload 的 cmdId 引用它）。 */
    public record ActivityEventView(Long cursor, String eventType, String source, String trust,
                                    String stepKey, String eventId, String payloadJson, Instant occurredAt) {
    }
}
