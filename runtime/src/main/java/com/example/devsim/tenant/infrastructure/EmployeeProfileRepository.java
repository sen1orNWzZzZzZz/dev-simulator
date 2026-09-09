package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EmployeeProfileRepository extends JpaRepository<EmployeeProfileEntity, UUID> {

    Optional<EmployeeProfileEntity> findByMembershipId(UUID membershipId);

    Optional<EmployeeProfileEntity> findByTenantIdAndEmployeeNo(UUID tenantId, String employeeNo);

    List<EmployeeProfileEntity> findByTenantId(UUID tenantId);
}
