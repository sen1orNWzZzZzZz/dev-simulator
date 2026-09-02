package com.example.devsim.runtime.application.qa;

import com.example.devsim.runtime.infrastructure.QaTurnEntity;
import com.example.devsim.runtime.infrastructure.QaTurnRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;

/**
 * 启动恢复（ADR-002 P5，兑现 P3 注记 8 的 interim 承诺）：Runtime 重启后扫描
 * DB 残留的 RUNNING 轮次——http 模式且 sidecar 可达时重挂其事件流续跑
 *（{@link QaTurnRunner#resume}；sidecar 缓冲保留完整事件序列，全量重放填充
 * 本地缓冲），否则显式落 FAILED(QA_TURN_LOST)（stub 模式 / sidecar 不可达；
 * sidecar 已遗忘该轮次时由 resume 的 404 路径收口为 LOST）。
 *
 * ApplicationRunner 在 Web 服务就绪前执行：先同步建好全部事件缓冲，压缩
 * "RUNNING 但无缓冲" 被 attachEvents 误判 LOST 的窗口。恢复轮次与普通轮次
 * 共享 qa-turn- 公平队列。
 */
@Component
@Profile("!cli")
public class QaTurnRecoveryService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(QaTurnRecoveryService.class);

    private final QaTurnRepository turns;
    private final QaTurnEventRegistry registry;
    private final QaTurnCompleter completer;
    private final QaTurnRunner runner;
    private final QaAgentHarness harness;
    private final ThreadPoolTaskExecutor executor;

    public QaTurnRecoveryService(QaTurnRepository turns, QaTurnEventRegistry registry,
                                 QaTurnCompleter completer, QaTurnRunner runner,
                                 QaAgentHarness harness, ThreadPoolTaskExecutor qaTurnExecutor) {
        this.turns = turns;
        this.registry = registry;
        this.completer = completer;
        this.runner = runner;
        this.harness = harness;
        this.executor = qaTurnExecutor;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<QaTurnEntity> running = turns.findByStatus(QaTurnEntity.STATUS_RUNNING);
        if (running.isEmpty()) {
            return;
        }
        // 先同步建缓冲：attach 的 LOST 判定依赖缓冲存在性
        running.forEach(turn -> registry.createTurn(turn.getId()));
        log.warn("QA recovery: {} RUNNING turn(s) found at startup", running.size());

        if (!(harness instanceof ResumableQaAgentHarness)) {
            // stub 进程内执行、重启即全灭——维持显式 LOST 语义
            running.forEach(this::markLost);
            return;
        }
        if (!harness.health().ok()) {
            // sidecar 不可达（可能也在重启）：health 探测不喂熔断计数，直接落 LOST
            running.forEach(this::markLost);
            return;
        }
        for (QaTurnEntity turn : running) {
            try {
                executor.execute(() -> runner.resume(turn.getId()));
            } catch (RejectedExecutionException e) {
                // 恢复洪峰挤爆队列（>32 残留轮次）：落 LOST 让用户重问
                markLost(turn);
            }
        }
    }

    private void markLost(QaTurnEntity turn) {
        registry.append(turn.getId(), "failed",
                Map.of("errorCode", "QA_TURN_LOST", "message", "轮次执行已中断，请重新提问"));
        completer.failBestEffort(turn.getId(), "QA_TURN_LOST");
    }
}
