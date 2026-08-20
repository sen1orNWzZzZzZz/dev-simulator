package com.example.devsim.api.ws;

import com.example.devsim.runtime.infrastructure.TaskInstanceEntity;
import com.example.devsim.runtime.infrastructure.TaskInstanceRepository;
import com.example.devsim.sandbox.application.SandboxCoordinator;
import com.example.devsim.sandbox.domain.SandboxHandle;
import com.example.devsim.sandbox.domain.TerminalChannel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * /ws/terminal/{instanceId} — bidirectional PTY bridge (docs §12.3).
 * Binary frames carry stdin/stdout bytes; text frames carry JSON control messages
 * ({type: resize|ping|close}). Reconnects create a fresh exec (M1 policy).
 */
@Component
@Profile("!cli")
public class TerminalWebSocketHandler extends AbstractWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(TerminalWebSocketHandler.class);

    private final TaskInstanceRepository instances;
    private final SandboxCoordinator sandboxCoordinator;
    private final ObjectMapper objectMapper;

    public TerminalWebSocketHandler(TaskInstanceRepository instances,
                                    SandboxCoordinator sandboxCoordinator, ObjectMapper objectMapper) {
        this.instances = instances;
        this.sandboxCoordinator = sandboxCoordinator;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        UUID instanceId = instanceId(session);
        Optional<TaskInstanceEntity> instance = instances.findById(instanceId);
        if (instance.isEmpty() || !"RUNNING".equals(instance.get().getStatus())) {
            session.close(CloseStatus.NOT_ACCEPTABLE.withReason("instance not RUNNING"));
            return;
        }
        if (!AuthHandshakeInterceptor.canOperate(session.getAttributes(), instance.get())) {
            // 横向越权防护：终端是写通道，仅实例属主或平台管理员可连
            session.close(CloseStatus.POLICY_VIOLATION.withReason("not the instance owner"));
            return;
        }
        Optional<SandboxHandle> handle = sandboxCoordinator.handleFor(instanceId);
        if (handle.isEmpty()) {
            session.close(CloseStatus.SERVER_ERROR.withReason("sandbox unavailable"));
            return;
        }
        TerminalChannel channel = sandboxCoordinator.provider().openTerminal(handle.get(),
                new TerminalChannel.Listener() {
                    @Override
                    public void onOutput(byte[] data) {
                        send(session, data);
                    }

                    @Override
                    public void onClosed(String reason) {
                        try {
                            session.close(CloseStatus.NORMAL.withReason(reason));
                        } catch (IOException ignored) {
                            // session already gone
                        }
                    }
                });
        session.getAttributes().put("channel", channel);
        log.info("Terminal attached to instance {}", instanceId);
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession session, BinaryMessage message) {
        TerminalChannel channel = channel(session);
        if (channel != null) {
            byte[] data = new byte[message.getPayload().remaining()];
            message.getPayload().get(data);
            channel.send(data);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode msg = objectMapper.readTree(message.getPayload());
        String type = msg.path("type").asText("");
        switch (type) {
            case "resize" -> {
                TerminalChannel channel = channel(session);
                if (channel != null) {
                    channel.resize(msg.path("cols").asInt(80), msg.path("rows").asInt(24));
                }
            }
            case "ping" -> session.sendMessage(new TextMessage("{\"type\":\"pong\"}"));
            case "close" -> session.close(CloseStatus.NORMAL);
            default -> log.debug("Unknown terminal control frame: {}", type);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        TerminalChannel channel = channel(session);
        if (channel != null) {
            channel.close();
        }
    }

    private void send(WebSocketSession session, byte[] data) {
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new BinaryMessage(data));
                }
            }
        } catch (IOException e) {
            log.debug("Terminal send failed: {}", e.getMessage());
        }
    }

    private static TerminalChannel channel(WebSocketSession session) {
        return (TerminalChannel) session.getAttributes().get("channel");
    }

    private static UUID instanceId(WebSocketSession session) {
        String path = session.getUri() == null ? "" : session.getUri().getPath();
        return UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
    }
}
