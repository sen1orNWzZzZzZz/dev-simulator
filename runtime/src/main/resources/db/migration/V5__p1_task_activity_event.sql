-- ADR-002 P1 / D5：操作事件追加表 —— 答疑 Agent、审计与学习分析共用的可信操作时间线。
-- 事件来源四类：CHECK_ENGINE / LIFECYCLE（PLATFORM 可信）、UI（USER_REPORTED）、SHELL_HOOK（UNTRUSTED，只供答疑永不评分）。
-- cursor 用 identity 由 DB 保证单调（本库首个 DB 生成列：append-only 无回写，应用侧零协调；
-- rollback 产生的空洞对 afterCursor > 语义无害）。时间线重建一律按 cursor 排序，occurred_at 仅作展示。

create table task_activity_event (
    id               uuid primary key,
    cursor           bigint       not null generated always as identity,
    task_instance_id uuid         not null references task_instance (id),
    user_id          varchar(128) not null,
    step_key         varchar(128),                 -- null = 实例级事件（finalChecks / 生命周期）
    event_type       varchar(64)  not null,        -- terminal.command.started/completed / step.selected / check.requested/completed / sandbox.*
    source           varchar(16)  not null,        -- SHELL_HOOK / UI / CHECK_ENGINE / LIFECYCLE
    trust            varchar(16)  not null,        -- PLATFORM / USER_REPORTED / UNTRUSTED
    event_id         varchar(64)  not null,        -- 源侧幂等键（shell hook uuid / 客户端 uuid / 平台生成）
    payload_json     jsonb,                        -- 已脱敏，<=4KiB
    occurred_at      timestamptz  not null,        -- 源侧时间（UNTRUSTED 源不可信）
    ingested_at      timestamptz  not null default now(),
    constraint uk_activity_event unique (task_instance_id, event_id)
);

-- uk 与 idx 前缀相同是有意的：uk 第二列 event_id 是随机值，服务幂等去重；
-- idx 第二列 cursor 服务 WHERE task_instance_id=? AND cursor>? ORDER BY cursor 的有序范围分页。
create index idx_activity_instance_cursor on task_activity_event (task_instance_id, cursor);
