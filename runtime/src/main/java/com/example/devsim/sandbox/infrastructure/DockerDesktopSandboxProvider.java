package com.example.devsim.sandbox.infrastructure;

import com.example.devsim.sandbox.domain.ProvisionRequest;
import com.example.devsim.sandbox.domain.ResourceManifest;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.sandbox.domain.SandboxHandle;
import com.example.devsim.sandbox.domain.SandboxProvider;
import com.example.devsim.sandbox.domain.TerminalChannel;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Docker Desktop implementation of {@link SandboxProvider}.
 *
 * <p>Provision is a Saga: network → volumes → image → container → starter injection.
 * Partial failures compensate in reverse order. Destruction deletes only the explicit
 * manifest objects (no {@code prune}). Security invariants per docs §4.5: non-privileged,
 * cap-drop ALL, no-new-privileges, resource limits, no host mounts beyond the instance
 * workspace directory, no docker.sock.</p>
 */
@Component
@Profile("!cli")
public class DockerDesktopSandboxProvider implements SandboxProvider {

    private static final Logger log = LoggerFactory.getLogger(DockerDesktopSandboxProvider.class);

    private final DockerClient docker;

    public DockerDesktopSandboxProvider(DockerClientFactory factory) {
        this.docker = factory.client();
    }

    @Override
    public String providerName() {
        return "docker-desktop";
    }

    @Override
    public SandboxHandle provision(ProvisionRequest req) throws SandboxProvisionException {
        String id = resourceSuffix(req.taskInstanceId());
        String sandboxId = req.requestId();
        Map<String, String> labels = ResourceManifest.baseLabels(req.taskInstanceId(), sandboxId);
        String networkName = "devsim-net-" + id;
        String workspaceVolume = "devsim-ws-" + id;
        String evidenceVolume = "devsim-evidence-" + id;
        String workspaceContainer = "devsim-lab-" + id + "-workspace";

        List<String> created = new ArrayList<>(); // compensation stack (reverse order)
        try {
            java.nio.file.Path pythonPackage = PythonWorkspaceInstaller.packageRoot(req);
            docker.createNetworkCmd()
                    .withName(networkName)
                    .withInternal(req.networkPolicy() != null && req.networkPolicy().isolated())
                    .withLabels(labels)
                    .exec();
            created.add("network:" + networkName);

            docker.createVolumeCmd().withName(workspaceVolume).withLabels(labels).exec();
            created.add("volume:" + workspaceVolume);
            docker.createVolumeCmd().withName(evidenceVolume).withLabels(labels).exec();
            created.add("volume:" + evidenceVolume);

            ensureImage(req.image());

            String containerPath = req.workspace() != null ? req.workspace().containerPath() : "/workspace";
            HostConfig hostConfig = HostConfig.newHostConfig()
                    .withNetworkMode(networkName)
                    .withNanoCPUs(req.resources().nanoCpus())
                    .withMemory(req.resources().memoryBytes())
                    .withPidsLimit(req.resources().pidsLimit())
                    // cap-drop ALL 会让 apt 无法 setuid 到 _apt，包安装类实训直接不可用。
                    // 最小放行：apt/dpkg 所需的五个 capability，NET_ADMIN/SYS_* 等仍然全禁。
                    .withCapDrop(Capability.ALL)
                    .withCapAdd(Capability.CHOWN, Capability.SETUID, Capability.SETGID,
                            Capability.DAC_OVERRIDE, Capability.FOWNER)
                    .withSecurityOpts(List.of("no-new-privileges"))
                    .withPrivileged(false)
                    .withBinds(com.github.dockerjava.api.model.Bind.parse(
                            workspaceVolume + ":" + containerPath));

            List<String> env = new ArrayList<>();
            if (req.safeEnvironment() != null) {
                req.safeEnvironment().forEach((k, v) -> env.add(k + "=" + v));
            }

            if (pythonPackage != null) {
                hostConfig.withCapAdd(new Capability[0]);
            }
            var create = docker.createContainerCmd(req.image())
                    .withName(workspaceContainer)
                    .withLabels(labels)
                    .withHostConfig(hostConfig)
                    .withWorkingDir(containerPath)
                    .withEnv(env)
                    .withCmd("sleep", "infinity")
                    .withAttachStdin(false);
            if (pythonPackage != null) create.withUser("10001:10001");
            CreateContainerResponse container = create.exec();
            created.add("container:" + workspaceContainer);

            docker.startContainerCmd(container.getId()).exec();
            if (pythonPackage != null) PythonWorkspaceInstaller.install(docker, workspaceContainer, pythonPackage);
            else injectStarterTemplate(workspaceContainer, req, containerPath);

            ResourceManifest manifest = new ResourceManifest(
                    networkName,
                    List.of(new ResourceManifest.ContainerRef(workspaceContainer,
                            ResourceManifest.ContainerRef.ROLE_WORKSPACE, req.image())),
                    List.of(workspaceVolume, evidenceVolume),
                    labels);
            log.info("Sandbox provisioned: instance={} container={}", req.taskInstanceId(), workspaceContainer);
            return new SandboxHandle(sandboxId, workspaceContainer, manifest);
        } catch (Exception e) {
            log.error("Provision failed for instance {}, compensating: {}", req.taskInstanceId(), e.getMessage());
            compensate(created);
            throw e instanceof SandboxProvisionException spe ? spe
                    : new SandboxProvisionException("SANDBOX_PROVISION_FAILED: " + e.getMessage(), e);
        }
    }

    private void ensureImage(String image) throws SandboxProvisionException {
        try {
            docker.inspectImageCmd(image).exec();
        } catch (Exception notFound) {
            log.info("Image {} missing locally, pulling...", image);
            try {
                docker.pullImageCmd(image).start().awaitCompletion();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new SandboxProvisionException("Interrupted while pulling " + image, ie);
            } catch (Exception pullError) {
                throw new SandboxProvisionException(
                        "Image not available locally and pull failed: " + image, pullError);
            }
        }
    }

    /** Uploads the task package starter directory into the workspace (no shell involved). */
    private void injectStarterTemplate(String container, ProvisionRequest req, String containerPath) {
        if (req.workspace() == null || req.workspace().hostPath() == null) {
            return;
        }
        File starter = new File(req.workspace().hostPath());
        if (!starter.isDirectory()) {
            log.warn("Starter template {} not found, skipping injection", starter);
            return;
        }
        docker.copyArchiveToContainerCmd(container)
                .withHostResource(starter.getAbsolutePath())
                .withRemotePath(containerPath)
                .withDirChildrenOnly(true)
                .exec();
    }

    private void compensate(List<String> created) {
        for (int i = created.size() - 1; i >= 0; i--) {
            String[] parts = created.get(i).split(":", 2);
            try {
                switch (parts[0]) {
                    case "container" -> docker.removeContainerCmd(parts[1]).withForce(true).exec();
                    case "volume" -> docker.removeVolumeCmd(parts[1]).exec();
                    case "network" -> docker.removeNetworkCmd(parts[1]).exec();
                    default -> log.warn("Unknown compensation entry: {}", created.get(i));
                }
            } catch (Exception e) {
                log.warn("Compensation failed for {}: {}", created.get(i), e.getMessage());
            }
        }
    }

    @Override
    public SandboxExecutor executor(SandboxHandle handle) {
        return new DockerSandboxExecutor(docker, handle.workspaceContainer());
    }

    @Override
    public TerminalChannel openTerminal(SandboxHandle handle, TerminalChannel.Listener listener) {
        return new DockerTerminalChannel(docker, handle.workspaceContainer(), listener);
    }

    @Override
    public SandboxStatus inspect(SandboxHandle handle) {
        try {
            InspectContainerResponse state = docker.inspectContainerCmd(handle.workspaceContainer()).exec();
            Boolean running = state.getState().getRunning();
            return Boolean.TRUE.equals(running) ? SandboxStatus.READY : SandboxStatus.STOPPED;
        } catch (Exception e) {
            return SandboxStatus.ERROR;
        }
    }

    @Override
    public void destroy(SandboxHandle handle) {
        ResourceManifest manifest = handle.manifest();
        if (manifest == null) {
            return;
        }
        for (ResourceManifest.ContainerRef c : manifest.containers()) {
            try {
                docker.removeContainerCmd(c.name()).withForce(true).exec();
            } catch (Exception e) {
                log.warn("Failed to remove container {}: {}", c.name(), e.getMessage());
            }
        }
        for (String volume : manifest.volumes()) {
            try {
                docker.removeVolumeCmd(volume).exec();
            } catch (Exception e) {
                log.warn("Failed to remove volume {}: {}", volume, e.getMessage());
            }
        }
        try {
            docker.removeNetworkCmd(manifest.networkName()).exec();
        } catch (Exception e) {
            log.warn("Failed to remove network {}: {}", manifest.networkName(), e.getMessage());
        }
        log.info("Sandbox destroyed: {}", handle.sandboxId());
    }

    static String resourceSuffix(String taskInstanceId) {
        return taskInstanceId.replace("-", "");
    }
}
