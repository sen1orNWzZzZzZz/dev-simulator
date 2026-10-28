package com.example.devsim.course.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface CourseLessonRepository extends JpaRepository<CourseLessonEntity, UUID> {
    List<CourseLessonEntity> findByTenantIdAndCourseReleaseIdOrderByLessonOrder(UUID tenantId, UUID courseReleaseId);
}
