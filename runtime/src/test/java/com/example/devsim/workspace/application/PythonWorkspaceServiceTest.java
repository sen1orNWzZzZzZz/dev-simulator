package com.example.devsim.workspace.application;

import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.TenantContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PythonWorkspaceServiceTest {
    @TempDir Path root;
    final UUID tenant = UUID.randomUUID(), id = UUID.randomUUID(), releaseId = UUID.randomUUID();
    final TaskInstanceRepository instances = mock(TaskInstanceRepository.class);
    final TaskReleaseRepository releases = mock(TaskReleaseRepository.class);
    final ReleaseArtifactStore artifacts = mock(ReleaseArtifactStore.class);
    final SandboxCoordinator sandboxes = mock(SandboxCoordinator.class);
    final PythonWorkspaceService service = new PythonWorkspaceService(instances, releases, artifacts, sandboxes, new ObjectMapper());

    void context() {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "alice", "STUDENT", tenant, "t", "PERSONAL", UUID.randomUUID(), List.of(), Set.of(), Set.of()));
    }
    @AfterEach void clear() { TenantContext.clear(); }

    @Test void deniesOtherUsersAndTenantsBeforeSandboxAccess() {
        context();
        var row = mock(TaskInstanceEntity.class);
        when(row.getTenantId()).thenReturn(tenant);
        when(row.getUserId()).thenReturn("bob");
        when(instances.findById(id)).thenReturn(Optional.of(row));
        assertThatThrownBy(() -> service.execute(id, "alice", Map.of("operation", "files"))).isInstanceOf(ApiException.class);
        when(row.getUserId()).thenReturn("alice");
        when(row.getTenantId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.execute(id, "alice", Map.of("operation", "files"))).isInstanceOf(ApiException.class);
        verifyNoInteractions(sandboxes, releases, artifacts);
    }

    @Test void mapsReadonlyAndConflictErrorsWithoutGrantingWriteAccess() throws Exception {
        context();
        var row = mock(TaskInstanceEntity.class); var release = mock(TaskReleaseEntity.class); var executor = mock(SandboxExecutor.class);
        when(row.getTenantId()).thenReturn(tenant); when(row.getUserId()).thenReturn("alice"); when(row.getStatus()).thenReturn("RUNNING"); when(row.getReleaseId()).thenReturn(releaseId);
        when(instances.findById(id)).thenReturn(Optional.of(row)); when(releases.findById(releaseId)).thenReturn(Optional.of(release));
        Files.writeString(root.resolve("workspace.json"), "{}"); when(artifacts.snapshotPathOf(release)).thenReturn(root); when(sandboxes.executorFor(id)).thenReturn(executor);
        when(executor.exec(anyList(), any(), anyLong())).thenReturn(new SandboxExecutor.ExecResult(0,
                "{\"error\":{\"code\":\"WORKSPACE_READ_ONLY\",\"message\":\"Read-only\"}}", "", false, Duration.ZERO));
        assertThatThrownBy(() -> service.execute(id, "alice", Map.of("operation", "sync")))
                .isInstanceOfSatisfying(ApiException.class, error -> assertThat(error.status().value()).isEqualTo(403));
    }
}
