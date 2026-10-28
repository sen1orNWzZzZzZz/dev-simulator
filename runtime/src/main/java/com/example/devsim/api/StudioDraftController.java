package com.example.devsim.api;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.studio.application.StudioCompiler;
import com.example.devsim.studio.application.StudioDraftValidator;
import com.example.devsim.studio.domain.StudioDraft;
import com.example.devsim.studio.infrastructure.StudioDraftStore;
import com.example.devsim.task.application.TaskAuthoringService;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/authoring/studio/drafts")
@Profile("!cli")
public class StudioDraftController {
    private final StudioDraftStore store;
    private final StudioDraftValidator validator;
    private final StudioCompiler compiler;
    private final TaskAuthoringService authoring;
    private final PermissionService permissions;
    public StudioDraftController(StudioDraftStore store, StudioDraftValidator validator, StudioCompiler compiler,
                                 TaskAuthoringService authoring, PermissionService permissions) {
        this.store = store; this.validator = validator; this.compiler = compiler; this.authoring = authoring; this.permissions = permissions;
    }
    private TenantContext scope() { permissions.require(PermissionService.TASK_AUTHOR); return TenantContext.require(); }
    @GetMapping
    public ApiResponse<List<StudioDraftStore.Snapshot>> list(HttpServletRequest request) {
        var ctx = scope(); return ApiResponse.of(store.list(ctx.tenantId(), ctx.userId()), request);
    }
    @GetMapping("/{id}")
    public ApiResponse<StudioDraftStore.Snapshot> get(@PathVariable String id, HttpServletRequest request) {
        var ctx = scope(); return ApiResponse.of(store.get(ctx.tenantId(), ctx.userId(), id), request);
    }
    @PutMapping("/{id}")
    public ApiResponse<StudioDraftStore.Snapshot> save(@PathVariable String id, @RequestBody SaveRequest body, HttpServletRequest request) {
        var ctx = scope(); validator.validate(body.draft());
        if (!id.equals(body.draft().id()) || body.baseRevision() == null) throw ApiException.badRequest("STUDIO_DRAFT_INVALID", "ID must match URL and baseRevision is required");
        return ApiResponse.of(store.save(ctx.tenantId(), ctx.userId(), body.draft(), body.baseRevision()), request);
    }
    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable String id, @RequestParam long revision, HttpServletRequest request) {
        var ctx = scope(); store.delete(ctx.tenantId(), ctx.userId(), id, revision); return ApiResponse.of(Map.of("deleted", true), request);
    }
    @PostMapping("/{id}:compile")
    public ApiResponse<CompileResult> compile(@PathVariable String id, @RequestBody CompileRequest body, HttpServletRequest request) throws IOException {
        var ctx = scope();
        var snapshot = store.get(ctx.tenantId(), ctx.userId(), id);
        if (body.revision() != snapshot.revision()) throw ApiException.conflict("STUDIO_REVISION_CONFLICT", "Compile the latest saved revision", Map.of("currentRevision", snapshot.revision()));
        Path root = Files.createTempDirectory("devsim-studio-");
        try {
            compiler.compile(snapshot.draft(), root);
            var release = authoring.importExtractedPackage(root, ctx.username());
            return ApiResponse.of(new CompileResult(id, snapshot.revision(), release), request);
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
    public record SaveRequest(Long baseRevision, StudioDraft draft) {}
    public record CompileRequest(long revision) {}
    public record CompileResult(String draftId, long sourceRevision, TaskAuthoringService.ImportResult release) {}
}
