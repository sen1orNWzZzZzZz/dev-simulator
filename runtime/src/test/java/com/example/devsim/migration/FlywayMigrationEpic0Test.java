package com.example.devsim.migration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Epic 0：V13/V14/V15/V16 migration 真库校验（Testcontainers + Flyway 全量迁移）。
 * 本机无 Docker 时整体跳过；CI 必须运行。
 * 覆盖：唯一约束 uk_task_release_package（租户隔离）、uk_submission_instance（一实例一 Attempt）、
 * assignment 不变量 CHECK（max_score>0 / attempt_limit>=1 / 时间序）、failed_attempt_count 默认与回填列存在、
 * V16 平台公共 Release 跨租户可绑定（release_id 仅普通 FK，可见性由服务层强制）。
 */
@SpringBootTest(classes = {DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class})
@Testcontainers(disabledWithoutDocker = true)
class FlywayMigrationEpic0Test {

    @Container
    @SuppressWarnings("resource") // Testcontainers 生命周期由 JUnit 扩展管理
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("devsim_migration_test");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.flyway.clean-disabled", () -> "true");
    }

    private static final UUID TENANT_A = UUID.randomUUID();
    private static final UUID TENANT_B = UUID.randomUUID();
    private static final AtomicInteger RELEASE_VERSIONS = new AtomicInteger();
    private static UUID STUDENT;  // app_user.id（submission.user_id 外键目标）

    private static void ensureTenantsAndUser(DataSource ds) throws Exception {
        if (STUDENT != null) {
            return;
        }
        try (Connection c = ds.getConnection()) {
            for (UUID tenantId : new UUID[]{TENANT_A, TENANT_B}) {
                try (PreparedStatement ps = c.prepareStatement(
                        "insert into tenant (id, code, name, type) values (?, ?, 'T', 'EDUCATION')")) {
                    ps.setObject(1, tenantId);
                    ps.setString(2, "tenant-" + tenantId);
                    ps.executeUpdate();
                }
            }
            STUDENT = UUID.randomUUID();
            try (PreparedStatement ps = c.prepareStatement(
                    "insert into app_user (id, username, password_hash, role)"
                            + " values (?, ?, 'x', 'STUDENT')")) {
                ps.setObject(1, STUDENT);
                ps.setString(2, "student-" + STUDENT);
                ps.executeUpdate();
            }
        }
    }

    @Test
    void samePackageDigestAllowedAcrossTenantsButUniqueWithinOne(@Autowired DataSource ds) throws Exception {
        ensureTenantsAndUser(ds);
        try (Connection c = ds.getConnection()) {
            UUID defId = UUID.randomUUID();
            insertTaskDefinition(c, defId, TENANT_A);
            UUID releaseA1 = insertRelease(c, defId, TENANT_A, "digest-shared", null);
            // 同租户 + 同 package_digest → 唯一冲突
            assertThatThrownBy(() -> insertRelease(c, defId, TENANT_A, "digest-shared", null))
                    .hasMessageContaining("uk_task_release_package");
            // 不同租户 + 同 package_digest → 允许（BE-003：跨租户各自拥有 release）
            insertTaskDefinition(c, UUID.randomUUID(), TENANT_B);
            UUID releaseB = insertRelease(c, defIdOf(c, TENANT_B), TENANT_B, "digest-shared", null);
            assertThat(releaseB).isNotEqualTo(releaseA1);
        }
    }

    @Test
    void oneInstanceBindsOnlyOneSubmission(@Autowired DataSource ds) throws Exception {
        ensureTenantsAndUser(ds);
        try (Connection c = ds.getConnection()) {
            UUID defId = UUID.randomUUID();
            insertTaskDefinition(c, defId, TENANT_A);
            UUID releaseId = insertRelease(c, defId, TENANT_A, "digest-sub", null);
            UUID instanceId = insertInstance(c, releaseId, TENANT_A, "student-1");
            UUID programId = insertProgram(c, TENANT_A);
            UUID offeringId = insertOffering(c, TENANT_A, programId);
            UUID assignmentId = insertAssignment(c, TENANT_A, offeringId, releaseId);

            insertSubmission(c, TENANT_A, assignmentId, STUDENT, instanceId);
            // Use a different assignment so the assignment/user key cannot mask the instance constraint.
            UUID secondAssignment = insertAssignment(c, TENANT_A, offeringId, releaseId);
            assertThatThrownBy(() ->
                    insertSubmission(c, TENANT_A, secondAssignment, STUDENT, instanceId))
                    .hasMessageContaining("uk_submission_instance");
        }
    }

    @Test
    void assignmentInvariantsEnforced(@Autowired DataSource ds) throws Exception {
        ensureTenantsAndUser(ds);
        try (Connection c = ds.getConnection()) {
            UUID defId = UUID.randomUUID();
            insertTaskDefinition(c, defId, TENANT_A);
            UUID releaseId = insertRelease(c, defId, TENANT_A, "digest-inv", null);
            UUID programId = insertProgram(c, TENANT_A);
            UUID offeringId = insertOffering(c, TENANT_A, programId);

            // max_score 必须 > 0
            assertThatThrownBy(() -> insertAssignmentRaw(c, TENANT_A, offeringId, releaseId,
                    0, 1, null, null, null))
                    .hasMessageContaining("ck_assignment_max_score");
            // attempt_limit 必须 >= 1
            assertThatThrownBy(() -> insertAssignmentRaw(c, TENANT_A, offeringId, releaseId,
                    100, 0, null, null, null))
                    .hasMessageContaining("ck_assignment_attempt_limit");
            // dueAt 不得早于 availableAt
            assertThatThrownBy(() -> insertAssignmentRaw(c, TENANT_A, offeringId, releaseId,
                    100, 1, "2026-09-20 00:00:00+00", "2026-09-10 00:00:00+00", null))
                    .hasMessageContaining("ck_assignment_time_order");
            // lateUntil 不得早于 dueAt
            assertThatThrownBy(() -> insertAssignmentRaw(c, TENANT_A, offeringId, releaseId,
                    100, 1, null, "2026-09-20 00:00:00+00", "2026-09-15 00:00:00+00"))
                    .hasMessageContaining("ck_assignment_late_order");
            // 合法组合通过（BigDecimal 满分语义：100.00 合法）
            insertAssignmentRaw(c, TENANT_A, offeringId, releaseId,
                    100, 2, "2026-09-10 00:00:00+00", "2026-09-20 00:00:00+00",
                    "2026-09-25 00:00:00+00");
        }
    }

    /**
     * V16 评审整改：平台租户的公共 Release 可被其他租户的作业绑定——
     * release_id 只保留普通 FK（引用完整性），跨作用域可见性由服务层强制。
     */
    @Test
    void assignmentCanBindPlatformReleaseAcrossTenants(@Autowired DataSource ds) throws Exception {
        ensureTenantsAndUser(ds);
        try (Connection c = ds.getConnection()) {
            // 平台租户（V9 播种 code='platform'）
            UUID platformTenant;
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("select id from tenant where code = 'platform'")) {
                assertThat(rs.next()).as("platform tenant seeded by V9").isTrue();
                platformTenant = (UUID) rs.getObject(1);
            }
            UUID platformDef = UUID.randomUUID();
            insertTaskDefinition(c, platformDef, platformTenant);
            UUID platformRelease = insertRelease(c, platformDef, platformTenant, "digest-platform", null);

            // 租户 A 的作业绑定平台 release：V16 之前被 fk_assignment_release_tenant 拒绝
            UUID programId = insertProgram(c, TENANT_A);
            UUID offeringId = insertOffering(c, TENANT_A, programId);
            UUID assignmentId = insertAssignment(c, TENANT_A, offeringId, platformRelease);
            assertThat(assignmentId).isNotNull();
        }
    }

    @Test
    void failedAttemptCountColumnDefaultsToZero(@Autowired DataSource ds) throws Exception {
        ensureTenantsAndUser(ds);
        try (Connection c = ds.getConnection()) {
            UUID defId = UUID.randomUUID();
            insertTaskDefinition(c, defId, TENANT_A);
            UUID releaseId = insertRelease(c, defId, TENANT_A, "digest-fac", null);
            UUID instanceId = insertInstance(c, releaseId, TENANT_A, "student-1");
            try (PreparedStatement ps = c.prepareStatement(
                    "insert into step_instance (id, tenant_id, task_instance_id, step_key, status)"
                            + " values (?, ?, ?, ?, 'AVAILABLE')")) {
                ps.setObject(1, UUID.randomUUID());
                ps.setObject(2, TENANT_A);
                ps.setObject(3, instanceId);
                ps.setString(4, "step-1");
                ps.executeUpdate();
            }
            try (Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery(
                         "select attempt_count, failed_attempt_count from step_instance"
                                 + " where task_instance_id = '" + instanceId + "'")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getInt("attempt_count")).isZero();
                assertThat(rs.getInt("failed_attempt_count")).isZero();
            }
        }
    }

    // ---------- 最小插入辅助（只填 NOT NULL 列，约束交给 DB 验证） ----------

    private static UUID defIdOf(Connection c, UUID tenantId) throws Exception {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery(
                     "select id from task_definition where tenant_id = '" + tenantId + "' limit 1")) {
            rs.next();
            return (UUID) rs.getObject(1);
        }
    }

    private static void insertTaskDefinition(Connection c, UUID id, UUID tenantId) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "insert into task_definition (id, tenant_id, task_key, title, status, package_dir)"
                        + " values (?, ?, ?, 't', 'ACTIVE', ?)")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setString(3, "key-" + id);
            ps.setString(4, "/pkg/" + id);
            ps.executeUpdate();
        }
    }

    private static UUID insertRelease(Connection c, UUID defId, UUID tenantId,
                                      String packageDigest, UUID artifactId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement(
                "insert into task_release (id, tenant_id, task_definition_id, version, api_version,"
                        + " digest, definition_json, status, package_digest, artifact_id)"
                        + " values (?, ?, ?, ?, 'simulator.dev/v1alpha1', ?, '{}'::jsonb,"
                        + " 'DRAFT', ?, ?)")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setObject(3, defId);
            // Distinct versions ensure the digest test cannot fail on uk_task_release_version instead.
            ps.setString(4, "1.0." + RELEASE_VERSIONS.incrementAndGet());
            ps.setString(5, "legacy-" + id);
            ps.setString(6, packageDigest);
            ps.setObject(7, artifactId);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertInstance(Connection c, UUID releaseId, UUID tenantId,
                                       String userId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement(
                "insert into task_instance (id, tenant_id, user_id, release_id, status)"
                        + " values (?, ?, ?, ?, 'RUNNING')")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setString(3, userId);
            ps.setObject(4, releaseId);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertProgram(Connection c, UUID tenantId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement(
                "insert into learning_program (id, tenant_id, code, name) values (?, ?, ?, 'P')")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setString(3, "PROG-" + id);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertOffering(Connection c, UUID tenantId, UUID programId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement(
                "insert into offering (id, tenant_id, program_id, code, name, status)"
                        + " values (?, ?, ?, ?, 'O', 'OPEN')")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setObject(3, programId);
            ps.setString(4, "code-" + id);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertAssignment(Connection c, UUID tenantId, UUID offeringId,
                                         UUID releaseId) throws Exception {
        return insertAssignmentRaw(c, tenantId, offeringId, releaseId, 100, 1, null, null, null);
    }

    private static UUID insertAssignmentRaw(Connection c, UUID tenantId, UUID offeringId, UUID releaseId,
                                            int maxScore, int attemptLimit,
                                            String availableAt, String dueAt,
                                            String lateUntil) throws Exception {
        UUID id = UUID.randomUUID();
        String sql = "insert into assignment (id, tenant_id, offering_id, title, release_id,"
                + " max_score, attempt_limit, available_at, due_at, late_until, status)"
                + " values (?, ?, ?, 'A', ?, ?, ?, "
                + (availableAt == null ? "null" : "'" + availableAt + "'::timestamptz") + ", "
                + (dueAt == null ? "null" : "'" + dueAt + "'::timestamptz") + ", "
                + (lateUntil == null ? "null" : "'" + lateUntil + "'::timestamptz")
                + ", 'PUBLISHED')";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setObject(3, offeringId);
            ps.setObject(4, releaseId);
            ps.setInt(5, maxScore);
            ps.setInt(6, attemptLimit);
            ps.executeUpdate();
        }
        return id;
    }

    private static UUID insertSubmission(Connection c, UUID tenantId, UUID assignmentId,
                                         UUID userId, UUID instanceId) throws Exception {
        UUID id = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement(
                "insert into submission (id, tenant_id, assignment_id, user_id, status, task_instance_id)"
                        + " values (?, ?, ?, ?, 'IN_PROGRESS', ?)")) {
            ps.setObject(1, id);
            ps.setObject(2, tenantId);
            ps.setObject(3, assignmentId);
            ps.setObject(4, userId);
            ps.setObject(5, instanceId);
            ps.executeUpdate();
        }
        return id;
    }
}
