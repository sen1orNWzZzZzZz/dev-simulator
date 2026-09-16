package com.example.devsim.api;

import com.example.devsim.runtime.application.qa.QaAuthorPreviewService;
import com.example.devsim.task.application.TaskAuthoringService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

/** Task package import (docs §12.1: requires TASK_AUTHOR). M2: import lands a DRAFT candidate; publishing goes through the review flow. */
@RestController
@RequestMapping("/api/admin")
@Profile("!cli")
public class AdminTaskPackageController {

    private final TaskAuthoringService authoring;
    private final QaAuthorPreviewService qaPreview;
    private final CurrentUser currentUser;

    public AdminTaskPackageController(TaskAuthoringService authoring, QaAuthorPreviewService qaPreview,
                                      CurrentUser currentUser) {
        this.authoring = authoring;
        this.qaPreview = qaPreview;
        this.currentUser = currentUser;
    }

    @PostMapping("/task-packages/import")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskAuthoringService.ImportResult> importPackage(@RequestBody ImportRequest body,
                                                                        HttpServletRequest request) {
        return ApiResponse.of(authoring.importPackage(Path.of(body.dir()), currentUser.require()), request);
    }

    /**
     * BE-003（实施方案 §7.4）：ZIP 上传导入。解压经 SecureZipExtractor
     * （Zip Slip/符号链接/压缩炸弹/数量与大小上限），落临时目录后走与目录导入
     * 相同的校验 + 全包 digest + 只读 artifact 固化流程；临时目录无论成败都清理。
     */
    @PostMapping("/task-packages/import-zip")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'PLATFORM_ADMIN')")
    public ApiResponse<TaskAuthoringService.ImportResult> importZip(
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
            HttpServletRequest request) throws java.io.IOException {
        if (file == null || file.isEmpty()) {
            throw com.example.devsim.shared.error.ApiException.badRequest(
                    "TASK_PACKAGE_EMPTY", "zip file is required");
        }
        Path tempDir = java.nio.file.Files.createTempDirectory("devsim-import-");
        Path zipFile = java.nio.file.Files.createTempFile("devsim-upload-", ".zip");
        try (var in = file.getInputStream()) {
            java.nio.file.Files.copy(in, zipFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            new com.example.devsim.task.application.SecureZipExtractor().extract(zipFile, tempDir);
            return ApiResponse.of(authoring.importExtractedPackage(tempDir, currentUser.require()), request);
        } finally {
            deleteRecursively(tempDir);
            zipFile.toFile().delete();
        }
    }

    private static void deleteRecursively(Path dir) {
        try (var stream = java.nio.file.Files.walk(dir)) {
            stream.sorted(java.util.Comparator.reverseOrder())
                    .forEach(p -> p.toFile().delete());
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(AdminTaskPackageController.class)
                    .warn("Failed to clean temp import dir {}: {}", dir, e.getMessage());
        }
    }

    /**
     * ADR-002 P4 作者预览（纯 API）：模拟失败次数下逐步返回 Agent 可见 hints +
     * 生效阶梯上限 + 判定理由链。作者/评审/平台管理员可用（release 无属主列，
     * 与评审队列同级鉴权）。
     */
    @GetMapping("/releases/{releaseId}/qa-preview")
    @PreAuthorize("hasAnyRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN')")
    public ApiResponse<Map<String, Object>> qaPreview(@PathVariable UUID releaseId,
                                                      @RequestParam(required = false) String stepKey,
                                                      @RequestParam(defaultValue = "0") int attempts,
                                                      HttpServletRequest request) {
        int clamped = Math.max(0, Math.min(attempts, 999));
        return ApiResponse.of(qaPreview.preview(releaseId, stepKey, clamped), request);
    }

    public record ImportRequest(String dir) {
    }
}
