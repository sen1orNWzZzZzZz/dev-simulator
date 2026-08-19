-- Dev Simulator Runtime — M1 核心表（docs §6.3 子集）
-- 关系表保存核心状态，JSONB 保存定义快照与证据扩展。

create table task_definition (
    id              uuid primary key,
    task_key        varchar(128) not null,
    title           varchar(256) not null,
    status          varchar(32)  not null,
    latest_version  varchar(32),
    package_dir     varchar(1024),
    created_at      timestamptz  not null default now(),
    updated_at      timestamptz  not null default now(),
    constraint uk_task_definition_key unique (task_key)
);

create table task_release (
    id                 uuid primary key,
    task_definition_id uuid         not null references task_definition (id),
    version            varchar(32)  not null,
    api_version        varchar(64)  not null,
    digest             varchar(64)  not null,
    definition_json    jsonb        not null,
    status             varchar(32)  not null default 'PUBLISHED',
    published_at       timestamptz  not null default now(),
    created_at         timestamptz  not null default now(),
    constraint uk_task_release_version unique (task_definition_id, version),
    constraint uk_task_release_digest unique (digest)
);

create table task_instance (
    id              uuid primary key,
    user_id         varchar(128) not null,
    release_id      uuid         not null references task_release (id),
    sandbox_id      uuid,
    status          varchar(32)  not null,
    idempotency_key varchar(128),
    started_at      timestamptz,
    completed_at    timestamptz,
    expires_at      timestamptz,
    lock_version    bigint       not null default 0,
    created_at      timestamptz  not null default now(),
    updated_at      timestamptz  not null default now(),
    constraint uk_task_instance_idem unique (user_id, idempotency_key)
);
create index idx_task_instance_user_status on task_instance (user_id, status);
create index idx_task_instance_expires on task_instance (expires_at, status);

create table step_instance (
    id              uuid primary key,
    task_instance_id uuid        not null references task_instance (id),
    step_key        varchar(128) not null,
    status          varchar(32)  not null,
    attempt_count   int          not null default 0,
    last_check_at   timestamptz,
    passed_at       timestamptz,
    created_at      timestamptz  not null default now(),
    updated_at      timestamptz  not null default now(),
    constraint uk_step_instance unique (task_instance_id, step_key)
);

create table check_execution (
    id               uuid primary key,
    task_instance_id uuid        not null references task_instance (id),
    step_instance_id uuid        references step_instance (id),
    check_key        varchar(128) not null,
    trigger_type     varchar(16) not null,
    status           varchar(16) not null,
    command_id       varchar(128),
    expected_json    jsonb,
    actual_json      jsonb,
    diagnostics_json jsonb,
    summary          varchar(1024),
    duration_ms      bigint,
    started_at       timestamptz not null default now(),
    ended_at         timestamptz,
    created_at       timestamptz not null default now(),
    constraint uk_check_command unique (task_instance_id, command_id)
);
create index idx_check_execution_step on check_execution (step_instance_id, started_at desc);
-- 同一 step/check 同时只允许一个运行中执行
create unique index uk_check_running
    on check_execution (step_instance_id, check_key)
    where status in ('QUEUED', 'RUNNING');

create table evidence (
    id                 uuid primary key,
    check_execution_id uuid         not null references check_execution (id),
    kind               varchar(32)  not null,
    summary            varchar(512) not null,
    payload_json       jsonb,
    sensitivity        varchar(32)  not null default 'PUBLIC',
    redacted           boolean      not null default false,
    created_at         timestamptz  not null default now()
);
create index idx_evidence_execution on evidence (check_execution_id);

create table sandbox_instance (
    id                     uuid primary key,
    task_instance_id       uuid        not null references task_instance (id),
    provider               varchar(64) not null,
    external_ref           varchar(256),
    status                 varchar(32) not null,
    lease_expires_at       timestamptz,
    resource_manifest_json jsonb,
    created_at             timestamptz not null default now(),
    updated_at             timestamptz not null default now(),
    constraint uk_sandbox_task_instance unique (task_instance_id),
    constraint uk_sandbox_external_ref unique (provider, external_ref)
);

create table outbox_event (
    id             uuid primary key,
    aggregate_type varchar(64)  not null,
    aggregate_id   uuid         not null,
    event_type     varchar(128) not null,
    payload_json   jsonb        not null,
    occurred_at    timestamptz  not null default now(),
    published_at   timestamptz
);
create index idx_outbox_unpublished on outbox_event (published_at, occurred_at);
