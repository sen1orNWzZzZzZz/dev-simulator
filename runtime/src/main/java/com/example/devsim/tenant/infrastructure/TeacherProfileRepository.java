package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TeacherProfileRepository extends JpaRepository<TeacherProfileEntity, UUID> {

    Optional<TeacherProfileEntity> findByMembershipId(UUID membershipId);

    Optional<TeacherProfileEntity> findByTenantIdAndTeacherNo(UUID tenantId, String teacherNo);

    List<TeacherProfileEntity> findByTenantId(UUID tenantId);
}
