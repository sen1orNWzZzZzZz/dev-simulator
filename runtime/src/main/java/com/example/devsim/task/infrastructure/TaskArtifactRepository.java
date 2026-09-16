package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TaskArtifactRepository extends JpaRepository<TaskArtifactEntity, UUID> {

    Optional<TaskArtifactEntity> findByPackageDigest(String packageDigest);
}
