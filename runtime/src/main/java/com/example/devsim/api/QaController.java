package com.example.devsim.api;

import com.example.devsim.runtime.application.qa.QaTurnService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.devsim.shared.error.ApiException;

import java.util.Map;
import java.util.UUID;

/**
 * 答疑 Agent API（ADR-002 P3，RFC §12.1）：POST 提问 → 202 {qaSessionId,
 * turnId, streamUrl} 异步执行；终态重放 → 200 完整轮次（replayed=true）；
 * SSE 挂接事件流（Last-Event-ID 断线重放；EventSource 不能设 header →
 * 仅此路径放行 ?token= query 参数，沿用 WS 握手先例）。P3 仍仅属主可读写。
 */
@RestController
@RequestMapping("/api")
@Profile("!cli")
public class QaController {

    private static final int MAX_MESSAGE_CHARS = 4000;

    private final QaTurnService qaTurns;
    private final CurrentUser currentUser;

    public QaController(QaTurnService qaTurns, CurrentUser currentUser) {
        this.qaTurns = qaTurns;
        this.currentUser = currentUser;
    }

    @PostMapping("/task-instances/{id}/qa/turns")
    public ResponseEntity<ApiResponse<?>> ask(@PathVariable UUID id,
                                              @RequestBody AskQaRequest body,
                                              HttpServletRequest request) {
        if (body == null || body.commandId() == null || body.commandId().isBlank()
                || body.commandId().length() > 128
                || body.message() == null || body.message().isBlank()
                || body.message().length() > MAX_MESSAGE_CHARS) {
            throw ApiException.badRequest("QA_MESSAGE_INVALID",
                    "commandId(1-128) 与 message(1-" + MAX_MESSAGE_CHARS + ") 必填");
        }
        QaTurnService.AskOutcome outcome = qaTurns.ask(id, currentUser.require(),
                body.commandId(), body.stepKey(), body.message());
        if (outcome.isReplay()) {
            return ResponseEntity.ok(ApiResponse.of(outcome.replayedView(), request));
        }
        return ResponseEntity.accepted().body(ApiResponse.of(outcome.accepted(), request));
    }

    /** SSE 事件流（started/token/tool-summary/completed|failed|cancelled）。 */
    @GetMapping("/task-instances/{id}/qa/turns/{turnId}/events")
    public SseEmitter events(@PathVariable UUID id, @PathVariable UUID turnId,
                             @RequestHeader(value = "Last-Event-ID", required = false) Long lastEventId) {
        return qaTurns.attachEvents(id, turnId, currentUser.require(),
                lastEventId == null ? 0 : lastEventId);
    }

    /** 取消轮次（同步 200；对 sidecar 的取消透传是 best-effort）。 */
    @PostMapping("/task-instances/{id}/qa/turns/{turnId}/cancel")
    public ApiResponse<Map<String, Object>> cancel(@PathVariable UUID id,
                                                   @PathVariable UUID turnId,
                                                   HttpServletRequest request) {
        return ApiResponse.of(qaTurns.cancelTurn(id, turnId, currentUser.require()), request);
    }

    /** 会话元数据 + 消息回放；未提问过返回 sessionId=null 的空会话（200）。 */
    @GetMapping("/task-instances/{id}/qa/session")
    public ApiResponse<QaTurnService.QaSessionView> session(@PathVariable UUID id,
                                                            HttpServletRequest request) {
        return ApiResponse.of(qaTurns.sessionView(id, currentUser.require()), request);
    }

    public record AskQaRequest(String commandId, String stepKey, String message) {
    }
}
