package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MembershipRoleRepository extends JpaRepository<MembershipRoleEntity, UUID> {

    List<MembershipRoleEntity> findByMembershipId(UUID membershipId);
}
