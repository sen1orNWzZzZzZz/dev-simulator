package com.example.devsim.runtime.application.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HttpQaAgentHarness 协议测试：com.sun.net.httpserver 假 sidecar——
 * 事件映射、Last-Event-ID 断线重连、cancel 透传 + 本地流强关、health。
 */
class HttpQaAgentHarnessTest {

    private HttpServer server;
    private String baseUrl;
    private HttpQaAgentHarness harness;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // 默认 executor 串行：长挂的 events 处理器会阻塞 cancel 等其他请求
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        harness = new HttpQaAgentHarness(new ObjectMapper(), baseUrl, "", "http://gateway.test");
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static QaAgentHarness.QaTurnRequest request(UUID turnId) {
        return new QaAgentHarness.QaTurnRequest(turnId, UUID.randomUUID(),
                "{\"currentStep\":null}", "怎么弄？", "scoped-token-x", "http://gateway.test");
    }

    private static void json(com.sun.net.httpserver.HttpExchange ex, int status, String body)
            throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Test
    void eventsMapToSinkInOrder() {
        server.createContext("/v1/turns", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/turns")) {
                json(ex, 202, "{}");
                return;
            }
            if (path.endsWith("/events")) {
                String sse = """
                        id: 1
                        event: started
                        data: {}

                        id: 2
                        event: token
                        data: {"text": "段一"}

                        id: 3
                        event: token
                        data: {"text": "段二"}

                        id: 4
                        event: tool-summary
                        data: {"tool": "get_task_context"}

                        id: 5
                        event: completed
                        data: {"assistantMessage": "段一\\n段二", "finishReason": "STUB", "promptTokens": 3, "completionTokens": 4}

                        """;
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            json(ex, 404, "{}");
        });
        server.start();

        CollectingQaEventSink sink = new CollectingQaEventSink();
        harness.startTurn(request(UUID.randomUUID()), sink);

        assertThat(sink.isStarted()).isTrue();
        assertThat(sink.tokens()).containsExactly("段一", "段二");
        assertThat(sink.result()).isNotNull();
        assertThat(sink.result().assistantMessage()).isEqualTo("段一\n段二");
        assertThat(sink.result().finishReason()).isEqualTo("STUB");
        assertThat(sink.result().promptTokens()).isEqualTo(3);
        assertThat(sink.result().completionTokens()).isEqualTo(4);
        // tool-summary 不由 harness 转发（Runtime 网关直发），也不中断后续事件
        assertThat(sink.failedCode()).isNull();
    }

    @Test
    void reconnectsWithLastEventIdAfterDrop() {
        AtomicInteger eventsCalls = new AtomicInteger();
        List<String> lastEventIds = new CopyOnWriteArrayList<>();
        // 第一次连接发 id 1-2 后断流；第二次必须带 Last-Event-ID: 2
        server.createContext("/v1/turns", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/turns")) {
                json(ex, 202, "{}");
                return;
            }
            if (path.endsWith("/events")) {
                eventsCalls.incrementAndGet();
                lastEventIds.add(ex.getRequestHeaders().getFirst("Last-Event-ID"));
                String sse = eventsCalls.get() == 1
                        ? "id: 1\nevent: started\ndata: {}\n\nid: 2\nevent: token\ndata: {\"text\": \"半段\"}\n\n"
                        : "id: 3\nevent: completed\ndata: {\"assistantMessage\": \"半段\", \"finishReason\": \"STUB\", \"promptTokens\": 0, \"completionTokens\": 0}\n\n";
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            json(ex, 404, "{}");
        });
        server.start();

        CollectingQaEventSink sink = new CollectingQaEventSink();
        harness.startTurn(request(UUID.randomUUID()), sink);

        assertThat(eventsCalls.get()).isEqualTo(2);
        assertThat(lastEventIds.get(0)).isNull();
        assertThat(lastEventIds.get(1)).isEqualTo("2");
        assertThat(sink.result()).isNotNull();
        assertThat(sink.failedCode()).isNull();
    }

    @Test
    void exhaustedReconnectsYieldDisconnectedFailure() {
        server.createContext("/v1/turns", ex -> {
            if ("POST".equals(ex.getRequestMethod()) && ex.getRequestURI().getPath().equals("/v1/turns")) {
                json(ex, 202, "{}");
                return;
            }
            // events 永远只发 started 就断
            byte[] bytes = "id: 1\nevent: started\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();

        CollectingQaEventSink sink = new CollectingQaEventSink();
        harness.startTurn(request(UUID.randomUUID()), sink);

        assertThat(sink.failedCode()).isEqualTo("QA_HARNESS_DISCONNECTED");
        assertThat(sink.result()).isNull();
    }

    @Test
    void cancelPostsToSidecarAndClosesLocalStream() throws Exception {
        CountDownLatch cancelReceived = new CountDownLatch(1);
        CountDownLatch streamOpened = new CountDownLatch(1);
        server.createContext("/v1/turns", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/turns")) {
                json(ex, 202, "{}");
                return;
            }
            if ("POST".equals(ex.getRequestMethod()) && path.endsWith("/cancel")) {
                cancelReceived.countDown();
                json(ex, 200, "{}");
                return;
            }
            if (path.endsWith("/events")) {
                // 永不结束的流（等 cancel 强关）
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, 0);
                streamOpened.countDown();
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            json(ex, 404, "{}");
        });
        server.start();

        UUID turnId = UUID.randomUUID();
        CollectingQaEventSink sink = new CollectingQaEventSink();
        Thread turnThread = new Thread(() -> harness.startTurn(request(turnId), sink));
        turnThread.start();
        assertThat(streamOpened.await(5, TimeUnit.SECONDS)).isTrue();

        harness.cancelTurn(turnId);

        assertThat(cancelReceived.await(5, TimeUnit.SECONDS)).isTrue();
        turnThread.join(10_000);
        assertThat(turnThread.isAlive()).isFalse(); // 本地流被强关，runner 不被拖住
    }

    @Test
    void healthReflectsSidecar() {
        server.createContext("/health", ex -> json(ex, 200, "{\"ok\": true}"));
        server.start();
        assertThat(harness.health().ok()).isTrue();

        server.stop(0);
        assertThat(harness.health().ok()).isFalse();
    }

    @Test
    void resumeReplaysFullBufferWithoutPostingTurn() {
        // P5 回放恢复：只挂 events 流（Last-Event-ID 从 0 全量重放），不重发 POST /v1/turns
        AtomicInteger postCalls = new AtomicInteger();
        server.createContext("/v1/turns", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/turns")) {
                postCalls.incrementAndGet();
                json(ex, 202, "{}");
                return;
            }
            if (path.endsWith("/events")) {
                String sse = """
                        id: 1
                        event: started
                        data: {}

                        id: 2
                        event: token
                        data: {"text": "前半"}

                        id: 3
                        event: completed
                        data: {"assistantMessage": "前半", "finishReason": "STUB", "promptTokens": 0, "completionTokens": 0}

                        """;
                byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            json(ex, 404, "{}");
        });
        server.start();

        CollectingQaEventSink sink = new CollectingQaEventSink();
        QaAgentHarness.QaTurnHandle handle = harness.resumeTurn(UUID.randomUUID(), sink);

        assertThat(postCalls.get()).isZero();
        assertThat(handle.provider()).isEqualTo(HttpQaAgentHarness.PROVIDER);
        assertThat(sink.isStarted()).isTrue();
        assertThat(sink.tokens()).containsExactly("前半");
        assertThat(sink.result()).isNotNull();
        assertThat(sink.failedCode()).isNull();
    }

    @Test
    void resumeOnUnknownTurnYieldsLostWithoutReconnect() {
        // sidecar 已遗忘（重启/驱逐）→ QA_TURN_LOST，且不做无意义重连
        AtomicInteger eventsCalls = new AtomicInteger();
        server.createContext("/v1/turns", ex -> {
            if (ex.getRequestURI().getPath().endsWith("/events")) {
                eventsCalls.incrementAndGet();
            }
            json(ex, 404, "{}");
        });
        server.start();

        CollectingQaEventSink sink = new CollectingQaEventSink();
        harness.resumeTurn(UUID.randomUUID(), sink);

        assertThat(sink.failedCode()).isEqualTo("QA_TURN_LOST");
        assertThat(eventsCalls.get()).isEqualTo(1);
    }

    /** 最小假 sidecar：受理/事件流/取消/health（P5 多 worker 路由测试用）。 */
    private static void stubSidecar(HttpServer srv, AtomicInteger postCount, AtomicInteger cancelCount) {
        srv.createContext("/v1/turns", ex -> {
            String path = ex.getRequestURI().getPath();
            if ("POST".equals(ex.getRequestMethod()) && path.equals("/v1/turns")) {
                postCount.incrementAndGet();
                json(ex, 202, "{}");
                return;
            }
            if ("POST".equals(ex.getRequestMethod()) && path.endsWith("/cancel")) {
                cancelCount.incrementAndGet();
                json(ex, 200, "{}");
                return;
            }
            if (path.endsWith("/events")) {
                byte[] bytes = ("id: 1\nevent: started\ndata: {}\n\n"
                        + "id: 2\nevent: completed\ndata: {\"assistantMessage\": \"答\","
                        + " \"finishReason\": \"STUB\", \"promptTokens\": 0, \"completionTokens\": 0}\n\n")
                        .getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "text/event-stream");
                ex.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(bytes);
                }
                return;
            }
            json(ex, 404, "{}");
        });
        srv.createContext("/health", ex -> json(ex, 200, "{\"ok\": true}"));
    }

    @Test
    void multiWorkerAffinityFailoverAndCancelBroadcast() throws IOException {
        // P5 worker 池：同 session 亲和同 worker；主节点连败入不健康后新轮次迁移；
        // 无映射的 cancel 广播全部 worker（Runtime 重启后恢复途中的取消场景）
        HttpServer server2 = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server2.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
        AtomicInteger posts1 = new AtomicInteger(), posts2 = new AtomicInteger();
        AtomicInteger cancels1 = new AtomicInteger(), cancels2 = new AtomicInteger();
        stubSidecar(server, posts1, cancels1);
        stubSidecar(server2, posts2, cancels2);
        server.start();
        server2.start();
        try {
            String url2 = "http://127.0.0.1:" + server2.getAddress().getPort();
            HttpQaAgentHarness multi = new HttpQaAgentHarness(new ObjectMapper(),
                    baseUrl, baseUrl + "," + url2, "http://gateway.test");
            // 确定性哈希可复现：找一个亲和到 server1 的会话
            QaWorkerRouter probe = new QaWorkerRouter(List.of(baseUrl, url2));
            UUID session1 = null;
            for (int i = 0; i < 100_000 && session1 == null; i++) {
                UUID candidate = UUID.randomUUID();
                if (probe.primaryOf(candidate.toString()).equals(baseUrl)) {
                    session1 = candidate;
                }
            }
            assertThat(session1).isNotNull();

            CollectingQaEventSink sink = new CollectingQaEventSink();
            multi.startTurn(new QaAgentHarness.QaTurnRequest(
                    UUID.randomUUID(), session1, "{}", "q", "", ""), sink);
            assertThat(posts1.get()).isEqualTo(1);
            assertThat(posts2.get()).isZero();
            assertThat(sink.result()).isNotNull();

            // 无映射 cancel（轮次已终态，turnWorker 已清）→ 广播全部 worker
            multi.cancelTurn(UUID.randomUUID());
            assertThat(cancels1.get()).isEqualTo(1);
            assertThat(cancels2.get()).isEqualTo(1);

            // server1 挂掉：连败 3 轮次入不健康集合（postTurn 失败即终态，不再重连消费，
            // 每轮次计一次失败）→ 同 session 第 4 个轮次迁移 server2
            server.stop(0);
            for (int i = 0; i < 3; i++) {
                multi.startTurn(new QaAgentHarness.QaTurnRequest(
                        UUID.randomUUID(), session1, "{}", "q", "", ""), new CollectingQaEventSink());
            }
            CollectingQaEventSink migrated = new CollectingQaEventSink();
            multi.startTurn(new QaAgentHarness.QaTurnRequest(
                    UUID.randomUUID(), session1, "{}", "q", "", ""), migrated);
            assertThat(posts2.get()).isEqualTo(1);
            assertThat(migrated.result()).isNotNull();
        } finally {
            server2.stop(0);
        }
    }
}
