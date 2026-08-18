package com.example.devsim.task.domain;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;
import java.util.Map;

/**
 * Environment declaration: sandbox image/resources, workspace, companion services,
 * network policy and non-secret variables. Validated against the platform capability
 * catalog at publish time; images are pinned to digests then.
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record EnvironmentSpec(
        SandboxSpec sandbox,
        WorkspaceSpec workspace,
        List<ServiceSpec> services,
        NetworkPolicy network,
        Map<String, String> variables) {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SandboxSpec(
            String image,
            String cpu,
            String memory,
            String disk,
            Integer pids,
            String timeout) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record WorkspaceSpec(String template, String path) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record ServiceSpec(
            String name,
            String image,
            Map<String, String> env,
            List<Integer> ports) {
    }

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record NetworkPolicy(String outbound, List<String> allowDomains) {

        public Outbound outboundPolicy() {
            return outbound == null ? Outbound.NONE : Outbound.valueOf(outbound.toUpperCase());
        }
    }

    public enum Outbound { NONE, RESTRICTED, OPEN }
}
