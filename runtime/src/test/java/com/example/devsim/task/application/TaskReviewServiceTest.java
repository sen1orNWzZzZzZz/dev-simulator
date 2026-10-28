package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.ValidationIssue;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskDefinitionEntity;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.task.infrastructure.TaskReviewEntity;
import com.example.devsim.task.infrastructure.TaskReviewRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * TaskReviewService 组件测试：mock 仓储 + mock 校验器，覆盖 submit 自动过/挂、
 * approve 前置、reject 必填理由、能力 diff 与风险面板（docs §3.3.4）。
 */
class TaskReviewServiceTest {

    private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private TaskReleaseRepository releases;
    private TaskDefinitionRepository definitions;
    private TaskReviewRepository reviews;
    private TaskPackageValidator validator;
    private TaskReviewService service;
    private com.example.devsim.verification.application.AuthorVerificationService verification;
    private List<TaskReviewEntity> recorded;

    private UUID releaseId;
    private UUID definitionId;
    private TaskReleaseEntity release;
    private TaskDefinitionEntity definition;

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

    @BeforeEach
    void setTenantContext() {
        com.example.devsim.tenant.application.TenantContext.set(new com.example.devsim.tenant.application.TenantContext(
                null, "tester", "PLATFORM_ADMIN", TENANT, "personal-tester", "PERSONAL", null,
                java.util.List.of(), java.util.Set.of(), java.util.Set.of()));
    }

    @org.junit.jupiter.api.AfterEach
    void clearTenantContext() {
        com.example.devsim.tenant.application.TenantContext.clear();
    }

    @BeforeEach
    void setUp() throws Exception {
        releases = mock(TaskReleaseRepository.class);
        definitions = mock(TaskDefinitionRepository.class);
        reviews = mock(TaskReviewRepository.class);
        validator = mock(TaskPackageValidator.class);
        recorded = new ArrayList<>();

        releaseId = UUID.randomUUID();
        definitionId = UUID.randomUUID();
        String definitionJson = new ObjectMapper().writeValueAsString(new TaskYamlLoader().readTree(REDIS_YAML));
        release = new TaskReleaseEntity(releaseId, TENANT, definitionId, "1.0.0", "simulator.dev/v1alpha1",
                "digest-1", definitionJson);
        definition = new TaskDefinitionEntity(definitionId, TENANT, "redis-demo", "Redis Demo", "DRAFT");

        when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        when(definitions.findById(definitionId)).thenReturn(Optional.of(definition));
        when(releases.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(reviews.save(any())).thenAnswer(inv -> {
            recorded.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        when(reviews.findByReleaseIdOrderByCreatedAtAsc(releaseId)).thenAnswer(inv -> recorded);

        var tenantService = mock(com.example.devsim.tenant.application.TenantService.class);
        when(tenantService.platformTenantId()).thenReturn(TENANT);
        TaskCatalogService catalog = new TaskCatalogService(releases, new TaskYamlLoader(), tenantService);
        ReleaseArtifactStore artifactStore = mock(ReleaseArtifactStore.class);
        when(artifactStore.snapshotPathOf(any())).thenReturn(null); // 历史 release 无 artifact，走兼容路径
        verification = mock(com.example.devsim.verification.application.AuthorVerificationService.class);
        service = new TaskReviewService(releases, definitions, reviews, validator, catalog, artifactStore,
                tenantService, new ObjectMapper(), verification);
    }

    @Test
    void submitWithPassingValidationMovesToTested() {
        when(validator.validateYaml(any())).thenReturn(new ValidationReport(List.of()));

        var view = service.submit(releaseId, "author");

        assertThat(view.status()).isEqualTo("TESTED");
        assertThat(definition.getStatus()).isEqualTo("TESTED");
        assertThat(recorded.stream().map(TaskReviewEntity::getAction))
                .containsExactly("SUBMIT", "AUTO_TEST_PASS");
        assertThat(recorded.get(1).getReportJson()).isNotNull();
    }

    @Test
    void submitWithFailingValidationMovesToRejected() {
        when(validator.validateYaml(any())).thenReturn(new ValidationReport(
                List.of(ValidationIssue.semantic("CHECK_TYPE_UNKNOWN", "steps[0]", "unknown checker"))));

        var view = service.submit(releaseId, "author");

        assertThat(view.status()).isEqualTo("REJECTED");
        assertThat(definition.getStatus()).isEqualTo("REJECTED");
        assertThat(recorded.stream().map(TaskReviewEntity::getAction))
                .containsExactly("SUBMIT", "AUTO_TEST_FAIL");
    }

    @Test
    void approvePublishesTestedRelease() {
        release.setStatus("TESTED");
        definition.setStatus("TESTED");

        var view = service.approve(releaseId, "reviewer");

        assertThat(view.status()).isEqualTo("PUBLISHED");
        assertThat(release.getPublishedAt()).isNotNull();
        assertThat(definition.getStatus()).isEqualTo("PUBLISHED");
        assertThat(definition.getLatestVersion()).isEqualTo("1.0.0");
        assertThat(recorded.stream().map(TaskReviewEntity::getAction)).containsExactly("APPROVE");
    }

    @Test
    void missingAuthorProofBlocksSubmitAndApproveWithoutMutatingState() {
        when(verification.requirePassed(release)).thenThrow(ApiException.conflict(
                "AUTHOR_VERIFICATION_REQUIRED", "Passing author suite required", java.util.Map.of()));
        assertThatThrownBy(() -> service.submit(releaseId, "author")).isInstanceOf(ApiException.class);
        assertThat(release.getStatus()).isEqualTo("DRAFT");
        release.setStatus("TESTED");
        assertThatThrownBy(() -> service.approve(releaseId, "reviewer")).isInstanceOf(ApiException.class);
        assertThat(release.getStatus()).isEqualTo("TESTED");
        assertThat(recorded).isEmpty();
    }

    @Test
    void approveFromDraftIsRejectedWithConflict() {
        assertThatThrownBy(() -> service.approve(releaseId, "reviewer"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Illegal release transition");
    }

    @Test
    void rejectRequiresReason() {
        release.setStatus("TESTED");
        assertThatThrownBy(() -> service.reject(releaseId, "reviewer", " "))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("reason");
    }

    @Test
    void rejectMovesToRejectedWithComment() {
        release.setStatus("TESTED");
        var view = service.reject(releaseId, "reviewer", "检测器类型变更未说明");
        assertThat(view.status()).isEqualTo("REJECTED");
        assertThat(recorded.get(0).getComment()).isEqualTo("检测器类型变更未说明");
    }

    @Test
    void diffDetectsCheckerAndEnvChanges() throws Exception {
        String v2 = REDIS_YAML
                .replace("version: 1.0.0", "version: 1.1.0")
                .replace("command: redis-server", "command: redis-cli")
                .replace("outbound: none", "outbound: open")
                .replace("type: command.exists", "type: process.running");
        var loader = new TaskYamlLoader();
        TaskDefinition prev = loader.bind(loader.readTree(REDIS_YAML));
        TaskDefinition cand = loader.bind(loader.readTree(v2));

        var diff = TaskReviewService.diff(prev, cand);

        assertThat(diff.checkerChanges())
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.kind()).isEqualTo("CHANGED");
                    assertThat(c.fromType()).isEqualTo("command.exists");
                    assertThat(c.toType()).isEqualTo("process.running");
                });
        assertThat(diff.envChanges()).anySatisfy(c -> {
            assertThat(c.field()).isEqualTo("network.outbound");
            assertThat(c.from()).isEqualTo("none");
            assertThat(c.to()).isEqualTo("open");
        });
    }

    @Test
    void riskFlagsHighlightOpenOutboundAndForeignImage() throws Exception {
        var loader = new TaskYamlLoader();
        TaskDefinition def = loader.bind(loader.readTree(
                REDIS_YAML.replace("outbound: none", "outbound: open")
                        .replace("simulator/java-dev:21", "ubuntu:24.04")));

        List<String> risks = TaskReviewService.riskFlags(def);

        assertThat(risks).anySatisfy(r -> assertThat(r).contains("出站网络"));
        assertThat(risks).anySatisfy(r -> assertThat(r).contains("非平台构建镜像"));
    }
}
