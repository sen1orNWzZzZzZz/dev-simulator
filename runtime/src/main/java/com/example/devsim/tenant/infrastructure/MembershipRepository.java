package com.example.devsim.tenant.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MembershipRepository extends JpaRepository<MembershipEntity, UUID> {

    Optional<MembershipEntity> findByTenantIdAndUserId(UUID tenantId, UUID userId);

    /** 登录后工作空间列表：用户的全部有效成员关系。 */
    List<MembershipEntity> findByUserIdAndStatus(UUID userId, String status);

    List<MembershipEntity> findByTenantId(UUID tenantId);

    /** 邀请接受（ADR-003 P3）：令牌一次性，接受后置空。 */
    Optional<MembershipEntity> findByInviteToken(String inviteToken);
}
