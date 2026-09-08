package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.domain.TaskReleaseStateMachine;
import com.example.devsim.task.infrastructure.TaskDefinitionEntity;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.task.infrastructure.TaskReviewEntity;
import com.example.devsim.task.infrastructure.TaskReviewRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * M2 authoring flow: validate → digest → DRAFT candidate + IMPORT audit row.
 * Publishing is a separate reviewed action in TaskReviewService (docs §9.1);
 * the same digest always maps to the same immutable release row.
 */
@Service
@Profile("!cli")
public class TaskAuthoringService {

    private static final Logger log = LoggerFactory.getLogger(TaskAuthoringService.class);

    private final TaskPackageValidator validator;
    private final TaskYamlLoader loader;
    private final TaskDefinitionRepository definitions;
    private final TaskReleaseRepository releases;
    private final TaskReviewRepository reviews;
    private final ObjectMapper objectMapper;
    /** 允许导入的主机目录根（空 = 不限制，仅开发用；生产必须配置，见 deploy/README）。 */
    private final List<Path> allowedRoots;

    public TaskAuthoringService(TaskPackageValidator validator, TaskYamlLoader loader,
                                TaskDefinitionRepository definitions, TaskReleaseRepository releases,
                                TaskReviewRepository reviews, ObjectMapper objectMapper,
                                @Value("${devsim.task-package-roots:}") String allowedRoots) {
        this.validator = validator;
        this.loader = loader;
        this.definitions = definitions;
        this.releases = releases;
        this.reviews = reviews;
        this.objectMapper = objectMapper;
        this.allowedRoots = Arrays.stream(allowedRoots.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> Path.of(s).toAbsolutePath().normalize())
                .toList();
        if (this.allowedRoots.isEmpty()) {
            log.warn("devsim.task-package-roots 未配置：任务包导入不限制主机路径，仅限开发环境。生产请设置 DEVSIM_TASK_PACKAGE_ROOTS");
        }
    }

    @Transactional
    public ImportResult importPackage(Path packageDir, String actor) {
        // ADR-003：导入产出的 definition/release 归属当前工作空间租户
        UUID tenantId = com.example.devsim.tenant.application.TenantContext.requireTenantId();
        Path normalized = packageDir.toAbsolutePath().normalize();
        if (!allowedRoots.isEmpty() && allowedRoots.stream().noneMatch(normalized::startsWith)) {
            // P2 安全边界：TASK_AUTHOR 不得借导入读取服务器任意目录
            throw ApiException.badRequest("TASK_PACKAGE_DIR_FORBIDDEN",
                    "Import dir must be under configured task-package roots");
        }
        ValidationReport report = validator.validatePackage(packageDir);
        if (!report.isValid()) {
            throw new TaskValidationException(report.issues());
        }
        try {
            Path taskYaml = packageDir.resolve("task.yaml").toAbsolutePath().normalize();
            String yaml = Files.readString(taskYaml);
            String digest = sha256(yaml);

            var existing = releases.findByDigest(digest);
            if (existing.isPresent()) {
                TaskReleaseEntity release = existing.get();
                if ("REJECTED".equals(release.getStatus())) {
                    // 驳回后同内容重新导入：复位为 DRAFT 候选，允许再次提交评审
                    TaskReleaseStateMachine.assertTransition(
                            TaskReleaseStateMachine.Status.REJECTED, TaskReleaseStateMachine.Status.DRAFT);
                    release.setStatus("DRAFT");
                    releases.save(release);
                    recordReview(release.getId(), release.getTenantId(), "IMPORT", actor,
                            "REJECTED", "DRAFT", "Re-import of rejected candidate", null);
                }
                return new ImportResult(release.getId(), release.getDigest(), true, release.getStatus());
            }

            JsonNode tree = loader.readTree(yaml);
            TaskDefinition def = loader.bind(tree);
            String taskKey = def.metadata().id();

            TaskDefinitionEntity definition = definitions.findByTenantIdAndTaskKey(tenantId, taskKey)
                    .orElseGet(() -> definitions.save(new TaskDefinitionEntity(
                            UUID.randomUUID(), tenantId, taskKey, def.metadata().title(), "DRAFT")));
            definition.setPackageDir(packageDir.toAbsolutePath().normalize().toString());
            // 已有发布版本的 definition 保持 PUBLISHED；REJECTED 的任务被重新导入时回到 DRAFT
            if ("REJECTED".equals(definition.getStatus())) {
                definition.setStatus("DRAFT");
            }
            definitions.save(definition);

            if (releases.findByTaskDefinitionIdAndVersion(definition.getId(), def.metadata().version()).isPresent()) {
                throw ApiException.badRequest("TASK_DEF_VERSION_EXISTS",
                        "Version " + def.metadata().version() + " of task " + taskKey + " already exists");
            }

            TaskReleaseEntity release = releases.save(new TaskReleaseEntity(
                    UUID.randomUUID(), tenantId, definition.getId(), def.metadata().version(),
                    def.apiVersion(), digest, objectMapper.writeValueAsString(tree)));
            recordReview(release.getId(), tenantId, "IMPORT", actor, "NEW", "DRAFT",
                    "Imported " + packageDir, null);
            return new ImportResult(release.getId(), digest, false, "DRAFT");
        } catch (ApiException | TaskValidationException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("TASK_DEF_IMPORT_FAILED",
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "Import failed: " + e.getMessage(), null);
        }
    }

    private void recordReview(UUID releaseId, UUID tenantId, String action, String actor,
                              String from, String to, String comment, String reportJson) {
        reviews.save(new TaskReviewEntity(UUID.randomUUID(), tenantId, releaseId, action, actor,
                from, to, comment, reportJson));
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(content.getBytes(StandardCharsets.UTF_8)));
    }

    public record ImportResult(UUID releaseId, String digest, boolean reusedExisting, String status) {
    }
}
