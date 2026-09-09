-- ADR-003 P4：阶段 D 教学业务内核（设计文档 §7、§14）
-- 学校/企业共用通用模型（LearningProgram=课程/培训项目，Offering=开课/批次），
-- 前端按租户类型展示不同术语。全部表带 tenant_id（§9.1），assignment 存在时
-- assignment/submission/task_instance 同租户约束由服务层保证（§14）。

-- ---------- 课程/培训项目 ----------
create table learning_program (
    id          uuid primary key,
    tenant_id   uuid        not null references tenant (id),
    code        varchar(64) not null,
    name        varchar(256) not null,
    description varchar(2048),
    status      varchar(16) not null default 'ACTIVE',  -- ACTIVE / ARCHIVED
    created_by  uuid,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint uk_learning_program_code unique (tenant_id, code)
);

-- ---------- 开课/批次 ----------
create table offering (
    id          uuid primary key,
    tenant_id   uuid        not null references tenant (id),
    program_id  uuid        not null references learning_program (id),
    code        varchar(64) not null,   -- 如 2026-spring-01
    name        varchar(256) not null,
    status      varchar(16) not null default 'OPEN',    -- OPEN / CLOSED
    starts_on   date,
    ends_on     date,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint uk_offering_code unique (tenant_id, program_id, code)
);

-- ---------- 开课成员（§8.3 资源级角色挂在 offering 上，首期不展开到 membership_role） ----------
create table offering_member (
    id         uuid primary key,
    tenant_id  uuid        not null references tenant (id),
    offering_id uuid       not null references offering (id),
    user_id    uuid        not null references app_user (id),
    role       varchar(32) not null,  -- COURSE_OWNER / INSTRUCTOR / TEACHING_ASSISTANT / LEARNER / GRADER
    status     varchar(16) not null default 'ACTIVE',   -- ACTIVE / LEFT
    created_at timestamptz not null default now(),
    constraint uk_offering_member unique (tenant_id, offering_id, user_id, role)
);
create index idx_offering_member_user on offering_member (tenant_id, user_id);

-- ---------- 作业/考核任务（绑定已发布任务版本） ----------
create table assignment (
    id          uuid primary key,
    tenant_id   uuid        not null references tenant (id),
    offering_id uuid        not null references offering (id),
    title       varchar(256) not null,
    release_id  uuid        not null references task_release (id),
    instructions varchar(4096),
    due_at      timestamptz,
    max_score   int         not null default 100,
    status      varchar(16) not null default 'DRAFT',   -- DRAFT / PUBLISHED / CLOSED
    created_by  uuid,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now()
);
create index idx_assignment_offering on assignment (tenant_id, offering_id, status);

-- ---------- 提交（首期每学员每作业一条） ----------
create table submission (
    id               uuid primary key,
    tenant_id        uuid        not null references tenant (id),
    assignment_id    uuid        not null references assignment (id),
    user_id          uuid        not null references app_user (id),
    task_instance_id uuid        references task_instance (id),
    status           varchar(16) not null default 'IN_PROGRESS',  -- IN_PROGRESS / SUBMITTED / GRADED
    submitted_at     timestamptz,
    created_at       timestamptz not null default now(),
    updated_at       timestamptz not null default now(),
    constraint uk_submission_assignment_user unique (assignment_id, user_id)
);
create index idx_submission_tenant on submission (tenant_id, assignment_id);

-- ---------- 成绩（§15：修改已发布成绩必须审计） ----------
create table grade (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant (id),
    submission_id  uuid        not null unique references submission (id),
    score          numeric(6,2) not null,
    grader_user_id uuid,
    comment        varchar(2048),
    graded_at      timestamptz not null default now(),
    updated_at     timestamptz not null default now()
);

-- ---------- task_instance 教学上下文（§14） ----------
alter table task_instance add column usage_purpose varchar(32) not null default 'PERSONAL_PRACTICE';
alter table task_instance add column assignment_id uuid references assignment (id);
alter table task_instance add column submission_id uuid references submission (id);

-- ---------- 课程管理权限并入租户管理角色 ----------
update role set permissions_json = permissions_json::jsonb || '["COURSE_MANAGE"]'::jsonb
where tenant_id is null and code in ('TENANT_OWNER', 'TENANT_ADMIN');
