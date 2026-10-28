package com.example.devsim.verification.application;

import com.example.devsim.auth.infrastructure.AppUserRepository;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.checker.domain.ConditionEvaluator;
import com.example.devsim.runtime.application.checks.ValidationExecutor;
import com.example.devsim.runtime.application.checks.ValidationPlan;
import com.example.devsim.runtime.application.checks.ValidationPlanCompiler;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.task.application.TaskPackageManifestBuilder;
import com.example.devsim.task.application.TaskYamlLoader;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.task.infrastructure.TaskReleaseRepository;
import com.example.devsim.tenant.application.PermissionService;
import com.example.devsim.tenant.application.TenantContext;
import com.example.devsim.tenant.application.TenantService;
import com.example.devsim.verification.domain.AuthorSuite;
import com.example.devsim.verification.infrastructure.AuthorSuiteSandbox;
import com.example.devsim.verification.infrastructure.VerificationJobStore;
import com.example.devsim.verification.infrastructure.VerificationJobStore.Job;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;

/** Short claim/result transactions surround bounded Docker work; tokens fence cancellation and lost leases. */
@Component
@Profile("!cli")
public class AuthorSuiteWorker {
    private static final Logger log=LoggerFactory.getLogger(AuthorSuiteWorker.class);
    private final VerificationJobStore store;
    private final AuthorVerificationService authoring;
    private final TaskReleaseRepository releases;
    private final TaskYamlLoader loader;
    private final ValidationPlanCompiler plans;
    private final ValidationExecutor executor;
    private final AuthorSuiteSandbox sandboxes;
    private final TenantService tenants;
    private final AppUserRepository users;
    private final PermissionService permissions;
    private final ExecutorService pool;
    private final Semaphore slots;
    private final boolean enabled;
    private final int maxSeconds;

    public AuthorSuiteWorker(VerificationJobStore store,AuthorVerificationService authoring,TaskReleaseRepository releases,
                             TaskYamlLoader loader,ValidationPlanCompiler plans,ValidationExecutor executor,AuthorSuiteSandbox sandboxes,
                             TenantService tenants,AppUserRepository users,PermissionService permissions,
                             @Value("${devsim.verification.workers:2}") int concurrency,
                             @Value("${devsim.verification.enabled:true}") boolean enabled,
                             @Value("${devsim.verification.max-job-seconds:600}") int maxSeconds) {
        if(concurrency<1 || concurrency>8 || maxSeconds<60 || maxSeconds>1800) throw new IllegalArgumentException("Invalid verification worker limits");
        this.store=store;this.authoring=authoring;this.releases=releases;this.loader=loader;this.plans=plans;this.executor=executor;
        this.sandboxes=sandboxes;this.tenants=tenants;this.users=users;this.permissions=permissions;this.enabled=enabled;this.maxSeconds=maxSeconds;
        this.slots=new Semaphore(concurrency);
        this.pool=Executors.newFixedThreadPool(concurrency,runnable -> { Thread thread=new Thread(runnable,"author-suite-worker");thread.setDaemon(true);return thread; });
    }

    @Scheduled(fixedDelayString="${devsim.verification.poll-ms:1000}")
    public void dispatch() {
        if(!enabled) return;
        while(slots.tryAcquire()) {
            Job job;
            try { job=store.claim(maxSeconds); }
            catch(RuntimeException error) { slots.release(); throw error; }
            if(job==null) { slots.release();return; }
            try { pool.submit(() -> { try { run(job); } finally { slots.release(); } }); }
            catch(RuntimeException rejected) { store.finish(job,"ERROR","WORKER_SHUTDOWN");slots.release(); }
        }
    }

    public void run(Job job) {
        try {
            var user=users.findById(job.requestedBy()).filter(row -> !row.isDisabled()).orElseThrow(() -> new IllegalStateException("REQUESTER_DISABLED"));
            TenantContext.set(tenants.resolveContext(user,job.tenantId()));
            permissions.require(PermissionService.TASK_AUTHOR); permissions.requireAnyCapability("AUTHOR_TEST_EXECUTION");
            var release=releases.findById(job.releaseId()).filter(row -> row.getTenantId().equals(job.tenantId()) && job.packageDigest().equals(row.getPackageDigest())).orElseThrow(() -> new IllegalStateException("ARTIFACT_CHANGED"));
            var root=authoring.requiredSnapshot(release);
            if(!job.suiteDigest().equals(TaskPackageManifestBuilder.sha256(root.resolve(VerificationProtocol.SUITE)))) throw new IllegalStateException("SUITE_CHANGED");
            var suite=VerificationProtocol.readSuite(root);
            var definition=loader.bindFromJson(release.getDefinitionJson());
            if(!job.imageId().equals(definition.environment().sandbox().image())) throw new IllegalStateException("IMAGE_CHANGED");
            Map<String,String> fingerprints=new HashMap<>();
            boolean passed=true;
            for(var sample:suite.cases()) for(int round=0;round<suite.repetitions();round++) {
                requireLive(job);
                UUID resource=UUID.randomUUID();
                if(!store.register(job,sample.id(),round,resource)) throw new LostLease();
                CaseReport report;
                boolean clean;
                try {
                    requireLive(job);
                    var handle=sandboxes.create(resource,job.id(),root,definition,job.imageId(),suite.seed());
                    requireLive(job);
                    sandboxes.setup(handle,root,sample.setup());
                    requireLive(job);
                    report=evaluate(job,sample,definition,sandboxes.executor(handle),resource);
                    String fingerprint=report.observedStatus()+"/"+report.checks().stream().map(check -> check.id()+"="+check.status()).toList();
                    String first=fingerprints.putIfAbsent(sample.id(),fingerprint);
                    if(first!=null && !first.equals(fingerprint)) report=new CaseReport("FAILED","UNSTABLE_RESULTS",report.observedStatus(),report.checks());
                } catch(LostLease stopped) { throw stopped; }
                catch(AuthorSuiteSandbox.SetupFailure setup) {
                    var result=setup.result();
                    report=new CaseReport("ERROR",setup.getMessage(),"ERROR",List.of(new Observation("$setup","ERROR",
                            cut(result.stdout()+"\n"+result.stderr()),"exit=0, output within limit","exit="+result.exitCode()+", truncated="+result.truncated())));
                }
                catch(Exception infrastructure) { report=new CaseReport("ERROR","CASE_EXECUTION_ERROR","ERROR",List.of());log.warn("Author suite case {} failed",sample.id(),infrastructure); }
                finally { clean=sandboxes.cleanup(resource);store.cleaned(resource,clean); }
                if(!clean) report=new CaseReport("ERROR","CLEANUP_FAILED",report.observedStatus(),report.checks());
                if(!store.completeCase(job,sample.id(),round,report.status(),report)) throw new LostLease();
                passed &= "PASSED".equals(report.status());
                if("ERROR".equals(report.status())) { store.finish(job,"ERROR",report.reason());return; }
            }
            store.finish(job,passed?"PASSED":"FAILED",passed?null:"EXPECTATION_MISMATCH");
        } catch(LostLease stopped) { /* The terminal state belongs to cancellation or the reaper. Never overwrite it. */ }
        catch(Exception failure) { log.warn("Author verification {} failed",job.id(),failure);store.finish(job,"ERROR","WORKER_ERROR"); }
        finally { TenantContext.clear(); }
    }

    CaseReport evaluate(Job job,AuthorSuite.Case sample,TaskDefinition definition,SandboxExecutor sandbox,UUID resource) {
        Map<String,CheckStatus> statuses=new LinkedHashMap<>();
        List<Observation> observations=new ArrayList<>();
        Set<String> passedSteps=new HashSet<>();
        for(var step:definition.steps()) {
            execute(job,plans.compile(step.completion()),sandbox,resource,step.id(),statuses,observations);
            if(ConditionEvaluator.evaluate(step.completion(),statuses)) passedSteps.add(step.id());
        }
        boolean completed=passedSteps.containsAll(definition.completion().requiredSteps());
        if(completed && definition.completion().finalChecks()!=null) {
            execute(job,plans.compileChecks(definition.completion().finalChecks()),sandbox,resource,"$final",statuses,observations);
            completed=definition.completion().finalChecks().stream().allMatch(check -> statuses.get(check.id())==CheckStatus.PASSED);
        }
        if(statuses.values().stream().anyMatch(value -> value==CheckStatus.ERROR || value==CheckStatus.TIMEOUT)) return new CaseReport("ERROR","CHECK_INFRASTRUCTURE_ERROR","ERROR",observations);
        String actual=completed?"PASSED":"FAILED";
        Set<String> failed=new HashSet<>();statuses.forEach((key,value) -> { if(value==CheckStatus.FAILED) failed.add(key); });
        boolean matched=sample.expect().status().equals(actual) && failed.containsAll(sample.expect().failedChecks());
        return new CaseReport(matched?"PASSED":"FAILED",matched?"EXPECTED":"EXPECTATION_MISMATCH",actual,observations);
    }

    private void execute(Job job,ValidationPlan plan,SandboxExecutor sandbox,UUID resource,String step,
                         Map<String,CheckStatus> statuses,List<Observation> observations) {
        for(var planned:plan.checks()) {
            requireLive(job);
            var bounded=new ValidationPlan.PlannedCheck(planned.definition(),planned.timeout().compareTo(Duration.ofSeconds(20))>0?Duration.ofSeconds(20):planned.timeout());
            var result=executor.execute(new ValidationPlan(List.of(bounded)),sandbox,resource,step).getFirst().result();
            statuses.put(planned.definition().id(),result.status());
            observations.add(new Observation(planned.definition().id(),result.status().name(),cut(result.summary()),cut(result.expected()),cut(result.actual())));
            requireLive(job);
        }
    }
    private void requireLive(Job job) { if(Thread.currentThread().isInterrupted() || !store.live(job)) throw new LostLease(); }
    private static String cut(Object value) { if(value==null) return null;String text=String.valueOf(value);return text.length()>1024?text.substring(0,1024)+"…":text; }

    @Scheduled(fixedDelayString="${devsim.verification.reap-ms:30000}",initialDelayString="${devsim.verification.reap-ms:30000}")
    public void recover() {
        store.expire();
        for(UUID resource:store.resourcesToClean()) store.cleaned(resource,sandboxes.cleanup(resource));
    }
    @PreDestroy public void close() { pool.shutdownNow(); }
    private static final class LostLease extends RuntimeException {}
    public record Observation(String id,String status,String summary,String expected,String actual) {}
    public record CaseReport(String status,String reason,String observedStatus,List<Observation> checks) {}
}
