package com.example.devsim.runtime.application.qa;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QaWorkerRouter（ADR-002 P5）：亲和稳定性、迁移顺环跳过不健康、单 worker
 * 恒等、全不健康回落主节点、分布粗检。
 */
class QaWorkerRouterTest {

    private static final List<String> WORKERS =
            List.of("http://w1:8091", "http://w2:8091", "http://w3:8091");

    @Test
    void affinityIsStable() {
        QaWorkerRouter router = new QaWorkerRouter(WORKERS);
        String session = UUID.randomUUID().toString();
        String first = router.primaryOf(session);
        for (int i = 0; i < 100; i++) {
            assertThat(router.primaryOf(session)).isEqualTo(first);
        }
        assertThat(WORKERS).contains(first);
    }

    @Test
    void singleWorkerIsIdentity() {
        QaWorkerRouter router = new QaWorkerRouter(List.of("http://only:8091"));
        for (int i = 0; i < 50; i++) {
            String session = UUID.randomUUID().toString();
            assertThat(router.route(session, Set.of())).isEqualTo("http://only:8091");
            // 主节点不健康也回落自身（交给熔断裁决）
            assertThat(router.route(session, Set.of("http://only:8091"))).isEqualTo("http://only:8091");
        }
    }

    @Test
    void migrationSkipsUnhealthyInDeterministicRingOrder() {
        QaWorkerRouter router = new QaWorkerRouter(WORKERS);
        String session = UUID.randomUUID().toString();
        String primary = router.primaryOf(session);

        String migrated = router.route(session, Set.of(primary));
        assertThat(migrated).isNotEqualTo(primary);
        assertThat(WORKERS).contains(migrated);
        // 迁移目标确定（同环同输入恒同结果）
        assertThat(router.route(session, Set.of(primary))).isEqualTo(migrated);

        // 前两个都不健康 → 顺环落到第三个
        String third = router.route(session, Set.of(primary, migrated));
        assertThat(third).isNotEqualTo(primary);
        assertThat(third).isNotEqualTo(migrated);
        assertThat(WORKERS).contains(third);
    }

    @Test
    void allUnhealthyFallsBackToPrimary() {
        QaWorkerRouter router = new QaWorkerRouter(WORKERS);
        String session = UUID.randomUUID().toString();
        assertThat(router.route(session, Set.copyOf(WORKERS))).isEqualTo(router.primaryOf(session));
    }

    @Test
    void sessionsSpreadAcrossWorkers() {
        QaWorkerRouter router = new QaWorkerRouter(WORKERS);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 200; i++) {
            seen.add(router.primaryOf(UUID.randomUUID().toString()));
        }
        // 128 虚拟节点 × 3 worker：200 个随机会话应覆盖全部 worker（粗检）
        assertThat(seen).containsAll(WORKERS);
    }

    @Test
    void emptyWorkerListRejected() {
        assertThatThrownBy(() -> new QaWorkerRouter(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
