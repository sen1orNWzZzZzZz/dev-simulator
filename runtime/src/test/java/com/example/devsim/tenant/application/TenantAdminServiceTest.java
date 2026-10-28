package com.example.devsim.tenant.application;

import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.MembershipEntity;
import com.example.devsim.tenant.infrastructure.MembershipRepository;
import com.example.devsim.tenant.infrastructure.TenantCapabilityRepository;
import com.example.devsim.tenant.infrastructure.TenantEntity;
import com.example.devsim.tenant.infrastructure.TenantRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TenantAdminServiceTest {

    private final UUID creatorId = UUID.randomUUID();
    private final TenantRepository tenants = mock(TenantRepository.class);
    private final MembershipRepository memberships = mock(MembershipRepository.class);
    private final TenantCapabilityRepository capabilities = mock(TenantCapabilityRepository.class);
    private final TenantService tenantService = mock(TenantService.class);
    private TenantAdminService service;

    @BeforeEach
    void setUp() {
        service = new TenantAdminService(tenants, memberships, capabilities,
                mock(AppUserRepository.class), tenantService, new PermissionService(),
                mock(AuditService.class), mock(PasswordEncoder.class), mock(RoleGrantPolicy.class));
        asCaller("PLATFORM_ADMIN");
        when(tenants.findByCode("school-a")).thenReturn(Optional.empty());
        when(tenants.save(any(TenantEntity.class))).thenAnswer(call -> call.getArgument(0));
        when(memberships.save(any(MembershipEntity.class))).thenAnswer(call -> call.getArgument(0));
    }

    @AfterEach
    void clearContext() {
        TenantContext.clear();
    }

    @Test
    void newWorkspaceHasAnActiveOwnerWhoCanEnterIt() {
        var result = service.createTenant("school-a", "School A", "EDUCATION", null);

        var tenant = ArgumentCaptor.forClass(TenantEntity.class);
        verify(tenants).save(tenant.capture());
        assertThat(tenant.getValue().getOwnerUserId()).isEqualTo(creatorId);
        var membership = ArgumentCaptor.forClass(MembershipEntity.class);
        verify(memberships).save(membership.capture());
        assertThat(membership.getValue().getTenantId()).isEqualTo(result.tenantId());
        assertThat(membership.getValue().getUserId()).isEqualTo(creatorId);
        assertThat(membership.getValue().getStatus()).isEqualTo("ACTIVE");
        verify(tenantService).grantIfMissing(membership.getValue().getId(), "TENANT_OWNER", creatorId);
    }

    @Test
    void tenantAdminCannotCreateAnotherTenant() {
        asCaller("STUDENT");

        assertThatThrownBy(() -> service.createTenant("school-a", "School A", "EDUCATION", null))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.code()).isEqualTo("PERMISSION_DENIED"));
        verifyNoInteractions(tenants, memberships, capabilities, tenantService);
    }

    @Test
    void duplicateCodeDoesNotCreateAnOwnerOrCapabilities() {
        when(tenants.findByCode("school-a")).thenReturn(Optional.of(
                new TenantEntity(UUID.randomUUID(), "school-a", "Existing", "EDUCATION", creatorId)));

        assertThatThrownBy(() -> service.createTenant("school-a", "School A", "EDUCATION", null))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.code()).isEqualTo("TENANT_CODE_TAKEN"));
        verifyNoInteractions(memberships, capabilities, tenantService);
    }

    private void asCaller(String platformRole) {
        TenantContext.set(new TenantContext(creatorId, "admin", platformRole, UUID.randomUUID(),
                "personal-admin", "PERSONAL", UUID.randomUUID(), List.of("TENANT_ADMIN"),
                Set.of(PermissionService.MEMBER_MANAGE), Set.of()));
    }
}
