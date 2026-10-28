package com.example.devsim.verification.infrastructure;

import com.example.devsim.sandbox.domain.ProvisionRequest;
import com.example.devsim.sandbox.domain.SandboxHandle;
import com.example.devsim.sandbox.domain.SandboxProvider;
import com.example.devsim.sandbox.infrastructure.DockerClientFactory;
import com.example.devsim.task.domain.TaskDefinition;
import com.example.devsim.verification.application.VerificationProtocol;
import com.github.dockerjava.api.DockerClient;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/** Suite resources have durable UUIDs but never create learner task_instance/submission rows. */
@Component
@Profile("!cli")
public class AuthorSuiteSandbox {
    private final SandboxProvider provider;
    private final DockerClient docker;
    public AuthorSuiteSandbox(SandboxProvider provider,DockerClientFactory factory) { this.provider=provider;this.docker=factory.client(); }

    public SandboxHandle create(UUID resource,UUID jobId,Path root,TaskDefinition definition,String image,int seed) throws Exception {
        // Missing pinned images fail immediately; a verification worker never pulls mutable tags.
        docker.inspectImageCmd(image).exec();
        String template=definition.environment().workspace()==null?null:definition.environment().workspace().template();
        Path source=null;
        if(template!=null) {
            source=root.resolve(template).normalize().toRealPath();
            if(!source.startsWith(root.toRealPath()) || !Files.isDirectory(source)) throw new IllegalArgumentException("Invalid starter template");
        }
        return provider.provision(new ProvisionRequest(jobId.toString(),resource.toString(),image,
                new ProvisionRequest.ResourceLimit("1","1Gi",128),
                new ProvisionRequest.WorkspaceMount(source==null?null:source.toString(),"/workspace"),
                new ProvisionRequest.NetworkPolicy("none",java.util.List.of()),Map.of("DEVSIM_SUITE_SEED",String.valueOf(seed)),Duration.ofMinutes(15)));
    }

    public com.example.devsim.sandbox.domain.SandboxExecutor executor(SandboxHandle handle) { return provider.executor(handle); }

    public void setup(SandboxHandle handle,Path root,String script) throws Exception {
        if(script==null) return;
        byte[] bytes=Files.readAllBytes(VerificationProtocol.safeFile(root,script));
        var executor=provider.executor(handle);
        var mkdir=executor.exec(java.util.List.of("mkdir","-p","/devsim/author"),Duration.ofSeconds(5),4096);
        if(mkdir.exitCode()!=0) throw new IllegalStateException("SETUP_DIRECTORY_FAILED");
        var buffer=new ByteArrayOutputStream();
        try(var tar=new TarArchiveOutputStream(buffer)) {
            var entry=new TarArchiveEntry("setup.sh");entry.setSize(bytes.length);entry.setMode(0444);
            tar.putArchiveEntry(entry);tar.write(bytes);tar.closeArchiveEntry();
        }
        docker.copyArchiveToContainerCmd(handle.externalRef()).withRemotePath("/devsim/author")
                .withTarInputStream(new ByteArrayInputStream(buffer.toByteArray())).exec();
        var result=executor.exec(java.util.List.of("bash","/devsim/author/setup.sh"),Duration.ofSeconds(30),32*1024);
        if(result.exitCode()!=0 || result.truncated()) throw new SetupFailure(result);
    }

    public static final class SetupFailure extends RuntimeException {
        private final com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult result;
        public SetupFailure(com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult result) {
            super(result.exitCode()==124 ? "SETUP_TIMEOUT" : "SETUP_FAILED");
            this.result=result;
        }
        public com.example.devsim.sandbox.domain.SandboxExecutor.ExecResult result() { return result; }
    }

    /** Discovery is restricted to an unguessable resource UUID generated and persisted by this worker. */
    public boolean cleanup(UUID resource) {
        Map<String,String> labels=Map.of("devsim.instance",resource.toString(),"devsim.managed","true");
        try {
            for(var container:docker.listContainersCmd().withShowAll(true).withLabelFilter(labels).exec()) docker.removeContainerCmd(container.getId()).withForce(true).exec();
            for(var network:docker.listNetworksCmd().withFilter("label",java.util.List.of("devsim.instance="+resource,"devsim.managed=true")).exec()) docker.removeNetworkCmd(network.getId()).exec();
            var volumes=docker.listVolumesCmd().withFilter("label",java.util.List.of("devsim.instance="+resource,"devsim.managed=true")).exec().getVolumes();
            if(volumes!=null) for(var volume:volumes) docker.removeVolumeCmd(volume.getName()).exec();
            return true;
        } catch(Exception failure) { return false; }
    }
}
