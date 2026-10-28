package com.example.devsim.verification.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
@Profile("!cli")
public class VerificationJobStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public VerificationJobStore(JdbcTemplate jdbc, ObjectMapper json) { this.jdbc = jdbc; this.json = json; }

    public record Job(UUID id, UUID tenantId, UUID releaseId, UUID requestedBy, String actor, UUID commandId,
                      String packageDigest, String suiteDigest, String imageId, String status, @com.fasterxml.jackson.annotation.JsonIgnore UUID token,
                      Instant deadline, String errorCode, Instant createdAt, Instant endedAt) {}
    public record CaseResult(String caseId, int repetition, UUID resourceId, String status, String cleanupStatus, JsonNode report) {}

    public List<Job> find(UUID tenantId, UUID id) {
        return query("select * from author_verification_job where tenant_id=? and id=?", tenantId, id);
    }
    public List<Job> list(UUID tenantId, UUID releaseId) {
        return query("select * from author_verification_job where tenant_id=? and release_id=? order by created_at desc limit 50", tenantId, releaseId);
    }
    public List<Job> command(UUID tenantId, UUID userId, UUID commandId) {
        return query("select * from author_verification_job where tenant_id=? and requested_by=? and command_id=?", tenantId, userId, commandId);
    }
    public void insert(UUID id, UUID tenant, UUID release, UUID user, String actor, UUID command, String digest, String suiteDigest, String image) {
        jdbc.update("""
                insert into author_verification_job(id,tenant_id,release_id,requested_by,actor,command_id,package_digest,suite_digest,image_id,engine_version,status)
                values (?,?,?,?,?,?,?,?,?,?,'QUEUED')
                """, id, tenant, release, user, actor, command, digest, suiteDigest, image, com.example.devsim.verification.application.VerificationProtocol.ENGINE_VERSION);
    }
    public int pending(UUID tenantId) {
        return jdbc.queryForObject("select count(*) from author_verification_job where tenant_id=? and status in ('QUEUED','RUNNING')", Integer.class, tenantId);
    }
    public void lock(String key) {
        jdbc.execute((java.sql.Connection connection) -> {
            try (var statement = connection.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
                statement.setString(1,key); statement.execute();
            }
            return null;
        });
    }

    @Transactional
    public Job claim(int maxSeconds) {
        List<Job> candidates = query("select * from author_verification_job where status='QUEUED' order by created_at,id for update skip locked limit 1");
        if (candidates.isEmpty()) return null;
        UUID id = candidates.getFirst().id();
        jdbc.update("""
                update author_verification_job set status='RUNNING',attempt_token=?,started_at=now(),
                    lease_until=now()+interval '90 seconds',deadline=now()+(? * interval '1 second') where id=? and status='QUEUED'
                """, UUID.randomUUID(), maxSeconds, id);
        return query("select * from author_verification_job where id=?", id).getFirst();
    }

    @Transactional
    public boolean live(Job job) {
        return jdbc.update("""
                update author_verification_job set lease_until=least(deadline,now()+interval '90 seconds')
                where id=? and status='RUNNING' and attempt_token=? and lease_until>now() and deadline>now()
                """, job.id(), job.token()) == 1;
    }

    @Transactional
    public boolean register(Job job, String caseId, int round, UUID resource) {
        return jdbc.update("""
                insert into author_verification_case(job_id,case_id,repetition,resource_id,attempt_token,status)
                select ?,?,?,?,?,'RUNNING' where exists(select 1 from author_verification_job
                    where id=? and attempt_token=? and status='RUNNING' and lease_until>now() and deadline>now())
                """, job.id(),caseId,round,resource,job.token(),job.id(),job.token()) == 1;
    }

    @Transactional
    public boolean completeCase(Job job, String caseId, int round, String status, Object report) {
        return jdbc.update("""
                update author_verification_case set status=?,report_json=cast(? as jsonb),ended_at=now()
                where job_id=? and case_id=? and repetition=? and attempt_token=?
                    and exists(select 1 from author_verification_job where id=? and status='RUNNING' and attempt_token=? and lease_until>now() and deadline>now())
                """, status, encode(report), job.id(),caseId,round,job.token(),job.id(),job.token()) == 1;
    }

    @Transactional
    public void finish(Job job, String status, String error) {
        jdbc.update("""
                update author_verification_job set status=?,error_code=?,ended_at=now(),lease_until=null
                where id=? and status='RUNNING' and attempt_token=? and lease_until>now() and deadline>now()
                """,status,error,job.id(),job.token());
    }

    @Transactional
    public void cancel(UUID tenant, UUID id) {
        jdbc.update("update author_verification_job set status='CANCELLED',ended_at=now(),lease_until=null where tenant_id=? and id=? and status in ('QUEUED','RUNNING')",tenant,id);
        jdbc.update("""
                update author_verification_case c set status='CANCELLED',ended_at=now() where c.job_id=? and c.status='RUNNING'
                and exists(select 1 from author_verification_job j where j.id=c.job_id and j.tenant_id=? and j.status='CANCELLED')
                """,id,tenant);
    }

    @Transactional
    public int expire() {
        int expired = jdbc.update("""
                update author_verification_job set status='ERROR',error_code='LEASE_EXPIRED',ended_at=now(),lease_until=null
                where status='RUNNING' and (lease_until<now() or deadline<now())
                """);
        jdbc.update("""
                update author_verification_case c set status='ERROR',ended_at=now() where c.status='RUNNING'
                and exists(select 1 from author_verification_job j where j.id=c.job_id and j.status in ('ERROR','CANCELLED'))
                """);
        return expired;
    }

    public List<UUID> resourcesToClean() {
        return jdbc.queryForList("""
                select c.resource_id from author_verification_case c join author_verification_job j on j.id=c.job_id
                where j.status not in ('QUEUED','RUNNING') and (c.cleanup_status<>'CLEANED' or j.ended_at>now()-interval '10 minutes')
                order by c.cleanup_status desc,c.cleanup_checked_at nulls first,c.created_at limit 200
                """,UUID.class);
    }
    public void cleaned(UUID resource, boolean success) {
        jdbc.update("update author_verification_case set cleanup_status=?,cleanup_checked_at=now() where resource_id=?",success?"CLEANED":"RETRY",resource);
    }
    public List<CaseResult> cases(UUID jobId) {
        return jdbc.query("select * from author_verification_case where job_id=? order by case_id,repetition", (row,n) ->
                new CaseResult(row.getString("case_id"),row.getInt("repetition"),row.getObject("resource_id",UUID.class),row.getString("status"),row.getString("cleanup_status"),decode(row.getString("report_json"))),jobId);
    }
    public UUID passed(UUID tenantId, UUID releaseId, String digest, String suiteDigest, int expectedCases) {
        var rows=jdbc.queryForList("""
                select id from author_verification_job j where tenant_id=? and release_id=? and package_digest=? and suite_digest=?
                and status='PASSED' and engine_version=?
                and (select count(*) from author_verification_case c where c.job_id=j.id)=?
                and not exists(select 1 from author_verification_case c where c.job_id=j.id and (c.status<>'PASSED' or c.cleanup_status<>'CLEANED'))
                order by ended_at desc,id limit 1
                """,UUID.class,tenantId,releaseId,digest,suiteDigest,com.example.devsim.verification.application.VerificationProtocol.ENGINE_VERSION,expectedCases);
        return rows.isEmpty()?null:rows.getFirst();
    }

    private List<Job> query(String sql,Object... args) {
        return jdbc.query(sql,(row,n) -> new Job(row.getObject("id",UUID.class),row.getObject("tenant_id",UUID.class),row.getObject("release_id",UUID.class),
                row.getObject("requested_by",UUID.class),row.getString("actor"),row.getObject("command_id",UUID.class),row.getString("package_digest"),
                row.getString("suite_digest"),row.getString("image_id"),row.getString("status"),row.getObject("attempt_token",UUID.class),
                at(row.getTimestamp("deadline")),row.getString("error_code"),at(row.getTimestamp("created_at")),at(row.getTimestamp("ended_at"))),args);
    }
    private static Instant at(Timestamp value) { return value==null?null:value.toInstant(); }
    private String encode(Object value) { try { return json.writeValueAsString(value); } catch (Exception error) { throw new IllegalStateException(error); } }
    private JsonNode decode(String value) { try { return value==null?null:json.readTree(value); } catch (Exception error) { throw new IllegalStateException(error); } }
}
