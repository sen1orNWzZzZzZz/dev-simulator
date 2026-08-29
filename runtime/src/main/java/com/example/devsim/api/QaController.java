package com.example.devsim.api;

import com.example.devsim.runtime.application.qa.QaTurnService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.devsim.shared.error.ApiException;

import java.util.UUID;

/**
 * 答疑 Agent API（ADR-002 P2，RFC §12.1 的同步裁剪版）：POST 提问返回 200
 * 终态轮次（202+streamUrl/cancel 随 P3 真实 Harness 回归）。P2 仅属主可读写
 * （他人一律 404，与 loadOwned 同款不暴露存在性）。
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
    public ApiResponse<QaTurnService.QaTurnView> ask(@PathVariable UUID id,
                                                     @RequestBody AskQaRequest body,
                                                     HttpServletRequest request) {
        if (body == null || body.commandId() == null || body.commandId().isBlank()
                || body.commandId().length() > 128
                || body.message() == null || body.message().isBlank()
                || body.message().length() > MAX_MESSAGE_CHARS) {
            throw ApiException.badRequest("QA_MESSAGE_INVALID",
                    "commandId(1-128) 与 message(1-" + MAX_MESSAGE_CHARS + ") 必填");
        }
        return ApiResponse.of(qaTurns.ask(id, currentUser.require(), body.commandId(),
                body.stepKey(), body.message()), request);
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
