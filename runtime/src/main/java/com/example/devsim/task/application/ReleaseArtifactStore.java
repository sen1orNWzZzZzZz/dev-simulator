package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.infrastructure.TaskArtifactEntity;
import com.example.devsim.task.infrastructure.TaskArtifactRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/**
 * BE-003（实施方案 §7.4）：release 制品的只读快照仓库。
 * 导入时把任务包复制进 artifact store（按 digest 分片路径，内容寻址全局去重）；
 * 发布后的实例启动与评审复检只读取这里的快照，不再回读作者源目录。
 * 快照目录按只读权限固化（POSIX 环境 best-effort），运行期任何写入都视为缺陷。
 */
@Service
@Profile("!cli")
public class ReleaseArtifactStore {

    private static final Logger log = LoggerFactory.getLogger(ReleaseArtifactStore.class);

    private final TaskArtifactRepository artifacts;
    private final ObjectMapper objectMapper;
    private final Path storeRoot;

    public ReleaseArtifactStore(TaskArtifactRepository artifacts, ObjectMapper objectMapper,
                                @Value("${devsim.artifact-store.dir:./devsim-artifacts}") String storeDir) {
        this.artifacts = artifacts;
        this.objectMapper = objectMapper;
        this.storeRoot = Path.of(storeDir).toAbsolutePath().normalize();
    }

    /**
     * 内容寻址入仓：digest 已存在则直接复用物理 blob（幂等），否则复制包内容并登记。
     * 复制源必须是经过 {@link TaskPackageManifestBuilder} 扫描的目录——只复制 manifest
     * 中登记的常规文件，符号链接/特殊文件不会进入快照。
     */
    public TaskArtifactEntity ensureStored(Path packageDir, TaskPackageManifestBuilder.PackageManifest manifest) {
        var existing = artifacts.findByPackageDigest(manifest.packageDigest());
        if (existing.isPresent()) {
            return existing.get();
        }
        Path root = packageDir.toAbsolutePath().normalize();
        Path target = storeRoot.resolve(manifest.packageDigest().substring(0, 2))
                .resolve(manifest.packageDigest());
        try {
            Files.createDirectories(target);
            for (var entry : manifest.entries()) {
                Path source = root.resolve(entry.path()).normalize();
                Path dest = target.resolve(entry.path()).normalize();
                if (!dest.startsWith(target)) {
                    throw ApiException.badRequest("TASK_PACKAGE_UNSAFE",
                            "Manifest path escapes artifact dir: " + entry.path());
                }
                Files.createDirectories(dest.getParent());
                Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            makeReadOnly(target);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw new ApiException("TASK_ARTIFACT_STORE_FAILED",
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR,
                    "Failed to store artifact", null);
        }
        TaskArtifactEntity artifact = new TaskArtifactEntity(UUID.randomUUID(), manifest.packageDigest(),
                target.toString(), toJson(manifest), manifest.totalBytes());
        try {
            return artifacts.saveAndFlush(artifact);
        } catch (DataIntegrityViolationException e) {
            // 并发导入同一 digest：唯一约束兜底，返回先提交的一行（blob 内容相同）
            return artifacts.findByPackageDigest(manifest.packageDigest())
                    .orElseThrow(() -> e);
        }
    }

    /** release 对应的只读快照目录；无 artifact（历史 release）时返回 null，由调用方回退。 */
    public Path snapshotPathOf(TaskReleaseEntity release) {
        if (release.getArtifactId() == null) {
            return null;
        }
        return artifacts.findById(release.getArtifactId())
                .map(a -> Path.of(a.getStorageUri()))
                .filter(Files::isDirectory)
                .orElse(null);
    }

    private String toJson(TaskPackageManifestBuilder.PackageManifest manifest) {
        try {
            return objectMapper.writeValueAsString(manifest);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize package manifest", e);
        }
    }

    /** POSIX 环境下去掉写权限（best-effort）；Windows/非 POSIX 文件系统静默跳过。 */
    private static void makeReadOnly(Path dir) {
        try (var stream = Files.walk(dir)) {
            stream.forEach(p -> {
                try {
                    var perms = Files.getPosixFilePermissions(p);
                    perms.removeAll(java.util.EnumSet.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE,
                            java.nio.file.attribute.PosixFilePermission.GROUP_WRITE,
                            java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE));
                    Files.setPosixFilePermissions(p, perms);
                } catch (UnsupportedOperationException | IOException ignored) {
                    // 非 POSIX（Windows NTFS 等）：快照不变性由 store 与源目录分离保证
                }
            });
        } catch (IOException e) {
            log.warn("Failed to mark artifact dir read-only: {}", e.getMessage());
        }
    }
}
