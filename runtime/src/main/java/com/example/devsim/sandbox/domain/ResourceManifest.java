package com.example.devsim.sandbox.domain;

import java.util.List;
import java.util.Map;

/**
 * Exact inventory of everything created for one sandbox. Destruction operates ONLY on
 * the explicit objects listed here — never a broad prune.
 */
public record ResourceManifest(
        String networkName,
        List<ContainerRef> containers,
        List<String> volumes,
        Map<String, String> labels) {

    public record ContainerRef(String name, String role, String image) {

        public static final String ROLE_WORKSPACE = "workspace";
    }

    public static Map<String, String> baseLabels(String taskInstanceId, String sandboxId) {
        return Map.of(
                "devsim.managed", "true",
                "devsim.instance", taskInstanceId,
                "devsim.sandbox", sandboxId);
    }
}
