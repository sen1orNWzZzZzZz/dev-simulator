-- Dev Simulator Runtime — M2：认证、评审流、租约预警（docs §9.1 / §13.2）
-- 评审动作全部落 task_review 审计；已发布版本不可变由 digest UK + 状态机保证。

create table app_user (
    id            uuid primary key,
    username      varchar(64)  not null,
    password_hash varchar(100) not null,
    role          varchar(32)  not null,
    display_name  varchar(128),
    disabled      boolean      not null default false,
    created_at    timestamptz  not null default now(),
    updated_at    timestamptz  not null default now(),
    constraint uk_app_user_name unique (username),
    constraint ck_app_user_role check (role in
        ('STUDENT', 'INSTRUCTOR', 'TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN'))
);

-- 不透明 token 会话（M2 克制方案：可撤销、无密钥管理；JWT/refresh 留后续）
create table auth_session (
    token      varchar(64) primary key,
    user_id    uuid        not null references app_user (id),
    expires_at timestamptz not null,
    created_at timestamptz not null default now()
);
create index idx_auth_session_user on auth_session (user_id);
create index idx_auth_session_expires on auth_session (expires_at);

-- 评审审计：每次动作一行（提交/自动校验结果/通过/驳回/弃用/归档）
create table task_review (
    id          uuid primary key,
    release_id  uuid         not null references task_release (id),
    action      varchar(32)  not null,
    actor       varchar(64)  not null,
    from_status varchar(32)  not null,
    to_status   varchar(32)  not null,
    comment     varchar(1024),
    report_json jsonb,
    created_at  timestamptz  not null default now()
);
create index idx_task_review_release on task_review (release_id, created_at);

-- M2 起 release 先落 DRAFT 候选，发布时才写 published_at
alter table task_release alter column published_at drop not null;
alter table task_release alter column status set default 'DRAFT';

-- 租约预警只发一次（重启不重复）
alter table task_instance add column lease_warning_sent boolean not null default false;
