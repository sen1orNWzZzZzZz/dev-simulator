package com.example.devsim.course.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CourseReleaseRepository extends JpaRepository<CourseReleaseEntity, UUID> {
    Optional<CourseReleaseEntity> findByTenantIdAndCourseKeyAndVersion(UUID tenantId, String courseKey, String version);
    Optional<CourseReleaseEntity> findByTenantIdAndId(UUID tenantId, UUID id);
    List<CourseReleaseEntity> findByTenantIdOrderByCreatedAtDesc(UUID tenantId);
}
