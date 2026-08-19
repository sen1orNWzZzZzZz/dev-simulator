package com.example.devsim.sandbox.infrastructure;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.zerodep.ZerodepDockerHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Single shared Docker Engine client. Uses the zerodep transport (JNA named-pipe on
 * Windows / unix socket elsewhere). Lifecycle ops go through the Engine API with argv
 * arrays — no shell string concatenation anywhere.
 */
@Component
@Profile("!cli")
public class DockerClientFactory implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DockerClientFactory.class);

    private final DockerClient client;
    private final ZerodepDockerHttpClient httpClient;

    public DockerClientFactory(@Value("${devsim.docker-host}") String dockerHost) {
        DefaultDockerClientConfig config = DefaultDockerClientConfig.createDefaultConfigBuilder()
                .withDockerHost(dockerHost)
                .build();
        this.httpClient = new ZerodepDockerHttpClient.Builder()
                .dockerHost(config.getDockerHost())
                .sslConfig(config.getSSLConfig())
                .build();
        this.client = DockerClientImpl.getInstance(config, httpClient);
        log.info("Docker client initialized for {}", dockerHost);
    }

    public DockerClient client() {
        return client;
    }

    public void ping() {
        client.pingCmd().exec();
    }

    @Override
    public void destroy() {
        try {
            client.close();
            httpClient.close();
        } catch (Exception e) {
            log.warn("Failed to close docker client: {}", e.getMessage());
        }
    }
}
