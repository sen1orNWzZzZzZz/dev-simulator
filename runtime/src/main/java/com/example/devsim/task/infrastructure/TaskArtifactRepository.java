package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TaskArtifactRepository extends JpaRepository<TaskArtifactEntity, UUID> {

    Optional<TaskArtifactEntity> findByPackageDigest(String packageDigest);

    @Modifying
    @Query(value = """
            insert into task_artifact (id, package_digest, storage_uri, manifest_json, size_bytes)
            values (:id, :digest, :uri, cast(:manifest as jsonb), :size)
            on conflict (package_digest) do nothing
            """, nativeQuery = true)
    int registerIfAbsent(@Param("id") UUID id, @Param("digest") String digest,
                         @Param("uri") String uri, @Param("manifest") String manifest,
                         @Param("size") long size);
}
