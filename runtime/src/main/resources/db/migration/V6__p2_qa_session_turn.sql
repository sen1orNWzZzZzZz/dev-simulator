-- ADR-002 P2 / D2+D8：答疑会话骨架 —— qa_session（业务键 user+instance+policy 唯一）
-- 与 qa_turn（command_id 幂等、每 session 至多一个 RUNNING 轮次）。
-- harness_session_id 是发往 Agent 侧的唯一标识：随机 UUID，永不暴露 user/task 主键。
-- qa_tool_audit 推迟到 P3（stub 零工具调用，上下文证据由 qa_turn 快照 hash + cursor 区间承载）。

create table qa_session (
    id                   uuid primary key,          -- 应用生成
    user_id              varchar(128) not null,
    task_instance_id     uuid         not null references task_instance (id),
    task_release_id      uuid         not null,
    task_release_digest  varchar(128) not null,     -- 创建会话时冻结的发布 digest
    harness_session_id   uuid         not null unique,  -- 随机 UUID，Agent 侧只见它
    agent_policy_version varchar(32)  not null,     -- 业务键之一：策略升级即新会话
    status               varchar(16)  not null,     -- ACTIVE / CLOSED / EXPIRED / ERROR
    last_activity_cursor bigint,                    -- 上次轮次消费到的操作事件游标
    last_turn_at         timestamptz,
    created_at           timestamptz  not null default now(),
    closed_at            timestamptz,
    lock_version         bigint       not null default 0,
    constraint uk_qa_session unique (user_id, task_instance_id, agent_policy_version)
);
-- uk_qa_session 前导两列已覆盖 WHERE user_id=? AND task_instance_id=? 的等值查询，不另加索引。

create table qa_turn (
    id                     uuid primary key,
    qa_session_id          uuid         not null references qa_session (id),
    command_id             varchar(128) not null,   -- 客户端幂等键（双击/断网重试）
    step_key               varchar(128),            -- 提问时的当前步骤（可为空）
    user_message           text         not null,
    assistant_message      text,
    context_snapshot_hash  varchar(64),             -- QaContextSnapshot v1 的 sha256（D8 证据）
    from_cursor            bigint,                  -- 本轮消费的操作事件窗口
    to_cursor              bigint,
    policy_version         varchar(32)  not null,
    max_hint_level         varchar(32),             -- 本轮生效的提示阶梯上限（P2 恒 diagnostic）
    model_provider         varchar(32),
    model                  varchar(64),
    finish_reason          varchar(32),             -- STUB / STUB_REFUSAL / STOP / ERROR ...
    prompt_tokens          integer,
    completion_tokens      integer,
    latency_ms             bigint,
    status                 varchar(16)  not null,   -- RUNNING / COMPLETED / FAILED / CANCELLED
    error_code             varchar(64),
    created_at             timestamptz  not null default now(),
    completed_at           timestamptz,
    lock_version           bigint       not null default 0,
    constraint uk_qa_turn_command unique (qa_session_id, command_id)
);

-- 每 session 至多一个活跃轮次（409 QA_TURN_IN_PROGRESS 的数据库兜底）：
-- 必须配合 TX-A 先提交 RUNNING 行才对并发可见（见 QaTurnCommand）。
create unique index uk_qa_turn_active on qa_turn (qa_session_id) where status = 'RUNNING';

-- 会话消息列表按时间正序回放。
create index idx_qa_turn_session on qa_turn (qa_session_id, created_at);
