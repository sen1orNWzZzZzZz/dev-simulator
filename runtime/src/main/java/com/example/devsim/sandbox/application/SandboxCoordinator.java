package com.example.devsim.sandbox.application;

import com.example.devsim.sandbox.domain.ProvisionRequest;
import com.example.devsim.sandbox.domain.ResourceManifest;
import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.example.devsim.sandbox.domain.SandboxHandle;
import com.example.devsim.sandbox.domain.SandboxProvider;
import com.example.devsim.sandbox.infrastructure.SandboxInstanceEntity;
import com.example.devsim.sandbox.infrastructure.SandboxInstanceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates sandbox lifecycle intents from Runtime and keeps the sandbox_instance
 * table consistent. External (Docker) calls happen outside any DB transaction.
 */
@Service
@Profile("!cli")
public class SandboxCoordinator {

    private static final Logger log = LoggerFactory.getLogger(SandboxCoordinator.class);

    private final SandboxProvider provider;
    private final SandboxInstanceRepository repository;
    private final ObjectMapper objectMapper;

    /** Live handles for sandboxes provisioned by this process (rebuilt from DB otherwise). */
    private final Map<UUID, SandboxHandle> liveHandles = new ConcurrentHashMap<>();

    public SandboxCoordinator(SandboxProvider provider, SandboxInstanceRepository repository,
                              ObjectMapper objectMapper) {
        this.provider = provider;
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /** Synchronous provision; callers run this off the request thread.
     *  tenantId 由调用方从 task_instance 行恢复（ADR-003 §18.4：异步路径不依赖线程上下文）。 */
    public SandboxHandle provision(UUID taskInstanceId, UUID tenantId, ProvisionRequest request)
            throws SandboxProvider.SandboxProvisionException {
        SandboxInstanceEntity row = new SandboxInstanceEntity(
                UUID.randomUUID(), tenantId, taskInstanceId, provider.providerName(), "CREATING");
        repository.save(row);

        try {
            SandboxHandle handle = provider.provision(request);
            Instant leaseExpires = request.leaseDuration() == null ? null : Instant.now().plus(request.leaseDuration());
            row.markReady(handle.externalRef(), toJson(handle.manifest()), leaseExpires);
            repository.save(row);
            liveHandles.put(taskInstanceId, handle);
            return handle;
        } catch (SandboxProvider.SandboxProvisionException e) {
            row.markStatus("ERROR");
            repository.save(row);
            throw e;
        }
    }

    public Optional<SandboxHandle> handleFor(UUID taskInstanceId) {
        SandboxHandle live = liveHandles.get(taskInstanceId);
        if (live != null) {
            return Optional.of(live);
        }
        return repository.findByTaskInstanceId(taskInstanceId)
                .filter(r -> "READY".equals(r.getStatus()) && r.getResourceManifestJson() != null)
                .map(r -> {
                    ResourceManifest manifest = fromJson(r.getResourceManifestJson(), ResourceManifest.class);
                    SandboxHandle handle = new SandboxHandle(r.getId().toString(), r.getExternalRef(), manifest);
                    liveHandles.put(taskInstanceId, handle);
                    return handle;
                });
    }

    public SandboxExecutor executorFor(UUID taskInstanceId) {
        return handleFor(taskInstanceId)
                .map(provider::executor)
                .orElseThrow(() -> new IllegalStateException(
                        "No READY sandbox for instance " + taskInstanceId));
    }

    public SandboxProvider provider() {
        return provider;
    }

    public void destroy(UUID taskInstanceId) {
        Optional<SandboxHandle> handle = handleFor(taskInstanceId);
        handle.ifPresent(provider::destroy);
        liveHandles.remove(taskInstanceId);
        repository.findByTaskInstanceId(taskInstanceId).ifPresent(row -> {
            row.markStatus("DESTROYED");
            repository.save(row);
        });
    }

    public Optional<SandboxInstanceEntity> statusOf(UUID taskInstanceId) {
        return repository.findByTaskInstanceId(taskInstanceId);
    }

    /** M2 续租：同步沙箱行的 lease_expires_at。 */
    public void extendLease(UUID taskInstanceId, Instant newExpiresAt) {
        repository.findByTaskInstanceId(taskInstanceId).ifPresent(row -> {
            row.setLeaseExpiresAt(newExpiresAt);
            repository.save(row);
        });
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("Manifest serialization failed", e);
        }
    }

    private <T> T fromJson(String json, Class<T> type) {
        try {
            return objectMapper.readValue(json, type);
        } catch (Exception e) {
            throw new IllegalStateException("Manifest deserialization failed", e);
        }
    }
}
