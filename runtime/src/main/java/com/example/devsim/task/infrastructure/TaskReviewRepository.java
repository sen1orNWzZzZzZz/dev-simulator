package com.example.devsim.task.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TaskReviewRepository extends JpaRepository<TaskReviewEntity, UUID> {

    List<TaskReviewEntity> findByReleaseIdOrderByCreatedAtAsc(UUID releaseId);
}
