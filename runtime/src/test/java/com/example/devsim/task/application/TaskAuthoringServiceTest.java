package com.example.devsim.task.application;

import com.example.devsim.task.infrastructure.TaskArtifactEntity;
import com.example.devsim.task.infrastructure.TaskArtifactRepository;
import com.example.devsim.task.infrastructure.TaskDefinitionEntity;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.task.infrastructure.TaskReviewEntity;
import com.example.devsim.task.infrastructure.TaskReviewRepository;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * BE-003 验收（实施方案 §7.4 / 场景 C）：
 * - 两个租户导入相同任务包 → 各自独立的 release（不同 releaseId、状态互不影响）；
 * - 物理 blob 全局去重（共享同一 artifact）；
 * - 发布后修改作者源目录不影响 artifact 快照内容；
 * - 源目录有效内容变化 → 新 package digest → 同租户产生新 release。
 */
class TaskAuthoringServiceTest {

    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    private static final String REDIS_YAML = """
            apiVersion: simulator.dev/v1alpha1
            kind: Task
            metadata: { id: redis-demo, version: 1.0.0, title: Redis Demo }
            learning:
              objectives: [安装 Redis]
            environment:
              sandbox: { image: simulator/java-dev:21, timeout: 45m }
              network: { outbound: none }
            steps:
              - id: install
                title: 安装
                objective: redis-server 可用
                instructions: noop
                completion:
                  all:
                    - check: { id: c1, type: command.exists, params: { command: redis-server } }
            completion:
              requiredSteps: [install]
            """;

    @TempDir
    Path workDir;

    private final Map<UUID, TaskDefinitionEntity> definitionStore = new HashMap<>();
    private final Map<UUID, TaskReleaseEntity> releaseStore = new HashMap<>();
    private final Map<String, TaskArtifactEntity> artifactStoreRows = new HashMap<>();

    private TaskAuthoringService service;
    private ReleaseArtifactStore artifactStore;
    private Path pkgDir;

    @BeforeEach
    void setUp() throws Exception {
        TaskPackageValidator validator = mock(TaskPackageValidator.class);
        when(validator.validatePackage(any())).thenReturn(new ValidationReport(java.util.List.of()));

        TaskDefinitionRepository definitions = mock(TaskDefinitionRepository.class);
        when(definitions.save(any())).thenAnswer(inv -> {
            TaskDefinitionEntity d = inv.getArgument(0);
            definitionStore.put(d.getId(), d);
            return d;
        });
        when(definitions.findByTenantIdAndTaskKey(any(), any())).thenAnswer(inv ->
                definitionStore.values().stream()
                        .filter(d -> d.getTenantId().equals(inv.getArgument(0))
                                && d.getTaskKey().equals(inv.getArgument(1)))
                        .findFirst());

        TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
        when(releases.save(any())).thenAnswer(inv -> {
            TaskReleaseEntity r = inv.getArgument(0);
            releaseStore.put(r.getId(), r);
            return r;
        });
        when(releases.findByTenantIdAndPackageDigest(any(), any())).thenAnswer(inv ->
                releaseStore.values().stream()
                        .filter(r -> r.getTenantId().equals(inv.getArgument(0))
                                && java.util.Objects.equals(r.getPackageDigest(), inv.getArgument(1)))
                        .findFirst());
        when(releases.findByTaskDefinitionIdAndVersion(any(), any())).thenAnswer(inv ->
                releaseStore.values().stream()
                        .filter(r -> r.getTaskDefinitionId().equals(inv.getArgument(0))
                                && r.getVersion().equals(inv.getArgument(1)))
                        .findFirst());

        TaskReviewRepository reviews = mock(TaskReviewRepository.class);
        when(reviews.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TaskArtifactRepository artifacts = mock(TaskArtifactRepository.class);
        when(artifacts.findByPackageDigest(any())).thenAnswer(inv ->
                Optional.ofNullable(artifactStoreRows.get(inv.getArgument(0))));
        when(artifacts.registerIfAbsent(any(), any(), any(), any(), anyLong())).thenAnswer(inv -> {
            TaskArtifactEntity a = new TaskArtifactEntity(inv.getArgument(0), inv.getArgument(1),
                    inv.getArgument(2), inv.getArgument(3), inv.getArgument(4));
            artifactStoreRows.put(a.getPackageDigest(), a);
            return 1;
        });
        when(artifacts.findById(any())).thenAnswer(inv ->
                artifactStoreRows.values().stream()
                        .filter(a -> a.getId().equals(inv.getArgument(0))).findFirst());

        artifactStore = new ReleaseArtifactStore(artifacts, new ObjectMapper(),
                workDir.resolve("artifact-store").toString());
        service = new TaskAuthoringService(validator, new TaskYamlLoader(), definitions, releases, reviews,
                new TaskPackageManifestBuilder(), artifactStore, new ObjectMapper(), "");

        pkgDir = Files.createDirectories(workDir.resolve("src-pkg"));
        Files.writeString(pkgDir.resolve("task.yaml"), REDIS_YAML);
        Files.writeString(Files.createDirectories(pkgDir.resolve("starter")).resolve("main.py"),
                "print('v1')\n");
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    private static void asTenant(UUID tenantId, String code) {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "author", "TASK_AUTHOR", tenantId, code,
                "EDUCATION", null, java.util.List.of("TASK_AUTHOR"), java.util.Set.of("TASK_AUTHOR"),
                java.util.Set.of("TASK_AUTHORING")));
    }

    @Test
    void twoTenantsImportingSamePackageGetIndependentReleases() {
        asTenant(TENANT_A, "school-a");
        var resultA = service.importPackage(pkgDir, "author-a");
        asTenant(TENANT_B, "school-b");
        var resultB = service.importPackage(pkgDir, "author-b");

        // 不同 release 对象（不跨租户复用/修改对方的 release 状态）
        assertThat(resultB.releaseId()).isNotEqualTo(resultA.releaseId());
        assertThat(resultB.reusedExisting()).isFalse();
        TaskReleaseEntity releaseA = releaseStore.get(resultA.releaseId());
        TaskReleaseEntity releaseB = releaseStore.get(resultB.releaseId());
        assertThat(releaseA.getTenantId()).isEqualTo(TENANT_A);
        assertThat(releaseB.getTenantId()).isEqualTo(TENANT_B);
        // 全包 digest 相同，物理 blob 全局去重共享
        assertThat(releaseA.getPackageDigest()).isEqualTo(releaseB.getPackageDigest());
        assertThat(releaseA.getArtifactId()).isEqualTo(releaseB.getArtifactId());
        assertThat(artifactStoreRows).hasSize(1);
        // B 的导入不影响 A 的状态机
        assertThat(releaseA.getStatus()).isEqualTo("DRAFT");
        releaseA.setStatus("PUBLISHED");
        assertThat(releaseB.getStatus()).isEqualTo("DRAFT");
    }

    @Test
    void sameTenantReimportReusesRelease() {
        asTenant(TENANT_A, "school-a");
        var first = service.importPackage(pkgDir, "author-a");
        var second = service.importPackage(pkgDir, "author-a");
        assertThat(second.releaseId()).isEqualTo(first.releaseId());
        assertThat(second.reusedExisting()).isTrue();
    }

    @Test
    void publishedSnapshotImmuneToSourceDirMutation() throws Exception {
        asTenant(TENANT_A, "school-a");
        var result = service.importPackage(pkgDir, "author-a");
        TaskReleaseEntity release = releaseStore.get(result.releaseId());

        Path snapshot = artifactStore.snapshotPathOf(release);
        assertThat(snapshot).isNotNull();
        assertThat(Files.readString(snapshot.resolve("starter/main.py"))).isEqualTo("print('v1')\n");

        // 篡改作者源目录：快照内容不变（已发布实例只从 artifact store 启动）
        Files.writeString(pkgDir.resolve("starter/main.py"), "print('HACKED')\n");
        assertThat(Files.readString(snapshot.resolve("starter/main.py"))).isEqualTo("print('v1')\n");
    }

    @Test
    void sourceMutationProducesNewPackageDigestAndNewRelease() throws Exception {
        asTenant(TENANT_A, "school-a");
        var first = service.importPackage(pkgDir, "author-a");
        // starter 字节变化 → 新 package digest（作者需同步升版本号，同一 version 不得换内容）
        Files.writeString(pkgDir.resolve("starter/main.py"), "print('v2')\n");
        Files.writeString(pkgDir.resolve("task.yaml"), REDIS_YAML.replace("1.0.0", "1.0.1"));
        var second = service.importPackage(pkgDir, "author-a");

        assertThat(second.releaseId()).isNotEqualTo(first.releaseId());
        assertThat(releaseStore.get(second.releaseId()).getPackageDigest())
                .isNotEqualTo(releaseStore.get(first.releaseId()).getPackageDigest());
        assertThat(artifactStoreRows).hasSize(2);
    }
}
