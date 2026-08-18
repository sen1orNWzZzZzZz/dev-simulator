package com.example.devsim.checker.infrastructure;

import com.example.devsim.checker.domain.CheckContext;
import com.example.devsim.checker.domain.CheckResult;
import com.example.devsim.checker.domain.Checker;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.stereotype.Component;

import java.util.List;

/** port.listening — a TCP/UDP port is listening inside the workspace container. */
@Component
public class PortListeningChecker extends AbstractExecChecker implements Checker<PortListeningChecker.Params> {

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record Params(String host, Integer port, String protocol) {

        public String effectiveProtocol() {
            return protocol == null ? "tcp" : protocol;
        }
    }

    @Override
    public String type() {
        return "port.listening";
    }

    @Override
    public int apiVersion() {
        return 1;
    }

    @Override
    public Class<Params> parameterType() {
        return Params.class;
    }

    @Override
    public CheckResult execute(CheckContext ctx, Params p) {
        if (p.port() == null || p.port() < 1 || p.port() > 65535) {
            throw new IllegalArgumentException("Parameter 'port' must be 1-65535");
        }
        String hexPort = String.format("%04X", p.port());
        // /proc/net/tcp{,6}: local_address is "HEXIP:HEXPORT"; state 0A = LISTEN.
        String script = switch (p.effectiveProtocol()) {
            case "tcp" -> "awk '$2 ~ /:" + hexPort + "$/ && $4 == \"0A\" {found=1} END {exit !found}' /proc/net/tcp /proc/net/tcp6 2>/dev/null";
            case "udp" -> "awk '$2 ~ /:" + hexPort + "$/ {found=1} END {exit !found}' /proc/net/udp /proc/net/udp6 2>/dev/null";
            default -> throw new IllegalArgumentException("Parameter 'protocol' must be tcp|udp");
        };
        return execToStatus(ctx,
                List.of("sh", "-c", script),
                "Port listening: " + p.port() + "/" + p.effectiveProtocol(),
                "Nothing listening on port " + p.port() + "/" + p.effectiveProtocol(),
                p.port());
    }
}
