package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StudentProfileRepository extends JpaRepository<StudentProfileEntity, UUID> {

    Optional<StudentProfileEntity> findByMembershipId(UUID membershipId);

    Optional<StudentProfileEntity> findByTenantIdAndStudentNo(UUID tenantId, String studentNo);

    List<StudentProfileEntity> findByTenantId(UUID tenantId);
}
