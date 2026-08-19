package com.example.devsim.sandbox.domain;

import java.util.List;

/** Handle to a provisioned sandbox. */
public record SandboxHandle(
        String sandboxId,
        String externalRef,
        ResourceManifest manifest) {

    public String workspaceContainer() {
        return manifest.containers().stream()
                .filter(c -> ResourceManifest.ContainerRef.ROLE_WORKSPACE.equals(c.role()))
                .map(ResourceManifest.ContainerRef::name)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Manifest has no workspace container"));
    }
}
