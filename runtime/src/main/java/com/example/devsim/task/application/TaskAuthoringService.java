package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.shared.error.TaskValidationException;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskDefinitionEntity;
import com.example.devsim.task.infrastructure.TaskDefinitionRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

/**
 * M1 authoring flow: validate → digest → publish. The review/approval flow from the
 * management platform arrives in M2; publish here is direct but still immutable —
 * the same digest always maps to the same release and versions cannot be overwritten.
 */
@Service
@Profile("!cli")
public class TaskAuthoringService {

    private final TaskPackageValidator validator;
    private final TaskYamlLoader loader;
    private final TaskDefinitionRepository definitions;
    private final TaskReleaseRepository releases;
    private final ObjectMapper objectMapper;

    public TaskAuthoringService(TaskPackageValidator validator, TaskYamlLoader loader,
                                TaskDefinitionRepository definitions, TaskReleaseRepository releases,
                                ObjectMapper objectMapper) {
        this.validator = validator;
        this.loader = loader;
        this.definitions = definitions;
        this.releases = releases;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public ImportResult importAndPublish(Path packageDir) {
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
                return new ImportResult(existing.get().getId(), existing.get().getDigest(), true);
            }

            JsonNode tree = loader.readTree(yaml);
            TaskDefinition def = loader.bind(tree);
            String taskKey = def.metadata().id();

            TaskDefinitionEntity definition = definitions.findByTaskKey(taskKey)
                    .orElseGet(() -> definitions.save(new TaskDefinitionEntity(
                            UUID.randomUUID(), taskKey, def.metadata().title(), "DRAFT")));
            definition.setPackageDir(packageDir.toAbsolutePath().normalize().toString());

            if (releases.findByTaskDefinitionIdAndVersion(definition.getId(), def.metadata().version()).isPresent()) {
                throw ApiException.badRequest("TASK_DEF_VERSION_EXISTS",
                        "Version " + def.metadata().version() + " of task " + taskKey + " is already published");
            }

            TaskReleaseEntity release = releases.save(new TaskReleaseEntity(
                    UUID.randomUUID(), definition.getId(), def.metadata().version(),
                    def.apiVersion(), digest, objectMapper.writeValueAsString(tree)));
            definition.markPublished(def.metadata().version());
            definitions.save(definition);
            return new ImportResult(release.getId(), digest, false);
        } catch (ApiException | TaskValidationException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("TASK_DEF_IMPORT_FAILED",
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "Import failed: " + e.getMessage(), null);
        }
    }

    private static String sha256(String content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(content.getBytes(StandardCharsets.UTF_8)));
    }

    public record ImportResult(UUID releaseId, String digest, boolean reusedExisting) {
    }
}
