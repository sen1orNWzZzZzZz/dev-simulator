package com.example.devsim.runtime.application.activity;

import com.example.devsim.runtime.infrastructure.TaskActivityEventEntity;
import com.example.devsim.runtime.infrastructure.TaskActivityEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ActivityRecorder：平台/UI/shell 三类入库路径 + 幂等 + 坏行容忍。 */
class ActivityRecorderTest {

    private TaskActivityEventRepository events;
    private ActivityRecorder recorder;

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final UUID instanceId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        events = mock(TaskActivityEventRepository.class);
        recorder = new ActivityRecorder(events, new ActivityRedactor("test-key"), new ObjectMapper());
        when(events.insertIgnore(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
    }

    @Test
    void platformRecordSavesEntityWithSanitizedPayload() {
        recorder.record(TENANT, instanceId, "student-1", "step-one", "check.requested",
                ActivityRecorder.SOURCE_CHECK_ENGINE, ActivityRecorder.TRUST_PLATFORM,
                Map.of("commandId", "cmd-1", "note", "[31mred[0m"));

        ArgumentCaptor<TaskActivityEventEntity> captor = ArgumentCaptor.forClass(TaskActivityEventEntity.class);
        verify(events).save(captor.capture());
        TaskActivityEventEntity row = captor.getValue();
        assertThat(row.getTaskInstanceId()).isEqualTo(instanceId);
        assertThat(row.getStepKey()).isEqualTo("step-one");
        assertThat(row.getPayloadJson()).contains("cmd-1").doesNotContain("[31m");
        assertThat(row.getEventId()).isNotBlank(); // 平台事件 eventId 平台生成
    }

    @Test
    void uiRecordUsesClientEventIdAndInsertIgnore() {
        recorder.recordUi(TENANT, instanceId, "student-1", "step-one", "step.selected", "client-evt-1", Map.of());

        verify(events).insertIgnore(any(), eq(TENANT), eq(instanceId), eq("student-1"), eq("step-one"),
                eq("step.selected"), eq(ActivityRecorder.SOURCE_UI),
                eq(ActivityRecorder.TRUST_USER_REPORTED), eq("client-evt-1"), anyString(), any());
    }

    @Test
    void shellBatchDecodesBase64AndMarksUntrusted() {
        String line = shellLine("evt-1", "terminal.command.started",
                ",\"cwdB64\":\"" + b64("/workspace") + "\",\"cmdB64\":\"" + b64("redis-cli ping") + "\"");

        int n = recorder.ingestShellBatch(TENANT, instanceId, "student-1", line);

        assertThat(n).isEqualTo(1);
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(events).insertIgnore(any(), eq(TENANT), eq(instanceId), eq("student-1"), isNull(),
                eq("terminal.command.started"), eq(ActivityRecorder.SOURCE_SHELL_HOOK),
                eq(ActivityRecorder.TRUST_UNTRUSTED), eq("evt-1"), payload.capture(), any());
        assertThat(payload.getValue()).contains("redis-cli ping").contains("/workspace");
    }

    @Test
    void shellBatchRedactsSecretsBeforePersist() {
        String line = shellLine("evt-2", "terminal.command.started",
                ",\"cmdB64\":\"" + b64("export TOKEN=supersecret") + "\"");

        recorder.ingestShellBatch(TENANT, instanceId, "student-1", line);

        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(events).insertIgnore(any(), any(), any(), any(), any(), any(), any(), any(), eq("evt-2"),
                payload.capture(), any());
        assertThat(payload.getValue())
                .contains("\"sensitive\":true").contains("\"commandCategory\":\"export\"")
                .doesNotContain("supersecret");
    }

    @Test
    void shellBatchSkipsBadLinesAndUnknownTypes() {
        String jsonl = "not-json\n"
                + "{\"eventId\":\"x\"}\n" // 缺 type/ts
                + shellLine("evt-3", "mystery.type", "") + "\n"
                + shellLine("evt-4", "terminal.command.completed", ",\"cmdId\":\"evt-1\",\"exitCode\":0");

        int n = recorder.ingestShellBatch(TENANT, instanceId, "student-1", jsonl);

        assertThat(n).isEqualTo(1); // 只有 completed 那行入库
        verify(events).insertIgnore(any(), any(), any(), any(), any(),
                eq("terminal.command.completed"), any(), any(), eq("evt-4"), anyString(), any());
    }

    @Test
    void shellBatchNeverTouchesPlainSave() {
        recorder.ingestShellBatch(TENANT, instanceId, "student-1", "");
        verify(events, never()).save(any());
    }

    private static String shellLine(String eventId, String type, String extra) {
        return "{\"eventId\":\"" + eventId + "\",\"type\":\"" + type + "\",\"ts\":1700000000000" + extra + "}";
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }
}
