-- BE-001（实施方案 §7.3）：教学域不变量的数据库兜底。
-- 状态/时间顺序/分值 CHECK、乐观锁 version 列、同租户复合外键、
-- 一实例一提交（Attempt）唯一索引。不修改 V1～V12，全部为新增约束/列。

-- ---------- assignment 规则列（截止/开放/迟交/尝试上限/提交策略） ----------
alter table assignment add column available_at timestamptz;
alter table assignment add column late_until timestamptz;
alter table assignment add column attempt_limit int not null default 1;
alter table assignment add column submit_policy varchar(32) not null default 'REQUIRE_COMPLETED';
alter table assignment add column version bigint not null default 0;

alter table assignment add constraint ck_assignment_status
    check (status in ('DRAFT', 'PUBLISHED', 'CLOSED'));
alter table assignment add constraint ck_assignment_max_score check (max_score > 0);
alter table assignment add constraint ck_assignment_attempt_limit check (attempt_limit >= 1);
alter table assignment add constraint ck_assignment_submit_policy
    check (submit_policy in ('REQUIRE_COMPLETED', 'ALLOW_INCOMPLETE'));
alter table assignment add constraint ck_assignment_time_order
    check (available_at is null or due_at is null or available_at <= due_at);
alter table assignment add constraint ck_assignment_late_order
    check (late_until is null or (due_at is not null and late_until >= due_at));

-- ---------- submission：迟交标记 + 乐观锁 ----------
alter table submission add column late boolean not null default false;
alter table submission add column version bigint not null default 0;
alter table submission add constraint ck_submission_status
    check (status in ('IN_PROGRESS', 'SUBMITTED', 'GRADED'));

-- ---------- 其余 learning 表乐观锁与状态 CHECK ----------
alter table learning_program add column version bigint not null default 0;
alter table offering add column version bigint not null default 0;
alter table offering add constraint ck_offering_status check (status in ('OPEN', 'CLOSED'));
alter table offering add constraint ck_offering_dates
    check (starts_on is null or ends_on is null or starts_on <= ends_on);
alter table grade add column version bigint not null default 0;
alter table grade add constraint ck_grade_score_nonneg check (score >= 0);

-- ---------- 同租户复合约束（§7.2 不变量 1/10：Assignment/Offering/Release 同租户） ----------
alter table learning_program add constraint uk_learning_program_tenant_id unique (tenant_id, id);
alter table offering add constraint uk_offering_tenant_id unique (tenant_id, id);
alter table offering add constraint fk_offering_program_tenant
    foreign key (tenant_id, program_id) references learning_program (tenant_id, id);
alter table assignment add constraint uk_assignment_tenant_id unique (tenant_id, id);
alter table assignment add constraint fk_assignment_offering_tenant
    foreign key (tenant_id, offering_id) references offering (tenant_id, id);
alter table task_release add constraint uk_task_release_tenant_id unique (tenant_id, id);
alter table assignment add constraint fk_assignment_release_tenant
    foreign key (tenant_id, release_id) references task_release (tenant_id, id);
alter table submission add constraint uk_submission_tenant_id unique (tenant_id, id);
alter table submission add constraint fk_submission_assignment_tenant
    foreign key (tenant_id, assignment_id) references assignment (tenant_id, id);
alter table task_instance add constraint uk_task_instance_tenant_id unique (tenant_id, id);
alter table submission add constraint fk_submission_instance_tenant
    foreign key (tenant_id, task_instance_id) references task_instance (tenant_id, id);
alter table grade add constraint fk_grade_submission_tenant
    foreign key (tenant_id, submission_id) references submission (tenant_id, id);

-- ---------- 一个 TaskInstance 只能绑定一个提交/Attempt（§7.2 不变量 6） ----------
-- 服务层在 startForAttempt 内先行校验；本索引是并发兜底。
create unique index uk_submission_instance
    on submission (tenant_id, task_instance_id) where task_instance_id is not null;

-- ---------- 课堂/运营查询索引（§7.3） ----------
create index idx_assignment_due on assignment (tenant_id, offering_id, status, due_at);
create index idx_submission_status on submission (tenant_id, assignment_id, status);
create index idx_instance_assignment on task_instance (tenant_id, assignment_id, status);
