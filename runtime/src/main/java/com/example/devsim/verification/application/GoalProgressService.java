package com.example.devsim.verification.application;

import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.shared.error.ApiException;
import com.example.devsim.task.application.ReleaseArtifactStore;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.TenantContext;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.*;

@Service
@Profile("!cli")
public class GoalProgressService {
    private final TaskInstanceRepository instances;
    private final TaskReleaseRepository releases;
    private final ReleaseArtifactStore artifacts;
    private final JdbcTemplate jdbc;
    public GoalProgressService(TaskInstanceRepository instances,TaskReleaseRepository releases,ReleaseArtifactStore artifacts,JdbcTemplate jdbc) {
        this.instances=instances;this.releases=releases;this.artifacts=artifacts;this.jdbc=jdbc;
    }

    public List<GoalView> get(UUID instanceId) throws IOException {
        var context=TenantContext.require();
        var instance=instances.findById(instanceId).filter(row -> context.tenantId().equals(row.getTenantId()) && context.username().equals(row.getUserId()))
                .orElseThrow(() -> ApiException.notFound("TASK_STATE_NOT_FOUND","Instance not found"));
        var root=artifacts.snapshotPathOf(releases.findById(instance.getReleaseId()).orElseThrow());
        if(root==null || !VerificationProtocol.exists(root)) return List.of();
        Map<String,CheckLink> latest=new HashMap<>();
        jdbc.query("""
                select distinct on(check_key) check_key,id,status,ended_at from check_execution
                where task_instance_id=? and tenant_id=? order by check_key,started_at desc,id desc
                """, (org.springframework.jdbc.core.RowCallbackHandler) row -> latest.put(row.getString("check_key"),new CheckLink(row.getString("check_key"),row.getObject("id",UUID.class),row.getString("status"),row.getTimestamp("ended_at")==null?null:row.getTimestamp("ended_at").toInstant())),instanceId,context.tenantId());
        return VerificationProtocol.readPlan(root).goals().stream().map(goal -> {
            var checks=goal.checks().stream().map(key -> latest.getOrDefault(key,new CheckLink(key,null,"NOT_EVALUATED",null))).toList();
            String status=checks.stream().anyMatch(check -> Set.of("ERROR","TIMEOUT","CANCELLED").contains(check.status()))?"INDETERMINATE":
                    checks.stream().anyMatch(check -> "FAILED".equals(check.status()))?"FAILED":
                    checks.stream().allMatch(check -> "PASSED".equals(check.status()))?"PASSED":"PENDING";
            return new GoalView(goal.id(),goal.title(),goal.level(),goal.required(),status,checks);
        }).toList();
    }
    public record CheckLink(String checkId,UUID executionId,String status,Instant endedAt) {}
    public record GoalView(String id,String title,String level,boolean required,String status,List<CheckLink> checks) {}
}
