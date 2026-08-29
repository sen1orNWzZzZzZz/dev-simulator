-- ADR-002 P3 / D8+D4：工具调用审计表 + qa_turn 的 scoped token 两列。
-- qa_tool_audit：sidecar 每次调用 Context Gateway 只读工具落一行（ALLOW/DENY 都记），
--   与 tool-summary 事件同事务产生（audit↔event 原子一致）。append-only。
-- scoped token：sidecar 回调网关的唯一凭据（user token 在内网端点一律 401）。
--   生命周期 == turn 生命周期：sha256 落库、明文只出现在 Runtime→sidecar POST body；
--   终态即隐式吊销（校验含 status='RUNNING'），无需显式回收。

create table qa_tool_audit (
    id             uuid primary key,
    qa_turn_id     uuid         not null references qa_turn (id),
    tool           varchar(64)  not null,     -- get_task_context / get_recent_operations / get_check_evidence
    request_hash   varchar(64),               -- 请求参数的 sha256（参数本身可能含查询内容，不落明文）
    resource_scope varchar(256),              -- 触达范围描述（如 instance:xxx step:yyy，服务端解析后标注）
    result_size    integer,                   -- 响应字节数
    decision       varchar(16)  not null,     -- ALLOW / DENY
    latency_ms     bigint,
    created_at     timestamptz  not null default now()
);
create index idx_qa_tool_audit_turn on qa_tool_audit (qa_turn_id, created_at);

alter table qa_turn add column scoped_token_hash varchar(64);
alter table qa_turn add column scoped_token_expires_at timestamptz;
create unique index uk_qa_turn_scoped_token on qa_turn (scoped_token_hash) where scoped_token_hash is not null;
