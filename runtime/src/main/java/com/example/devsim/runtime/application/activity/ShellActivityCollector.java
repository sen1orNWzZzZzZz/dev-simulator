package com.example.devsim.runtime.application.activity;

import com.example.devsim.runtime.domain.TaskInstanceStatus;
import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * shell 活动采集器（ADR-002 D5 / P1）：周期性从 RUNNING 实例的 workspace 容器回收
 * bash hook 写入的 JSONL（/var/log/devsim-activity/events.jsonl）。
 * <p>
 * 通道复用既有 {@link SandboxExecutor} exec（argv 数组，不新增挂载/socket——RFC 的
 * activity.sock 在 Windows 开发机不可行，见 ADR-002 D5 实施注记）。两段式
 * mv/cat/rm 回收：先收上轮残留的 .reading（上轮 timeout/崩溃），再收本轮；
 * 配合 event_id 唯一约束去重，整体 crash-safe at-least-once。
 * <p>
 * 故障语义：采集失败只记日志，永不影响终端/检测/状态机（ADR-002 D7）；
 * 每实例独立 try/catch，一个实例失败不污染一批。镜像未重建（无 hook 文件）视为正常空批。
 */
@Component
@Profile("!cli")
public class ShellActivityCollector {

    private static final Logger log = LoggerFactory.getLogger(ShellActivityCollector.class);

    /** 单次读取上限：5s 轮询窗口内人类交互远到不了 1MiB；防粘贴灌入的兜底。 */
    private static final long MAX_READ_BYTES = 1_048_576;
    private static final Duration EXEC_TIMEOUT = Duration.ofSeconds(10);

    /** 两段式回收脚本（容器内 sh）：先收上轮残留，再原子 rename 本轮并读取删除。 */
    private static final String COLLECT_SCRIPT = """
            d=/var/log/devsim-activity; f=$d/events.jsonl
            if [ -f "$f.reading" ]; then cat "$f.reading" && rm -f "$f.reading"; fi
            if [ -s "$f" ]; then mv "$f" "$f.reading" && cat "$f.reading" && rm -f "$f.reading"; fi
            exit 0
            """;

    private final TaskInstanceRepository instances;
    private final SandboxCoordinator sandboxCoordinator;
    private final ActivityRecorder recorder;

    public ShellActivityCollector(TaskInstanceRepository instances,
                                  SandboxCoordinator sandboxCoordinator,
                                  ActivityRecorder recorder) {
        this.instances = instances;
        this.sandboxCoordinator = sandboxCoordinator;
        this.recorder = recorder;
    }

    @Scheduled(fixedDelayString = "${devsim.activity.poll-interval-ms:5000}")
    public void poll() {
        List<TaskInstanceEntity> running = instances.findByStatus(TaskInstanceStatus.RUNNING.name());
        for (TaskInstanceEntity instance : running) {
            try {
                collectFrom(instance);
            } catch (Exception e) {
                // 沙箱未 READY（provision 竞态）/容器抖动/超时：跳过本轮，下轮自愈
                log.debug("Activity collection skipped for {}: {}", instance.getId(), e.getMessage());
            }
        }
    }

    void collectFrom(TaskInstanceEntity instance) throws SandboxExecutor.SandboxException {
        SandboxExecutor executor = sandboxCoordinator.executorFor(instance.getId());
        SandboxExecutor.ExecResult result = executor.exec(
                List.of("sh", "-c", COLLECT_SCRIPT), EXEC_TIMEOUT, MAX_READ_BYTES);
        String jsonl = result.stdout();
        if (jsonl == null || jsonl.isBlank()) {
            return;
        }
        if (result.truncated()) {
            // 截断意味着最后一行可能不完整：丢弃最后一行（event_id 去重保证它下轮……
            // 注意：文件已被容器侧 rm，截断丢失的行不可恢复——UNTRUSTED 语义下接受，记 warn）
            int lastNewline = jsonl.lastIndexOf('\n');
            jsonl = lastNewline > 0 ? jsonl.substring(0, lastNewline) : "";
            log.warn("Activity batch for {} truncated at {} bytes; dropped incomplete tail line",
                    instance.getId(), MAX_READ_BYTES);
            if (jsonl.isBlank()) {
                return;
            }
        }
        int ingested = recorder.ingestShellBatch(instance.getTenantId(), instance.getId(),
                instance.getUserId(), jsonl);
        if (ingested > 0) {
            log.debug("Ingested {} shell activity events for instance {}", ingested, instance.getId());
        }
    }
}
