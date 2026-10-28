package com.example.devsim.studio.infrastructure;

import com.example.devsim.shared.error.ApiException;
import com.example.devsim.studio.domain.StudioDraft;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(classes = StudioDraftStoreIntegrationTest.Config.class, properties = "spring.main.web-application-type=none")
@Testcontainers(disabledWithoutDocker = true)
class StudioDraftStoreIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url", POSTGRES::getJdbcUrl); values.add("spring.datasource.username", POSTGRES::getUsername); values.add("spring.datasource.password", POSTGRES::getPassword);
    }
    @Configuration
    @EnableAutoConfiguration(exclude = {HibernateJpaAutoConfiguration.class, JpaRepositoriesAutoConfiguration.class})
    @Import(StudioDraftStore.class)
    static class Config { @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); } }
    @Autowired JdbcTemplate jdbc;
    @Autowired StudioDraftStore store;

    @Test void concurrentCreatesAndUpdatesHaveOneWinnerAndRespectTenantAndOwnerBoundaries() throws Exception {
        UUID tenant = UUID.randomUUID(), owner = UUID.randomUUID(), other = UUID.randomUUID();
        jdbc.update("INSERT INTO tenant(id,code,name,type) VALUES(?,?,'Studio','EDUCATION')", tenant, "studio-" + tenant);
        for (UUID user : List.of(owner, other)) jdbc.update("INSERT INTO app_user(id,username,password_hash,role) VALUES(?,?,'x','TASK_AUTHOR')", user, "author-" + user);
        var draft = new StudioDraft("devsim.studio/v1", "sample", "Sample", "sample", "1.0.0", "Sample", "python", List.of(), List.of(), new StudioDraft.Checks(true, false, false), "now", null, null);
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Boolean> create = () -> { try { store.save(tenant, owner, draft, 0); return true; } catch (ApiException conflict) { assertThat(conflict.code()).isEqualTo("STUDIO_REVISION_CONFLICT"); return false; } };
            var a = pool.submit(create); var b = pool.submit(create);
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
            Callable<Boolean> update = () -> { try { store.save(tenant, owner, draft, 1); return true; } catch (ApiException conflict) { return false; } };
            a = pool.submit(update); b = pool.submit(update);
            assertThat(List.of(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS))).containsExactlyInAnyOrder(true, false);
        }
        assertThat(store.get(tenant, owner, "sample").revision()).isEqualTo(2);
        assertThat(store.list(tenant, other)).isEmpty();
        assertThatThrownBy(() -> store.get(UUID.randomUUID(), owner, "sample")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> store.delete(tenant, owner, "sample", 1)).isInstanceOf(ApiException.class);
        store.delete(tenant, owner, "sample", 2);
        assertThat(store.list(tenant, owner)).isEmpty();
    }
}
