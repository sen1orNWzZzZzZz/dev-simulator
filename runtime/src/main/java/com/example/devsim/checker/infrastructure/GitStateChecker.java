package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.example.devsim.sandbox.domain.SandboxExecutor.SandboxException;
import org.springframework.stereotype.Component;

import java.util.List;

/** Observe committed Git state, so merely changing an uncommitted workspace file cannot pass. */
@Component
public class GitStateChecker extends AbstractExecChecker implements Checker<GitStateChecker.Params> {
    public record Params(String repository,String mode,String path) {}
    @Override public String type() { return "git.state"; }
    @Override public int apiVersion() { return 1; }
    @Override public Class<Params> parameterType() { return Params.class; }
    @Override public CheckResult execute(CheckContext context,Params params) {
        List<String> command=command(params);
        try {
            var result=context.sandbox().exec(command,context.timeout(),context.maxOutputBytes());
            var timeout=timeoutIfHardKill(context,result);
            if(timeout!=null) return timeout;
            if(result.exitCode()!=0) return CheckResult.failed("Git state is unavailable","committed repository state",abbreviate(result.stderr()),List.of());
            return CheckResult.passed("Read committed Git state",result.stdout().strip());
        } catch(SandboxException error) { return CheckResult.error("Sandbox exec failed: "+error.getMessage(),List.of()); }
    }
    static List<String> command(Params params) {
        if(params.repository()==null || !params.repository().matches("^/workspace(/[A-Za-z0-9._-]+)*$")
                || List.of(params.repository().split("/")).contains("..")) throw new IllegalArgumentException("repository must be inside /workspace");
        if("head-subject".equals(params.mode())) return List.of("git","-C",params.repository(),"--no-pager","log","-1","--format=%s","HEAD");
        if(!"head-file".equals(params.mode()) || params.path()==null || !params.path().matches("^[A-Za-z0-9._-]+(/[A-Za-z0-9._-]+)*$")
                || List.of(params.path().split("/")).contains("..")) throw new IllegalArgumentException("mode must be head-subject or head-file with a safe relative path");
        return List.of("git","-C",params.repository(),"--no-pager","show","HEAD:"+params.path());
    }
}
