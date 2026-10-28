package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckStatus;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.assertj.core.api.Assertions.*;

class GitStateCheckerTest {
    @Test void readsCommittedBlobWithArgvAndWithoutShellExpansion() {
        assertThat(GitStateChecker.command(new GitStateChecker.Params("/workspace/repository","head-file","app.conf")))
                .containsExactly("git","-C","/workspace/repository","--no-pager","show","HEAD:app.conf");
        assertThatThrownBy(() -> GitStateChecker.command(new GitStateChecker.Params("/workspace/../etc","head-subject",null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> GitStateChecker.command(new GitStateChecker.Params("/workspace/repository","head-file","../secret"))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void missingRepositoryIsTargetFailure() {
        var checker=new GitStateChecker();
        SandboxExecutor failed=(args,timeout,limit)->new SandboxExecutor.ExecResult(128,"","not a repository",false,Duration.ZERO);
        var context=new CheckContext(failed,Duration.ofSeconds(2),1024,"instance","step","check");
        assertThat(checker.execute(context,new GitStateChecker.Params("/workspace/repository","head-subject",null)).status()).isEqualTo(CheckStatus.FAILED);
    }
}
