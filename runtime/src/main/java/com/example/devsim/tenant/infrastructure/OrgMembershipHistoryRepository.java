package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OrgMembershipHistoryRepository extends JpaRepository<OrgMembershipHistoryEntity, UUID> {

    List<OrgMembershipHistoryEntity> findByTenantIdAndMembershipIdOrderByEffectiveFromDesc(
            UUID tenantId, UUID membershipId);

    List<OrgMembershipHistoryEntity> findByMembershipIdAndFieldAndEffectiveToIsNull(
            UUID membershipId, String field);
}
