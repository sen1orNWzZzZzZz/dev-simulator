package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaToolAuditEntity;
import com.example.devsim.runtime.infrastructure.QaToolAuditRepository;
import com.example.devsim.runtime.infrastructure.StepInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.TaskCatalogService;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Context Gateway（ADR-002 P3）：实例身份只从 token scope、limit 封顶、
 * ALLOW/DENY 均落审计、audit 与 tool-summary 事件同刻。
 */
class QaContextGatewayTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskInstanceRepository instances;
    private QaContextReadService readService;
    private QaToolAuditRepository audit;
    private QaTurnEventRegistry events;
    private QaContextGatewayService gateway;

    private UUID instanceId;
    private QaScopedTokenService.QaScope scope;

    @BeforeEach
    void setUp() {
        instances = mock(TaskInstanceRepository.class);
        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        TaskCatalogService catalog = mock(TaskCatalogService.class);
        readService = mock(QaContextReadService.class);
        audit = mock(QaToolAuditRepository.class);
        events = new QaTurnEventRegistry(new ObjectMapper());

        instanceId = UUID.randomUUID();
        scope = new QaScopedTokenService.QaScope(UUID.randomUUID(), UUID.randomUUID(), instanceId, TENANT);
        TaskInstanceEntity instance = new TaskInstanceEntity(
                instanceId, TENANT, "student-1", UUID.randomUUID(), "RUNNING", null);
        when(instances.findById(instanceId)).thenReturn(Optional.of(instance));
        when(readService.stepsOf(instanceId)).thenReturn(
                List.of(new StepInstanceEntity(UUID.randomUUID(), TENANT, instanceId, "s1", "IN_PROGRESS")));
        when(audit.save(any())).thenAnswer(inv -> inv.getArgument(0));

        gateway = new QaContextGatewayService(instances, releases, catalog, readService,
                audit, events, new ObjectMapper());
    }

    @Test
    void recentOperationsAllowAuditAndEvent() {
        when(readService.activityWindow(eq(instanceId), anyLong())).thenReturn(
                new QaContextReadService.ActivityWindow(
                        Map.of("events", List.of(), "fromCursor", 0, "toCursor", 0, "truncated", false),
                        0, 0, false, 0));
        events.createTurn(scope.turnId());

        Map<String, Object> result = gateway.callTool(scope,
                QaContextGatewayService.TOOL_RECENT_OPERATIONS, Map.of("afterCursor", 0, "limit", 10));

        assertThat(result).containsKey("events");
        ArgumentCaptor<QaToolAuditEntity> captor = ArgumentCaptor.forClass(QaToolAuditEntity.class);
        verify(audit).save(captor.capture());
        QaToolAuditEntity row = captor.getValue();
        assertThat(row.getQaTurnId()).isEqualTo(scope.turnId());
        assertThat(row.getTool()).isEqualTo("get_recent_operations");
        assertThat(row.getDecision()).isEqualTo("ALLOW");
        assertThat(row.getResourceScope()).isEqualTo("instance:" + instanceId);
        assertThat(row.getRequestHash()).hasSize(64); // 只存参数 hash
        // tool-summary 与审计同刻入缓冲
        assertThat(events.buffer(scope.turnId()).events())
                .extracting(QaTurnEventRegistry.TurnEvent::type).containsExactly("tool-summary");
    }

    @Test
    void unknownToolDeniedAndAudited() {
        assertThatThrownBy(() -> gateway.callTool(scope, "execute_command", Map.of()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code()).isEqualTo("QA_TOOL_UNKNOWN");

        ArgumentCaptor<QaToolAuditEntity> captor = ArgumentCaptor.forClass(QaToolAuditEntity.class);
        verify(audit).save(captor.capture());
        assertThat(captor.getValue().getTool()).isEqualTo("execute_command");
        assertThat(captor.getValue().getDecision()).isEqualTo("DENY");
    }

    @Test
    void limitCappedAtActivityWindow() {
        int oversize = QaContextReadService.ACTIVITY_WINDOW + 30;
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < oversize; i++) {
            many.add(Map.of("cursor", i));
        }
        when(readService.activityWindow(eq(instanceId), anyLong())).thenReturn(
                new QaContextReadService.ActivityWindow(
                        Map.of("events", many, "fromCursor", 0, "toCursor", oversize, "truncated", false),
                        0, oversize, false, oversize));

        Map<String, Object> result = gateway.callTool(scope,
                QaContextGatewayService.TOOL_RECENT_OPERATIONS,
                Map.of("afterCursor", 0, "limit", oversize + 1000));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> eventsNode = (List<Map<String, Object>>) result.get("events");
        assertThat(eventsNode).hasSize(QaContextReadService.ACTIVITY_WINDOW);
    }

    @Test
    void checkEvidenceScopesResourceToStep() {
        when(readService.checkEvidenceNode(instanceId, "s1", true)).thenReturn(List.of());
        events.createTurn(scope.turnId());

        gateway.callTool(scope, QaContextGatewayService.TOOL_CHECK_EVIDENCE,
                Map.of("stepKey", "s1", "latestOnly", true));

        ArgumentCaptor<QaToolAuditEntity> captor = ArgumentCaptor.forClass(QaToolAuditEntity.class);
        verify(audit).save(captor.capture());
        assertThat(captor.getValue().getResourceScope())
                .isEqualTo("instance:" + instanceId + " step:s1");
        // 实例身份只从 scope：请求体里的伪造身份字段不会被读取（dispatch 只走 scope.taskInstanceId）
        verify(instances, never()).findById(argThatOtherThan(instanceId));
    }

    private static UUID argThatOtherThan(UUID expected) {
        return org.mockito.ArgumentMatchers.argThat(id -> !expected.equals(id));
    }
}
