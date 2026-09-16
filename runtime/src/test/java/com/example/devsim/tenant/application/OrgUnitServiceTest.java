package com.example.devsim.tenant.application;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.tenant.infrastructure.OrganizationUnitEntity;
import com.example.devsim.tenant.infrastructure.OrganizationUnitRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 组织树（ADR-003 P3 / 设计文档 §5.5）：path 物化路径、移动子树重算、环拒绝、
 * 跨租户父节点拒绝。
 */
class OrgUnitServiceTest {

    private static final UUID TENANT_A = UUID.fromString("00000000-0000-0000-0000-00000000c001");
    private static final UUID TENANT_B = UUID.fromString("00000000-0000-0000-0000-00000000c002");

    private final OrganizationUnitRepository orgUnits = mock(OrganizationUnitRepository.class);
    private final Map<UUID, OrganizationUnitEntity> store = new HashMap<>();
    private final OrgUnitService service = new OrgUnitService(orgUnits, new PermissionService(),
            mock(AuditService.class));

    @BeforeEach
    void setUp() {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "admin-1", "STUDENT",
                TENANT_A, "school-a", "EDUCATION", UUID.randomUUID(),
                List.of("TENANT_ADMIN"), Set.of(PermissionService.ORG_MANAGE), Set.of("ORGANIZATION_MANAGEMENT")));
        when(orgUnits.save(any())).thenAnswer(inv -> {
            OrganizationUnitEntity u = inv.getArgument(0);
            store.put(u.getId(), u);
            return u;
        });
        when(orgUnits.findById(any())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.getArgument(0))));
        when(orgUnits.findByTenantIdOrderByPath(any())).thenAnswer(inv ->
                store.values().stream()
                        .filter(u -> u.getTenantId().equals(inv.getArgument(0)))
                        .sorted(java.util.Comparator.comparing(OrganizationUnitEntity::getPath))
                        .toList());
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void createComputesMaterializedPath() {
        var college = service.create("COLLEGE", "cs", "计算机学院", null, null, null);
        var major = service.create("MAJOR", "se", "软件工程", college.id(), null, null);
        var clazz = service.create("ADMINISTRATIVE_CLASS", "se2101", "软工2101", major.id(), null, null);

        assertThat(college.path()).isEqualTo("cs");
        assertThat(major.path()).isEqualTo("cs/se");
        assertThat(clazz.path()).isEqualTo("cs/se/se2101");
        assertThat(service.tree()).hasSize(3);
    }

    @Test
    void moveRecomputesWholeSubtree() {
        var college = service.create("COLLEGE", "cs", "计算机学院", null, null, null);
        var major = service.create("MAJOR", "se", "软件工程", college.id(), null, null);
        var clazz = service.create("ADMINISTRATIVE_CLASS", "se2101", "软工2101", major.id(), null, null);
        var otherCollege = service.create("COLLEGE", "ee", "电子学院", null, null, null);

        service.move(major.id(), otherCollege.id(), null);

        assertThat(store.get(major.id()).getPath()).isEqualTo("ee/se");
        assertThat(store.get(clazz.id()).getPath()).isEqualTo("ee/se/se2101");
    }

    @Test
    void moveIntoOwnSubtreeRejected() {
        var college = service.create("COLLEGE", "cs", "计算机学院", null, null, null);
        var major = service.create("MAJOR", "se", "软件工程", college.id(), null, null);

        assertThatThrownBy(() -> service.move(college.id(), major.id(), null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("ORG_MOVE_CYCLE"));
    }

    @Test
    void parentFromAnotherTenantRejected() {
        OrganizationUnitEntity foreign = new OrganizationUnitEntity(UUID.randomUUID(), TENANT_B,
                null, "DEPARTMENT", "rd", "研发部", "rd", 0);
        store.put(foreign.getId(), foreign);

        assertThatThrownBy(() -> service.create("MAJOR", "se", "软件工程", foreign.getId(), null, null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.code()).isEqualTo("ORG_PARENT_INVALID");
                });
    }

    @Test
    void requiresOrgManagePermission() {
        TenantContext.set(new TenantContext(UUID.randomUUID(), "student-1", "STUDENT",
                TENANT_A, "school-a", "EDUCATION", UUID.randomUUID(),
                List.of("LEARNER"), Set.of("TASK_LAUNCH"), Set.of()));

        assertThatThrownBy(() -> service.create("COLLEGE", "cs", "计算机学院", null, null, null))
                .isInstanceOfSatisfying(ApiException.class, e ->
                        assertThat(e.code()).isEqualTo("PERMISSION_DENIED"));
    }
}
