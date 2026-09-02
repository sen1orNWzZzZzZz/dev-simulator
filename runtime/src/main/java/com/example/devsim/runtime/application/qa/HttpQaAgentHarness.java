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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * qa-agent sidecar HTTP 适配器（ADR-002 P3，RFC §6）：devsim.qa.harness=http
 * 时启用（stub 为离线默认/熔断回退，P5 起经 ResilientQaAgentHarness 包装）。
 * startTurn 阻塞消费 sidecar SSE——调用线程（qa-turn-）生命周期 == 轮次生命
 * 周期；断线按 Last-Event-ID 重连 ≤3 次，仍断 → failed(QA_HARNESS_DISCONNECTED)。
 * cancelTurn 双保险：POST sidecar cancel + 强关本地流（sidecar 挂死时 runner
 * 线程不被拖住）。health 失败只反映 available=false，不阻塞启动（D7）。
 *
 * P5 worker 池（RFC §6.2）：devsim.qa.harness-workers 逗号分隔多 worker，
 * QaWorkerRouter 按 harnessSessionId 一致性哈希亲和路由；worker 连败进
 * unhealthy 集合后新轮次迁移到顺环下一健康 worker（会话经共享卷 JSONL 回放
 * 恢复）；空配置退化为 harness-url 单 worker（零路由开销）。
 */
@Component
@Profile("!cli")
@ConditionalOnProperty(name = "devsim.qa.harness", havingValue = "http")
public class HttpQaAgentHarness implements ResumableQaAgentHarness {

    private static final Logger log = LoggerFactory.getLogger(HttpQaAgentHarness.class);

    public static final String PROVIDER = "qa-agent-sidecar";
    public static final String MODEL = "rule-v1";
    private static final int MAX_RECONNECTS = 3;
    /** worker 连败入不健康集合的阈值（health 探测成功即复活）。 */
    private static final int WORKER_FAILURE_THRESHOLD = 3;
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration HEALTH_TIMEOUT = Duration.ofSeconds(2);

    private final ObjectMapper mapper;
    private final List<String> workers;
    private final QaWorkerRouter router;
    private final String gatewayBaseUrl;
    private final HttpClient client;
    private final Map<UUID, InputStream> inflight = new ConcurrentHashMap<>();
    /** turnId → 受理 worker（cancel/consume 的路由依据；终态后清除）。 */
    private final Map<UUID, String> turnWorker = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> workerFailures = new ConcurrentHashMap<>();
    private final Set<String> unhealthyWorkers = ConcurrentHashMap.newKeySet();

    public HttpQaAgentHarness(ObjectMapper mapper,
                              @Value("${devsim.qa.harness-url}") String baseUrl,
                              @Value("${devsim.qa.harness-workers:}") String workersCsv,
                              @Value("${devsim.qa.gateway-base-url}") String gatewayBaseUrl) {
        this.mapper = mapper;
        this.workers = parseWorkers(baseUrl, workersCsv);
        this.router = new QaWorkerRouter(this.workers);
        this.gatewayBaseUrl = stripSlash(gatewayBaseUrl);
        this.client = HttpClient.newBuilder().connectTimeout(CALL_TIMEOUT).build();
    }

    /** worker 列表解析：harness-workers 为空 → 单 worker 退化到 harness-url。 */
    private static List<String> parseWorkers(String baseUrl, String workersCsv) {
        if (workersCsv == null || workersCsv.isBlank()) {
            return List.of(stripSlash(baseUrl));
        }
        return Arrays.stream(workersCsv.split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .map(HttpQaAgentHarness::stripSlash)
                .toList();
    }

    /** sidecar 回调 Context Gateway 用的 Runtime 基址（容器视角，host.docker.internal）。 */
    @Override
    public String gatewayBaseUrl() {
        return gatewayBaseUrl;
    }

    @Override
    public QaTurnHandle startTurn(QaTurnRequest request, QaEventSink sink) {
        // 会话亲和路由（P5）：同 session 恒同 worker；主节点不健康则迁移
        String worker = router.route(request.harnessSessionId().toString(), unhealthyWorkers);
        turnWorker.put(request.turnId(), worker);
        try {
            if (postTurn(worker, request, sink)) {
                consumeEvents(worker, request.turnId(), sink);
            }
            // postTurn 已失败（sink 已报终态）：不再无谓重连消费
        } finally {
            turnWorker.remove(request.turnId());
        }
        return new QaTurnHandle(request.turnId(), PROVIDER, MODEL);
    }

    /**
     * P5 回放恢复：重挂 sidecar 已有轮次的事件流（不重发 POST）。sidecar 的
     * 轮次缓冲保留完整事件序列，Last-Event-ID=0 全量重放即恢复；单 worker
     * 直接消费，多 worker 按环序探测轮次落点（404 → 下一个）；全部遗忘 →
     * QA_TURN_LOST。
     */
    @Override
    public QaTurnHandle resumeTurn(UUID turnId, QaEventSink sink) {
        String worker = locateTurnWorker(turnId);
        if (worker == null) {
            sink.onFailed("QA_TURN_LOST", "轮次已不可恢复，请重新提问");
            return new QaTurnHandle(turnId, PROVIDER, MODEL);
        }
        turnWorker.put(turnId, worker);
        try {
            consumeEvents(worker, turnId, sink);
        } finally {
            turnWorker.remove(turnId);
        }
        return new QaTurnHandle(turnId, PROVIDER, MODEL);
    }

    /** 恢复轮次的落点定位：既有映射 → 单 worker 唯一解 → 多 worker 逐个探测。 */
    private String locateTurnWorker(UUID turnId) {
        String mapped = turnWorker.get(turnId);
        if (mapped != null) {
            return mapped;
        }
        if (workers.size() == 1) {
            return workers.get(0); // 404 由 consumeEvents 收口为 LOST
        }
        for (String worker : workers) {
            if (probeEvents(worker, turnId)) {
                return worker;
            }
        }
        return null;
    }

    /** 探测 worker 是否持有该轮次（打开 events 流读状态码即关，不消费事件）。 */
    private boolean probeEvents(String worker, UUID turnId) {
        try {
            HttpResponse<InputStream> response = client.send(
                    HttpRequest.newBuilder(URI.create(worker + "/v1/turns/" + turnId + "/events"))
                            .header("Accept", "text/event-stream").GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = response.body()) {
                return response.statusCode() == 200;
            }
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** @return true = 受理成功（202），调用方继续消费事件流；false = sink 已报终态 */
    private boolean postTurn(String worker, QaTurnRequest request, QaEventSink sink) {
        try {
            String body = mapper.writeValueAsString(Map.of(
                    "turnId", request.turnId().toString(),
                    "harnessSessionId", request.harnessSessionId().toString(),
                    "snapshot", mapper.readTree(request.snapshotJson()),
                    "userMessage", request.userMessage(),
                    "scopedToken", request.scopedToken() == null ? "" : request.scopedToken(),
                    "gatewayBaseUrl", gatewayBaseUrl));
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create(worker + "/v1/turns"))
                            .timeout(CALL_TIMEOUT)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 202) {
                sink.onFailed("QA_HARNESS_ERROR",
                        "sidecar rejected turn: HTTP " + response.statusCode());
                return false;
            }
            noteWorkerSuccess(worker);
            return true;
        } catch (IOException e) {
            noteWorkerFailure(worker);
            sink.onFailed("QA_UNAVAILABLE", "答疑服务暂不可用");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            sink.onFailed("QA_UNAVAILABLE", "答疑服务暂不可用");
        } catch (RuntimeException e) {
            sink.onFailed("QA_HARNESS_ERROR", "答疑服务异常: " + e.getMessage());
        }
        return false;
    }

    /** 阻塞消费 SSE；非终态断流重连 ≤3 次（Last-Event-ID 续传），仍断 → failed。 */
    private void consumeEvents(String worker, UUID turnId, QaEventSink sink) {
        long lastEventId = 0;
        for (int attempt = 0; attempt <= MAX_RECONNECTS; attempt++) {
            try {
                ConsumeOutcome outcome = streamOnce(worker, turnId, lastEventId, sink);
                noteWorkerSuccess(worker);
                lastEventId = Math.max(lastEventId, outcome.lastEventId());
                if (outcome.terminal() || outcome.cancelledLocally()) {
                    return;
                }
                log.warn("QA turn {} stream dropped (attempt {}/{}), reconnecting from event {}",
                        turnId, attempt + 1, MAX_RECONNECTS, lastEventId);
            } catch (TurnGoneException e) {
                // sidecar 已遗忘该轮次（重启/终态驱逐）——不可恢复，不重连
                noteWorkerSuccess(worker); // 404 说明 worker 活着
                log.warn("QA turn {} unknown on sidecar (404), marking lost", turnId);
                sink.onFailed("QA_TURN_LOST", "轮次已不可恢复，请重新提问");
                return;
            } catch (IOException e) {
                noteWorkerFailure(worker);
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

    private ConsumeOutcome streamOnce(String worker, UUID turnId, long lastEventId, QaEventSink sink)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(worker + "/v1/turns/" + turnId + "/events"))
                .header("Accept", "text/event-stream");
        if (lastEventId > 0) {
            builder.header("Last-Event-ID", String.valueOf(lastEventId));
        }
        HttpResponse<InputStream> response = client.send(builder.GET().build(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() == 404) {
            throw new TurnGoneException("turn unknown on sidecar");
        }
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
        // 双保险：通知 sidecar 取消 + 强关本地流（sidecar 失联时 runner 不被拖住）。
        // 路由：有映射打受理 worker；无映射（如 Runtime 重启后恢复途中）广播全部
        // worker——cancel 幂等，不持有该轮次的 worker 返回 404 无害
        String mapped = turnWorker.get(turnId);
        List<String> targets = mapped != null ? List.of(mapped) : workers;
        for (String worker : targets) {
            try {
                client.send(HttpRequest.newBuilder(URI.create(worker + "/v1/turns/" + turnId + "/cancel"))
                                .timeout(CALL_TIMEOUT)
                                .POST(HttpRequest.BodyPublishers.noBody()).build(),
                        HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                log.warn("sidecar cancel for turn {} on {} failed: {}", turnId, worker, e.getMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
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
        // 亲和路由：close 记录写在会话所在 worker 的 JSONL（共享卷下任一 worker 均可）
        String worker = router.route(harnessSessionId.toString(), unhealthyWorkers);
        try {
            client.send(HttpRequest.newBuilder(
                            URI.create(worker + "/v1/sessions/" + harnessSessionId + "/close"))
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
        // 逐 worker 探测：任一健康即 ok；探测成功同步复活（路由跳过不健康
        // worker，只能靠 health 探测重新回到服务）
        int healthy = 0;
        for (String worker : workers) {
            if (probeHealth(worker)) {
                healthy++;
                workerFailures.remove(worker);
                unhealthyWorkers.remove(worker);
            }
        }
        boolean ok = healthy > 0;
        return new HarnessHealth(ok,
                ok ? "sidecar healthy (" + healthy + "/" + workers.size() + " workers)" : "sidecar unreachable");
    }

    private boolean probeHealth(String worker) {
        try {
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create(worker + "/health"))
                            .timeout(HEALTH_TIMEOUT).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() == 200
                    && parseQuietly(response.body()).path("ok").asBoolean(false);
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** worker 连败计数 → 达阈值入不健康集合（新轮次迁移；health 探测成功复活）。 */
    private void noteWorkerFailure(String worker) {
        int failures = workerFailures.computeIfAbsent(worker, k -> new AtomicInteger())
                .incrementAndGet();
        if (failures >= WORKER_FAILURE_THRESHOLD && unhealthyWorkers.add(worker)) {
            log.warn("qa worker {} marked unhealthy after {} consecutive failures", worker, failures);
        }
    }

    private void noteWorkerSuccess(String worker) {
        if (workerFailures.remove(worker) != null) {
            unhealthyWorkers.remove(worker);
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

    /** sidecar 侧轮次已遗忘（events 404）——区别于连接失败，不可重连恢复（P5）。 */
    private static final class TurnGoneException extends IOException {
        TurnGoneException(String message) {
            super(message);
        }
    }

    /** 单条 SSE 帧累积器（id/event/data，空行派发）。 */
    private static final class SseFrame {
        private long id;
        private String event;
        private final StringBuilder data = new StringBuilder();
    }
}
