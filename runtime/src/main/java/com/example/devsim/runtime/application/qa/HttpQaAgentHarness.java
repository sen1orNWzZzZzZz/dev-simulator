package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * qa-agent sidecar HTTP 适配器（ADR-002 P3，RFC §6）：devsim.qa.harness=http
 * 时启用（stub 为离线默认/熔断回退）。startTurn 阻塞消费 sidecar SSE——
 * 调用线程（qa-turn-）生命周期 == 轮次生命周期；断线按 Last-Event-ID 重连
 * ≤3 次，仍断 → failed(QA_HARNESS_DISCONNECTED)。cancelTurn 双保险：POST
 * sidecar cancel + 强关本地流（sidecar 挂死时 runner 线程不被拖住）。
 * health 失败只反映 available=false，不阻塞启动（D7）。
 */
@Component
@Profile("!cli")
@ConditionalOnProperty(name = "devsim.qa.harness", havingValue = "http")
public class HttpQaAgentHarness implements QaAgentHarness {

    private static final Logger log = LoggerFactory.getLogger(HttpQaAgentHarness.class);

    public static final String PROVIDER = "qa-agent-sidecar";
    public static final String MODEL = "rule-v1";
    private static final int MAX_RECONNECTS = 3;
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(2);

    private final ObjectMapper mapper;
    private final String baseUrl;
    private final String gatewayBaseUrl;
    private final HttpClient client;
    private final Map<UUID, InputStream> inflight = new ConcurrentHashMap<>();

    public HttpQaAgentHarness(ObjectMapper mapper,
                              @Value("${devsim.qa.harness-url}") String baseUrl,
                              @Value("${devsim.qa.gateway-base-url}") String gatewayBaseUrl) {
        this.mapper = mapper;
        this.baseUrl = stripSlash(baseUrl);
        this.gatewayBaseUrl = stripSlash(gatewayBaseUrl);
        this.client = HttpClient.newBuilder().connectTimeout(CALL_TIMEOUT).build();
    }

    /** sidecar 回调 Context Gateway 用的 Runtime 基址（容器视角，host.docker.internal）。 */
    public String gatewayBaseUrl() {
        return gatewayBaseUrl;
    }

    @Override
    public QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink) {
        postTurn(request, sink);
        consumeEvents(request.turnId(), sink);
        return new QaTurnHandle(request.turnId());
    }

    private void postTurn(QaTurnRequest request, QaEventSink sink) {
        try {
            String body = mapper.writeValueAsString(Map.of(
                    "turnId", request.turnId().toString(),
                    "harnessSessionId", request.harnessSessionId().toString(),
                    "snapshot", mapper.readTree(request.snapshotJson()),
                    "userMessage", request.userMessage(),
                    "scopedToken", request.scopedToken() == null ? "" : request.scopedToken(),
                    "gatewayBaseUrl", gatewayBaseUrl));
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/v1/turns"))
                            .timeout(CALL_TIMEOUT)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 202) {
                sink.onFailed("QA_HARNESS_ERROR",
                        "sidecar rejected turn: HTTP " + response.statusCode());
            }
        } catch (IOException e) {
            sink.onFailed("QA_UNAVAILABLE", "答疑服务暂不可用");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sink.onFailed("QA_UNAVAILABLE", "答疑服务暂不可用");
        } catch (RuntimeException e) {
            sink.onFailed("QA_HARNESS_ERROR", "答疑服务异常: " + e.getMessage());
        }
    }

    /** 阻塞消费 SSE；非终态断流重连 ≤3 次（Last-Event-ID 续传），仍断 → failed。 */
    private void consumeEvents(UUID turnId, QaEventSink sink) {
        long lastEventId = 0;
        for (int attempt = 0; attempt <= MAX_RECONNECTS; attempt++) {
            try {
                ConsumeOutcome outcome = streamOnce(turnId, lastEventId, sink);
                lastEventId = Math.max(lastEventId, outcome.lastEventId());
                if (outcome.terminal() || outcome.cancelledLocally()) {
                    return;
                }
                log.warn("QA turn {} stream dropped (attempt {}/{}), reconnecting from event {}",
                        turnId, attempt + 1, MAX_RECONNECTS, lastEventId);
            } catch (IOException e) {
                log.warn("QA turn {} stream error (attempt {}/{}): {}",
                        turnId, attempt + 1, MAX_RECONNECTS, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                sink.onFailed("QA_HARNESS_DISCONNECTED", "与答疑服务连接中断");
                return;
            }
        }
        sink.onFailed("QA_HARNESS_DISCONNECTED", "与答疑服务连接中断");
    }

    private ConsumeOutcome streamOnce(UUID turnId, long lastEventId, QaEventSink sink)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(baseUrl + "/v1/turns/" + turnId + "/events"))
                .header("Accept", "text/event-stream");
        if (lastEventId > 0) {
            builder.header("Last-Event-ID", String.valueOf(lastEventId));
        }
        HttpResponse<InputStream> response = client.send(builder.GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() != 200) {
            throw new IOException("events endpoint HTTP " + response.statusCode());
        }
        InputStream stream = response.body();
        inflight.put(turnId, stream);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            SseFrame frame = new SseFrame();
            String line;
            long seen = lastEventId;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    seen = Math.max(seen, frame.id);
                    if (dispatch(turnId, frame, sink)) {
                        return new ConsumeOutcome(true, false, seen);
                    }
                    frame = new SseFrame();
                } else if (line.startsWith("id:")) {
                    frame.id = parseLong(line.substring(3).trim(), frame.id);
                } else if (line.startsWith("event:")) {
                    frame.event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    frame.data.append(line.substring(5).trim());
                }
                // 注释行（心跳）与其他字段忽略
            }
            return new ConsumeOutcome(false, false, seen);
        } catch (IOException e) {
            if (inflight.get(turnId) == null) {
                // cancelTurn 已强关本地流：视为本地取消，不再发事件
                return new ConsumeOutcome(false, true, lastEventId);
            }
            throw e;
        } finally {
            inflight.remove(turnId, stream);
        }
    }

    /** @return true = 终态事件（停止消费） */
    private boolean dispatch(UUID turnId, SseFrame frame, QaEventSink sink) {
        if (frame.event == null || frame.data.length() == 0) {
            return false;
        }
        JsonNode data = parseQuietly(frame.data.toString());
        switch (frame.event) {
            case "started" -> sink.onStarted();
            case "token" -> sink.onToken(data.path("text").asText(""));
            case "completed" -> {
                sink.onCompleted(new QaTurnResult(
                        data.path("assistantMessage").asText(""),
                        data.path("finishReason").asText(""),
                        data.path("promptTokens").asInt(0),
                        data.path("completionTokens").asInt(0)));
                return true;
            }
            case "failed" -> {
                sink.onFailed(data.path("errorCode").asText("QA_HARNESS_ERROR"),
                        data.path("message").asText("答疑暂时不可用，请稍后再试"));
                return true;
            }
            case "cancelled" -> {
                sink.onCancelled();
                return true;
            }
            default -> {
                // tool-summary 等：由 Runtime Context Gateway 直接发（audit↔event 原子），
                // sidecar 流里的同名事件忽略，避免重复
            }
        }
        return false;
    }

    @Override
    public void cancelTurn(UUID turnId) {
        // 双保险：通知 sidecar 取消 + 强关本地流（sidecar 失联时 runner 不被拖住）
        try {
            client.send(HttpRequest.newBuilder(URI.create(baseUrl + "/v1/turns/" + turnId + "/cancel"))
                            .timeout(CALL_TIMEOUT)
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            log.warn("sidecar cancel for turn {} failed: {}", turnId, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        InputStream stream = inflight.remove(turnId);
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
                // 强关尽力而为
            }
        }
    }

    @Override
    public void closeSession(UUID harnessSessionId) {
        try {
            client.send(HttpRequest.newBuilder(
                            URI.create(baseUrl + "/v1/sessions/" + harnessSessionId + "/close"))
                            .timeout(CALL_TIMEOUT)
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            log.warn("sidecar closeSession {} failed: {}", harnessSessionId, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public HarnessHealth health() {
        try {
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create(baseUrl + "/health"))
                            .timeout(HEALTH_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            boolean ok = response.statusCode() == 200
                    && parseQuietly(response.body()).path("ok").asBoolean(false);
            return new HarnessHealth(ok, ok ? "sidecar healthy" : "sidecar unhealthy: HTTP " + response.statusCode());
        } catch (IOException e) {
            return new HarnessHealth(false, "sidecar unreachable: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new HarnessHealth(false, "sidecar health check interrupted");
        }
    }

    @Override
    public String provider() {
        return PROVIDER;
    }

    @Override
    public String model() {
        return MODEL;
    }

    private JsonNode parseQuietly(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private static long parseLong(String text, long fallback) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private record ConsumeOutcome(boolean terminal, boolean cancelledLocally, long lastEventId) {
    }

    /** 单条 SSE 帧累积器（id/event/data，空行派发）。 */
    private static final class SseFrame {
        private long id;
        private String event;
        private final StringBuilder data = new StringBuilder();
    }
}
