-- ADR-003 P1：租户底座（docs/multi-tenant-user-system-design.md §5/§13 阶段 A）
-- User 是全局身份，Tenant 是数据边界，Membership 表达归属，Role/MembershipRole 表达权限。
-- 本迁移同时回填：每个存量用户获得个人租户 + PERSONAL_OWNER + 旧全局角色映射的资源角色。

create table tenant (
    id             uuid primary key,
    code           varchar(64)  not null,
    name           varchar(256) not null,
    type           varchar(32)  not null,
    owner_user_id  uuid,
    status         varchar(32)  not null default 'ACTIVE',
    edition        varchar(64)  not null default 'COMMUNITY',
    settings_json  jsonb        not null default '{}'::jsonb,
    created_at     timestamptz  not null default now(),
    updated_at     timestamptz  not null default now(),
    constraint uk_tenant_code unique (code),
    constraint ck_tenant_type check (type in ('PERSONAL', 'ENTERPRISE', 'EDUCATION')),
    constraint ck_tenant_status check (status in ('PENDING', 'ACTIVE', 'SUSPENDED', 'CLOSED'))
);

-- 租户能力开关（§4.2）：类型只决定默认集，运行期以此表为准
create table tenant_capability (
    tenant_id   uuid        not null references tenant (id),
    capability  varchar(64) not null,
    granted_at  timestamptz not null default now(),
    constraint pk_tenant_capability primary key (tenant_id, capability)
);

-- 角色定义：tenant_id 为空为平台内置角色（首期固定内置，不做自定义角色编辑器）
create table role (
    id               uuid primary key,
    tenant_id        uuid references tenant (id),
    code             varchar(64)  not null,
    name             varchar(128) not null,
    level            varchar(16)  not null,
    permissions_json jsonb        not null default '[]'::jsonb,
    built_in         boolean      not null default false,
    created_at       timestamptz  not null default now(),
    constraint uk_role_code unique (tenant_id, code),
    constraint ck_role_level check (level in ('PLATFORM', 'TENANT', 'RESOURCE'))
);

create table tenant_membership (
    id          uuid primary key,
    tenant_id   uuid        not null references tenant (id),
    user_id     uuid        not null references app_user (id),
    member_type varchar(32) not null,
    status      varchar(32) not null default 'ACTIVE',
    invited_by  uuid,
    joined_at   timestamptz,
    left_at     timestamptz,
    created_at  timestamptz not null default now(),
    updated_at  timestamptz not null default now(),
    constraint uk_membership unique (tenant_id, user_id),
    constraint ck_member_type check (member_type in ('INDIVIDUAL', 'EMPLOYEE', 'STUDENT', 'TEACHER', 'EXTERNAL')),
    constraint ck_member_status check (status in ('INVITED', 'ACTIVE', 'SUSPENDED', 'LEFT'))
);
create index idx_membership_user on tenant_membership (user_id, status);

create table membership_role (
    id            uuid primary key,
    membership_id uuid        not null references tenant_membership (id),
    role_id       uuid        not null references role (id),
    scope_type    varchar(32) not null default 'TENANT',
    scope_id      uuid,
    granted_by    uuid,
    starts_at     timestamptz,
    expires_at    timestamptz,
    created_at    timestamptz not null default now(),
    constraint uk_membership_role unique (membership_id, role_id, scope_type, scope_id),
    constraint ck_scope_type check (scope_type in
        ('TENANT', 'ORG_UNIT', 'COURSE', 'OFFERING', 'ASSIGNMENT', 'TASK_LIBRARY'))
);
create index idx_membership_role_membership on membership_role (membership_id);

-- 通用组织树（§5.5）：P1 仅建表，管理界面随阶段 C 落地
create table organization_unit (
    id         uuid primary key,
    tenant_id  uuid         not null references tenant (id),
    parent_id  uuid         references organization_unit (id),
    type       varchar(64)  not null,
    code       varchar(64)  not null,
    name       varchar(256) not null,
    path       varchar(1024) not null,
    sort_order int          not null default 0,
    status     varchar(16)  not null default 'ACTIVE',
    created_at timestamptz  not null default now(),
    updated_at timestamptz  not null default now(),
    constraint uk_org_unit_code unique (tenant_id, code),
    constraint ck_org_unit_status check (status in ('ACTIVE', 'INACTIVE'))
);

-- 管理操作审计（§15）：敏感字段不写入正文，before/after 仅存摘要
create table audit_log (
    id                 uuid primary key,
    actor_user_id      uuid,
    actor_membership_id uuid,
    tenant_id          uuid,
    action             varchar(64)  not null,
    resource_type      varchar(64)  not null,
    resource_id        varchar(128),
    before_summary     varchar(1024),
    after_summary      varchar(1024),
    reason             varchar(1024),
    request_id         varchar(64),
    ip_address         varchar(64),
    occurred_at        timestamptz  not null default now()
);
create index idx_audit_log_tenant on audit_log (tenant_id, occurred_at desc);
create index idx_audit_log_actor on audit_log (actor_user_id, occurred_at desc);

-- §19-2：邮箱/手机号平台全局唯一（允许为空，注册与导入时再填）
alter table app_user add column email varchar(256);
alter table app_user add column phone varchar(64);
create unique index uk_app_user_email on app_user (email) where email is not null;
create unique index uk_app_user_phone on app_user (phone) where phone is not null;

-- ============ 内置角色播种（§8：PLATFORM / TENANT / RESOURCE 三级） ============

insert into role (id, tenant_id, code, name, level, permissions_json, built_in) values
    (gen_random_uuid(), null, 'PLATFORM_ADMIN',            '平台管理员',   'PLATFORM',
     '["PLATFORM_TENANT_MANAGE","PLATFORM_USER_MANAGE","AUDIT_VIEW"]'::jsonb, true),
    (gen_random_uuid(), null, 'PLATFORM_SECURITY_AUDITOR', '平台安全审计', 'PLATFORM',
     '["AUDIT_VIEW"]'::jsonb, true),
    (gen_random_uuid(), null, 'TENANT_SUPPORT',            '平台支持',     'PLATFORM',
     '["SUPPORT_ACCESS"]'::jsonb, true),
    (gen_random_uuid(), null, 'TENANT_OWNER',              '租户所有者',   'TENANT',
     '["TENANT_MANAGE","MEMBER_MANAGE","MEMBER_IMPORT","ORG_MANAGE","CAPABILITY_MANAGE","AUDIT_VIEW","INSTANCE_OBSERVE","TASK_AUTHOR","TASK_REVIEW","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'TENANT_ADMIN',              '租户管理员',   'TENANT',
     '["TENANT_MANAGE","MEMBER_MANAGE","MEMBER_IMPORT","ORG_MANAGE","AUDIT_VIEW","INSTANCE_OBSERVE","TASK_AUTHOR","TASK_REVIEW","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'PERSONAL_OWNER',            '个人空间所有者', 'TENANT',
     '["TENANT_MANAGE","TASK_LAUNCH","TASK_AUTHOR","INSTANCE_OBSERVE"]'::jsonb, true),
    (gen_random_uuid(), null, 'MEMBER_ADMIN',              '成员管理员',   'TENANT',
     '["MEMBER_MANAGE","MEMBER_IMPORT"]'::jsonb, true),
    (gen_random_uuid(), null, 'CONTENT_ADMIN',             '内容管理员',   'TENANT',
     '["TASK_AUTHOR","TASK_REVIEW"]'::jsonb, true),
    (gen_random_uuid(), null, 'TENANT_AUDITOR',            '租户审计员',   'TENANT',
     '["AUDIT_VIEW","INSTANCE_OBSERVE"]'::jsonb, true),
    (gen_random_uuid(), null, 'COURSE_OWNER',              '课程负责人',   'RESOURCE',
     '["INSTANCE_OBSERVE","GRADE","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'INSTRUCTOR',                '教师/讲师',    'RESOURCE',
     '["INSTANCE_OBSERVE","GRADE","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'TEACHING_ASSISTANT',        '助教',         'RESOURCE',
     '["INSTANCE_OBSERVE","GRADE","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'LEARNER',                   '学员',         'RESOURCE',
     '["TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'TASK_AUTHOR',               '任务作者',     'RESOURCE',
     '["TASK_AUTHOR","TASK_LAUNCH"]'::jsonb, true),
    (gen_random_uuid(), null, 'TASK_REVIEWER',             '任务评审员',   'RESOURCE',
     '["TASK_REVIEW"]'::jsonb, true),
    (gen_random_uuid(), null, 'GRADER',                    '评阅员',       'RESOURCE',
     '["GRADE"]'::jsonb, true),
    (gen_random_uuid(), null, 'OBSERVER',                  '观察员',       'RESOURCE',
     '["INSTANCE_OBSERVE"]'::jsonb, true);

-- ============ 系统租户 ============

-- 平台租户：承载现有公共任务定义/发布（V10 回填目标）
insert into tenant (id, code, name, type, status)
values (gen_random_uuid(), 'platform', 'Dev Simulator 平台', 'ENTERPRISE', 'ACTIVE');
insert into tenant_capability (tenant_id, capability)
select id, c from tenant, lateral (values
    ('PERSONAL_LAB'), ('ORGANIZATION_MANAGEMENT'), ('MEMBER_IMPORT'),
    ('TASK_AUTHORING'), ('TASK_REVIEW'), ('AUDIT_EXPORT')) as t(c)
where code = 'platform';

-- 隔离租户（§18.3）：无法确认归属的历史数据进入此处等待人工处理
insert into tenant (id, code, name, type, status)
values (gen_random_uuid(), 'quarantine', '隔离区（待人工归属）', 'ENTERPRISE', 'SUSPENDED');

-- ============ 存量用户回填：个人租户 + 成员关系 + 角色映射 ============

insert into tenant (id, code, name, type, owner_user_id, status)
select gen_random_uuid(), 'personal-' || u.username,
       coalesce(u.display_name, u.username) || ' 的个人空间', 'PERSONAL', u.id, 'ACTIVE'
from app_user u;

insert into tenant_capability (tenant_id, capability)
select t.id, 'PERSONAL_LAB' from tenant t where t.type = 'PERSONAL';

insert into tenant_membership (id, tenant_id, user_id, member_type, status, joined_at)
select gen_random_uuid(), t.id, t.owner_user_id, 'INDIVIDUAL', 'ACTIVE', now()
from tenant t where t.type = 'PERSONAL';

-- PERSONAL_OWNER（租户级，作用域 TENANT）
insert into membership_role (id, membership_id, role_id, scope_type)
select gen_random_uuid(), m.id, r.id, 'TENANT'
from tenant_membership m
join role r on r.code = 'PERSONAL_OWNER' and r.tenant_id is null
join tenant t on t.id = m.tenant_id and t.type = 'PERSONAL';

-- 旧全局角色 → 个人租户内的资源/租户角色映射（过渡桥，保证单空间行为不变）：
-- STUDENT→LEARNER  INSTRUCTOR→INSTRUCTOR  TASK_AUTHOR→TASK_AUTHOR
-- TASK_REVIEWER→TASK_REVIEWER  PLATFORM_ADMIN→TENANT_ADMIN
insert into membership_role (id, membership_id, role_id, scope_type)
select gen_random_uuid(), m.id, r.id, 'TENANT'
from tenant_membership m
join tenant t on t.id = m.tenant_id and t.type = 'PERSONAL'
join app_user u on u.id = m.user_id
join role r on r.tenant_id is null and r.code = case u.role
    when 'STUDENT' then 'LEARNER'
    when 'INSTRUCTOR' then 'INSTRUCTOR'
    when 'TASK_AUTHOR' then 'TASK_AUTHOR'
    when 'TASK_REVIEWER' then 'TASK_REVIEWER'
    when 'PLATFORM_ADMIN' then 'TENANT_ADMIN'
end;
