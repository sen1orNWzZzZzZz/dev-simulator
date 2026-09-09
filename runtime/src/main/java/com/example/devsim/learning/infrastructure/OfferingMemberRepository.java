package com.example.devsim.learning.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OfferingMemberRepository extends JpaRepository<OfferingMemberEntity, UUID> {

    List<OfferingMemberEntity> findByTenantIdAndOfferingId(UUID tenantId, UUID offeringId);

    List<OfferingMemberEntity> findByTenantIdAndUserIdAndStatus(UUID tenantId, UUID userId, String status);

    Optional<OfferingMemberEntity> findByOfferingIdAndUserIdAndRole(UUID offeringId, UUID userId,
                                                                    String role);
}
