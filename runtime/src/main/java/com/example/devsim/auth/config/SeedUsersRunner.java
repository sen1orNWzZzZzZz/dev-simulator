package com.example.devsim.auth.config;

import com.example.devsim.auth.infrastructure.AppUserEntity;
import com.example.devsim.auth.infrastructure.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Seeds the five dev accounts (docs §13.2 roles) on an empty user table.
 * Passwords come from DEVSIM_SEED_PASSWORD_* with documented dev-only defaults.
 */
@Component
@Profile("!cli")
public class SeedUsersRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedUsersRunner.class);

    private record Seed(String username, String role, String displayName, String envKey, String defaultPassword) {
    }

    private static final List<Seed> SEEDS = List.of(
            new Seed("student", "STUDENT", "学员 Student", "DEVSIM_SEED_PASSWORD_STUDENT", "student123"),
            new Seed("instructor", "INSTRUCTOR", "讲师 Instructor", "DEVSIM_SEED_PASSWORD_INSTRUCTOR", "instructor123"),
            new Seed("author", "TASK_AUTHOR", "任务作者 Author", "DEVSIM_SEED_PASSWORD_AUTHOR", "author123"),
            new Seed("reviewer", "TASK_REVIEWER", "审核员 Reviewer", "DEVSIM_SEED_PASSWORD_REVIEWER", "reviewer123"),
            new Seed("admin", "PLATFORM_ADMIN", "平台管理员 Admin", "DEVSIM_SEED_PASSWORD_ADMIN", "admin123"));

    private final AppUserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final com.example.devsim.tenant.application.TenantService tenantService;
    private final boolean seedEnabled;

    public SeedUsersRunner(AppUserRepository users, PasswordEncoder passwordEncoder,
                           com.example.devsim.tenant.application.TenantService tenantService,
                           @Value("${devsim.auth.seed-users:true}") boolean seedEnabled) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.tenantService = tenantService;
        this.seedEnabled = seedEnabled;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!seedEnabled) {
            log.info("Seed users disabled (devsim.auth.seed-users=false); no accounts seeded");
            return;
        }
        if (users.count() > 0) {
            return;
        }
        for (Seed seed : SEEDS) {
            String password = envOrDefault(seed.envKey(), seed.defaultPassword());
            AppUserEntity user = users.save(new AppUserEntity(UUID.randomUUID(), seed.username(),
                    passwordEncoder.encode(password), seed.role(), seed.displayName()));
            // ADR-003：每个用户必须拥有个人空间（种子用户在 Flyway 回填之后创建，须显式供给）
            tenantService.provisionPersonalWorkspace(user,
                    com.example.devsim.tenant.application.TenantService.mapLegacyRole(seed.role()));
        }
        log.warn("Seeded {} dev users with DEFAULT passwords (override via DEVSIM_SEED_PASSWORD_* env); "
                + "change before any shared deployment", SEEDS.size());
    }

    private static String envOrDefault(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }
}
