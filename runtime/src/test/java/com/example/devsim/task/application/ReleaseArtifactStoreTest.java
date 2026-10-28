package com.example.devsim.task.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.infrastructure.TaskArtifactEntity;
import com.example.devsim.task.infrastructure.TaskArtifactRepository;
import com.example.devsim.task.infrastructure.TaskReleaseEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReleaseArtifactStoreTest {
    @TempDir Path directory;
    private ReleaseArtifactStore store;
    private Path source;
    private final ConcurrentHashMap<String, TaskArtifactEntity> rows = new ConcurrentHashMap<>();
    private final TaskPackageManifestBuilder manifests = new TaskPackageManifestBuilder();

    @BeforeEach void setUp() throws Exception {
        var repository = mock(TaskArtifactRepository.class);
        when(repository.findByPackageDigest(any())).thenAnswer(call -> Optional.ofNullable(rows.get(call.getArgument(0))));
        when(repository.findById(any())).thenAnswer(call -> rows.values().stream()
                .filter(row -> row.getId().equals(call.getArgument(0))).findFirst());
        when(repository.registerIfAbsent(any(), any(), any(), any(), anyLong())).thenAnswer(call -> {
            var row = new TaskArtifactEntity(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                    call.getArgument(3), call.getArgument(4));
            return rows.putIfAbsent(row.getPackageDigest(), row) == null ? 1 : 0;
        });
        store = new ReleaseArtifactStore(repository, new ObjectMapper(), directory.resolve("store").toString());
        source = Files.createDirectories(directory.resolve("source"));
        Files.writeString(source.resolve("task.yaml"), "immutable");
    }

    @Test void changedSourceCannotBeInstalledUnderOldDigest() throws Exception {
        var manifest = manifests.build(source);
        Files.writeString(source.resolve("task.yaml"), "changed");
        assertThatThrownBy(() -> store.ensureStored(source, manifest)).isInstanceOf(ApiException.class);
        assertThat(rows).isEmpty();
        assertThat(target(manifest)).doesNotExist();
    }

    @Test void partiallyWrittenPhysicalTargetIsNeverRegistered() throws Exception {
        var manifest = manifests.build(source);
        Files.createDirectories(target(manifest));
        assertThatThrownBy(() -> store.ensureStored(source, manifest)).isInstanceOf(ApiException.class);
        assertThat(rows).isEmpty();
    }

    @Test void validOrphanFromRolledBackTransactionCanBeRegisteredAgain() {
        var manifest = manifests.build(source);
        var first = store.ensureStored(source, manifest);
        rows.clear();
        var second = store.ensureStored(source, manifest);
        assertThat(second.getStorageUri()).isEqualTo(first.getStorageUri());
        assertThat(rows).hasSize(1);
    }

    @Test void missingSnapshotFailsClosedInsteadOfFallingBackToSource() throws Exception {
        var artifact = store.ensureStored(source, manifests.build(source));
        var release = new TaskReleaseEntity(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "1.0.0", "v1", "digest", "{}");
        release.bindArtifact(artifact.getPackageDigest(), artifact.getId());
        Path snapshot = Path.of(artifact.getStorageUri());
        // Rename only this test's snapshot; the authored source remains available.
        Files.move(snapshot, snapshot.resolveSibling("missing-snapshot"));
        assertThatThrownBy(() -> store.snapshotPathOf(release)).isInstanceOf(IllegalStateException.class);
    }

    private Path target(TaskPackageManifestBuilder.PackageManifest manifest) {
        return directory.resolve("store").resolve(manifest.packageDigest().substring(0, 2)).resolve(manifest.packageDigest());
    }
}
