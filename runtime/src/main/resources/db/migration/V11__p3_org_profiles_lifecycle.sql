-- ADR-003 P3：阶段 C 企业与学校档案（设计文档 §6、§12.3、§13C）
-- 三类档案按 (tenant, 工号/学号/教工号) 唯一；组织归属变更走 organization_membership_history
-- 追加历史（不覆盖旧行，§6.2「部门调动应记录变更历史，不能覆盖后导致历史报表失真」）。
-- 邀请流：membership 增加 INVITED 态支持字段（§16.1-4 邀请成员 + CSV 批量导入）。

-- ---------- 员工档案（§6.2，企业租户） ----------
create table employee_profile (
    id                  uuid primary key,
    tenant_id           uuid not null references tenant (id),
    membership_id       uuid not null unique references tenant_membership (id),
    employee_no         varchar(64)  not null,
    primary_org_unit_id uuid references organization_unit (id),
    position            varchar(128),
    job_level           varchar(64),
    employment_status   varchar(16)  not null default 'ACTIVE',  -- ACTIVE / ON_LEAVE / LEFT
    joined_on           date,
    left_on             date,
    attributes_json     jsonb        not null default '{}',
    created_at          timestamptz  not null default now(),
    updated_at          timestamptz  not null default now(),
    constraint uk_employee_profile_no unique (tenant_id, employee_no)
);
create index idx_employee_profile_org on employee_profile (tenant_id, primary_org_unit_id);

-- ---------- 学生档案（§6.3，学校租户） ----------
create table student_profile (
    id                      uuid primary key,
    tenant_id               uuid not null references tenant (id),
    membership_id           uuid not null unique references tenant_membership (id),
    student_no              varchar(64)  not null,
    college_org_unit_id     uuid references organization_unit (id),
    major_org_unit_id       uuid references organization_unit (id),
    administrative_class_id uuid references organization_unit (id),
    enrollment_year         integer,
    education_level         varchar(32),
    student_status          varchar(16)  not null default 'ACTIVE',  -- ACTIVE / SUSPENDED / GRADUATED / LEFT
    attributes_json         jsonb        not null default '{}',
    created_at              timestamptz  not null default now(),
    updated_at              timestamptz  not null default now(),
    constraint uk_student_profile_no unique (tenant_id, student_no)
);
create index idx_student_profile_class on student_profile (tenant_id, administrative_class_id);

-- ---------- 教师档案（§6.4，学校租户） ----------
create table teacher_profile (
    id                  uuid primary key,
    tenant_id           uuid not null references tenant (id),
    membership_id       uuid not null unique references tenant_membership (id),
    teacher_no          varchar(64)  not null,
    primary_org_unit_id uuid references organization_unit (id),
    title               varchar(64),
    employment_type     varchar(32),
    status              varchar(16)  not null default 'ACTIVE',  -- ACTIVE / INACTIVE
    attributes_json     jsonb        not null default '{}',
    created_at          timestamptz  not null default now(),
    updated_at          timestamptz  not null default now(),
    constraint uk_teacher_profile_no unique (tenant_id, teacher_no)
);

-- ---------- 组织归属变更历史（§6.2：只追加，不改写旧行） ----------
create table organization_membership_history (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant (id),
    membership_id  uuid        not null references tenant_membership (id),
    org_unit_id    uuid        references organization_unit (id),
    field          varchar(32) not null,  -- PRIMARY / ADMINISTRATIVE_CLASS（档案的哪个归属字段）
    effective_from timestamptz not null default now(),
    effective_to   timestamptz,
    change_reason  varchar(512),
    changed_by     uuid,
    created_at     timestamptz not null default now()
);
create index idx_org_membership_history on organization_membership_history (tenant_id, membership_id);

-- ---------- 邀请流字段（membership 已有 invited_by/joined_at；补邀请令牌与接受时间） ----------
alter table tenant_membership add column invite_token varchar(64);
create unique index uk_membership_invite_token on tenant_membership (invite_token)
    where invite_token is not null;
alter table tenant_membership add column invited_at timestamptz;
alter table tenant_membership add column activated_at timestamptz;

-- ---------- 档案权限并入内置角色（V9 已播种不可改，此处追加） ----------
update role set permissions_json = permissions_json::jsonb || '["PROFILE_VIEW","PROFILE_MANAGE"]'::jsonb
where tenant_id is null and code in ('TENANT_OWNER', 'TENANT_ADMIN');
update role set permissions_json = permissions_json::jsonb || '["PROFILE_VIEW","PROFILE_MANAGE"]'::jsonb
where tenant_id is null and code = 'MEMBER_ADMIN';
update role set permissions_json = permissions_json::jsonb || '["PROFILE_VIEW"]'::jsonb
where tenant_id is null and code in ('TENANT_AUDITOR', 'INSTRUCTOR', 'COURSE_OWNER');
