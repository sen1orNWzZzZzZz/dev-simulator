package com.example.devsim.runtime.infrastructure;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * 答疑轮次（ADR-002 D8）：一次提问一行。command_id 是客户端幂等键
 * （uk_qa_turn_command，重放直接返回原轮次）；每 session 至多一个 RUNNING
 * （部分唯一索引 uk_qa_turn_active）。先以 RUNNING 提交（TX-A），
 * harness 在事务外执行，终态由 TX-B 回写——可变聚合，带 @Version。
 */
@Entity
@Table(name = "qa_turn")
public class QaTurnEntity {

    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    /** P3 取消端点接入后使用；P2 不产生该状态（保留枚举避免改库）。 */
    public static final String STATUS_CANCELLED = "CANCELLED";

    @Id
    private UUID id;

    /** ADR-003：冗余自 qa_session。 */
    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "qa_session_id", nullable = false)
    private UUID qaSessionId;

    /** 客户端幂等键（双击/断网重试不重复执行）。 */
    @Column(name = "command_id", nullable = false)
    private String commandId;

    /** 提问时的当前步骤（可为空：未选步骤/无进行中步骤）。 */
    @Column(name = "step_key")
    private String stepKey;

    @Column(name = "user_message", nullable = false, columnDefinition = "text")
    private String userMessage;

    @Column(name = "assistant_message", columnDefinition = "text")
    private String assistantMessage;

    /** QaContextSnapshot v1 的 sha256（D8 可审计性证据：本轮 Agent 看到了什么）。 */
    @Column(name = "context_snapshot_hash")
    private String contextSnapshotHash;

    @Column(name = "from_cursor")
    private Long fromCursor;

    @Column(name = "to_cursor")
    private Long toCursor;

    @Column(name = "policy_version", nullable = false)
    private String policyVersion;

    /** 本轮生效的提示阶梯上限（D1：P2 恒 diagnostic）。 */
    @Column(name = "max_hint_level")
    private String maxHintLevel;

    @Column(name = "model_provider")
    private String modelProvider;

    @Column(name = "model")
    private String model;

    @Column(name = "finish_reason")
    private String finishReason;

    @Column(name = "prompt_tokens")
    private Integer promptTokens;

    @Column(name = "completion_tokens")
    private Integer completionTokens;

    @Column(name = "latency_ms")
    private Long latencyMs;

    /** RUNNING / COMPLETED / FAILED / CANCELLED */
    @Column(nullable = false)
    private String status;

    @Column(name = "error_code")
    private String errorCode;

    /** P4 输出 guard 命中规则 ID（QA-GUARD-*，逗号拼接；null=未命中）。 */
    @Column(name = "guard_rule")
    private String guardRule;

    /** sidecar 回调 Context Gateway 的 scoped token（sha256，明文不落库）。 */
    @Column(name = "scoped_token_hash")
    private String scopedTokenHash;

    @Column(name = "scoped_token_expires_at")
    private Instant scopedTokenExpiresAt;

    @Version
    @Column(name = "lock_version", nullable = false)
    private long lockVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "completed_at")
    private Instant completedAt;

    protected QaTurnEntity() {
    }

    public QaTurnEntity(UUID id, UUID tenantId, UUID qaSessionId, String commandId, String stepKey,
                        String userMessage, String policyVersion) {
        this.id = id;
        this.tenantId = tenantId;
        this.qaSessionId = qaSessionId;
        this.commandId = commandId;
        this.stepKey = stepKey;
        this.userMessage = userMessage;
        this.policyVersion = policyVersion;
        this.status = STATUS_RUNNING;
    }

    public UUID getId() { return id; }
    public UUID getTenantId() { return tenantId; }
    public UUID getQaSessionId() { return qaSessionId; }
    public String getCommandId() { return commandId; }
    public String getStepKey() { return stepKey; }
    public String getUserMessage() { return userMessage; }
    public String getAssistantMessage() { return assistantMessage; }
    public String getContextSnapshotHash() { return contextSnapshotHash; }
    public Long getFromCursor() { return fromCursor; }
    public Long getToCursor() { return toCursor; }
    public String getPolicyVersion() { return policyVersion; }
    public String getMaxHintLevel() { return maxHintLevel; }
    public String getModelProvider() { return modelProvider; }
    public String getModel() { return model; }
    public String getFinishReason() { return finishReason; }
    public Integer getPromptTokens() { return promptTokens; }
    public Integer getCompletionTokens() { return completionTokens; }
    public Long getLatencyMs() { return latencyMs; }
    public String getStatus() { return status; }
    public String getErrorCode() { return errorCode; }
    public String getGuardRule() { return guardRule; }
    public String getScopedTokenHash() { return scopedTokenHash; }
    public Instant getScopedTokenExpiresAt() { return scopedTokenExpiresAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getCompletedAt() { return completedAt; }

    /** TX-A 内签发 scoped token（只存 hash；终态即隐式吊销）。 */
    public void issueScopedToken(String tokenHash, Instant expiresAt) {
        this.scopedTokenHash = tokenHash;
        this.scopedTokenExpiresAt = expiresAt;
    }

    /** TX-B 成功回写（终态只写一次，调用方保证）。 */
    public void complete(String assistantMessage, String snapshotHash, Long fromCursor, Long toCursor,
                         String maxHintLevel, String modelProvider, String model, String finishReason,
                         int promptTokens, int completionTokens, long latencyMs) {
        this.assistantMessage = assistantMessage;
        this.contextSnapshotHash = snapshotHash;
        this.fromCursor = fromCursor;
        this.toCursor = toCursor;
        this.maxHintLevel = maxHintLevel;
        this.modelProvider = modelProvider;
        this.model = model;
        this.finishReason = finishReason;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.latencyMs = latencyMs;
        this.status = STATUS_COMPLETED;
        this.completedAt = Instant.now();
    }

    /** TX-B 失败回写 / 孤儿轮次清理（best-effort，见 QaTurnCompleter）。 */
    public void fail(String errorCode) {
        this.errorCode = errorCode;
        this.status = STATUS_FAILED;
        this.completedAt = Instant.now();
    }

    /** 输出 guard 命中（P4）：FAILED + 规则 ID 留痕。 */
    public void failWithGuard(String errorCode, String guardRule) {
        fail(errorCode);
        this.guardRule = guardRule;
    }

    /** 用户取消（ADR-002 P3）；非 RUNNING 时调用方跳过。 */
    public void cancel() {
        this.status = STATUS_CANCELLED;
        this.completedAt = Instant.now();
    }
}
