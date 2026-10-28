package com.example.devsim.verification.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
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

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes=VerificationJobStoreIntegrationTest.Config.class,properties="spring.main.web-application-type=none")
@Testcontainers(disabledWithoutDocker=true)
class VerificationJobStoreIntegrationTest {
    @Container static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:16-alpine");
    @DynamicPropertySource static void props(DynamicPropertyRegistry values) {
        values.add("spring.datasource.url",POSTGRES::getJdbcUrl);values.add("spring.datasource.username",POSTGRES::getUsername);values.add("spring.datasource.password",POSTGRES::getPassword);
    }
    @Configuration
    @EnableAutoConfiguration(exclude={HibernateJpaAutoConfiguration.class,JpaRepositoriesAutoConfiguration.class})
    @Import(VerificationJobStore.class)
    static class Config { @Bean ObjectMapper mapper() { return new ObjectMapper().findAndRegisterModules(); } }
    @Autowired JdbcTemplate jdbc;
    @Autowired VerificationJobStore store;
    UUID tenant,user,release;
    final String digest="a".repeat(64),suite="b".repeat(64),image="sha256:"+"c".repeat(64);

    @BeforeEach void setup() {
        // No unclaimed jobs may leak between independent queue tests.
        jdbc.update("update author_verification_job set status='CANCELLED' where status in ('QUEUED','RUNNING')");
        tenant=UUID.randomUUID();user=UUID.randomUUID();release=UUID.randomUUID();UUID definition=UUID.randomUUID();
        jdbc.update("insert into tenant(id,code,name,type) values (?,?,'Verification','EDUCATION')",tenant,"verify-"+tenant);
        jdbc.update("insert into app_user(id,username,password_hash,role) values (?,?,'x','TASK_AUTHOR')",user,"author-"+user);
        jdbc.update("insert into task_definition(id,tenant_id,task_key,title,status) values (?,?,?,'Verify','DRAFT')",definition,tenant,"verify-"+definition);
        jdbc.update("insert into task_release(id,tenant_id,task_definition_id,version,api_version,digest,definition_json,status) values (?,?,?,'1.0.0','v1',?,'{}','DRAFT')",release,tenant,definition,UUID.randomUUID().toString());
    }
    private UUID enqueue() {
        UUID id=UUID.randomUUID();store.insert(id,tenant,release,user,"author",UUID.randomUUID(),digest,suite,image);return id;
    }
    @Test void concurrentClaimsNeverExecuteOneJobTwice() throws Exception {
        UUID first=enqueue(),second=enqueue();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->store.claim(600));var b=pool.submit(()->store.claim(600));
            assertThat(java.util.Set.of(a.get(10,TimeUnit.SECONDS).id(),b.get(10,TimeUnit.SECONDS).id())).containsExactlyInAnyOrder(first,second);
        }
        assertThat(store.claim(600)).isNull();
    }
    @Test void cancellationFencesLateCaseReportsAndCompletion() {
        UUID id=enqueue();var job=store.claim(600);UUID resource=UUID.randomUUID();assertThat(store.register(job,"initial",0,resource)).isTrue();
        store.cancel(tenant,id);
        assertThat(store.live(job)).isFalse();assertThat(store.completeCase(job,"initial",0,"PASSED",Map.of())).isFalse();
        store.finish(job,"PASSED",null);
        assertThat(store.find(tenant,id).getFirst().status()).isEqualTo("CANCELLED");
        assertThat(store.cases(id).getFirst().status()).isEqualTo("CANCELLED");
    }
    @Test void expiredWorkerCannotPublishSuccessAndQueuedWorkSurvives() {
        UUID id=enqueue();var job=store.claim(600);store.register(job,"initial",0,UUID.randomUUID());
        jdbc.update("update author_verification_job set lease_until=now()-interval '1 second' where id=?",id);
        assertThat(store.expire()).isEqualTo(1);
        assertThat(store.completeCase(job,"initial",0,"PASSED",Map.of())).isFalse();store.finish(job,"PASSED",null);
        assertThat(store.find(tenant,id).getFirst().errorCode()).isEqualTo("LEASE_EXPIRED");
        UUID next=enqueue();assertThat(store.claim(600).id()).isEqualTo(next);
    }
    @Test void emptyIncompleteOrUncleanProofCannotUnlockPublication() {
        UUID id=enqueue();var job=store.claim(600);
        for(int i=0;i<12;i++) {
            UUID resource=UUID.randomUUID();assertThat(store.register(job,"sample",i,resource)).isTrue();
            assertThat(store.completeCase(job,"sample",i,"PASSED",Map.of("observedStatus","FAILED"))).isTrue();
            if(i!=11) store.cleaned(resource,true);
        }
        store.finish(job,"PASSED",null);
        assertThat(store.passed(tenant,release,digest,suite,12)).isNull();
        store.cleaned(store.cases(id).getLast().resourceId(),true);
        assertThat(store.passed(tenant,release,digest,suite,12)).isEqualTo(id);
        assertThat(store.passed(tenant,release,digest,suite,13)).isNull();
        assertThat(store.passed(tenant,release,"d".repeat(64),suite,12)).isNull();
        assertThat(store.passed(UUID.randomUUID(),release,digest,suite,12)).isNull();
    }
    @Test void completedJobWithZeroCasesIsNeverAProof() {
        enqueue();var job=store.claim(600);store.finish(job,"PASSED",null);
        assertThat(store.passed(tenant,release,digest,suite,12)).isNull();
    }
}
