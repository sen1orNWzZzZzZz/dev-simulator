-- ADR-001 P1 / D4：CheckRun 聚合 —— 一次检测触发成为一等公民。
-- check_execution 降级为 CheckRun 的子记录（check_run_id 外键），
-- commandId 幂等锚点从 execution 行收敛到 run 行（取代 V3 的过渡唯一键）。

create table check_run (
    id               uuid primary key,
    task_instance_id uuid         not null references task_instance (id),
    step_instance_id uuid         references step_instance (id), -- null = finalChecks（SYSTEM）
    command_id       varchar(128),                               -- 客户端幂等键；legacy 回填见下
    trigger_type     varchar(16)  not null,                      -- MANUAL / INTERVAL / EVENT / SYSTEM
    status           varchar(16)  not null,                      -- QUEUED/RUNNING/PASSED/FAILED/ERROR/TIMEOUT/CANCELLED
    plan_json        jsonb,                                      -- 编译后的验证计划快照
    lock_version     bigint       not null default 0,
    created_at       timestamptz  not null default now(),
    started_at       timestamptz,
    ended_at         timestamptz,
    constraint uk_check_run_command unique (task_instance_id, command_id)
);

-- 同一步骤同时只允许一个活动 run（并发触发 → 409）
create unique index uk_check_run_active_step
    on check_run (step_instance_id)
    where status in ('QUEUED', 'RUNNING') and step_instance_id is not null;

-- finalChecks（step_instance_id is null）同一实例同时只允许一个活动 run
create unique index uk_check_run_active_final
    on check_run (task_instance_id)
    where status in ('QUEUED', 'RUNNING') and step_instance_id is null;

alter table check_execution
    add column check_run_id uuid references check_run (id);
create index idx_check_execution_run on check_execution (check_run_id, started_at);

-- 回填：现存 execution 按 (task_instance_id, command_id) 分组合成 synthetic run，
-- 状态取组内聚合结果（全 PASSED → PASSED；有 FAILED → FAILED；有 TIMEOUT → TIMEOUT；否则 ERROR）。
-- 一次触发属于同一步骤，step_instance_id 随分组键直接带出（uuid 无 min 聚合，不能 min(step_instance_id)）。
insert into check_run (id, task_instance_id, step_instance_id, command_id, trigger_type, status,
                       created_at, started_at, ended_at)
select gen_random_uuid(),
       task_instance_id,
       step_instance_id,
       command_id,
       min(trigger_type),
       case
           when bool_and(status = 'PASSED') then 'PASSED'
           when bool_or(status = 'FAILED') then 'FAILED'
           when bool_or(status = 'TIMEOUT') then 'TIMEOUT'
           else 'ERROR'
       end,
       min(started_at),
       min(started_at),
       max(ended_at)
from check_execution
where command_id is not null
group by task_instance_id, command_id, step_instance_id;

update check_execution e
set check_run_id = r.id
from check_run r
where e.command_id is not null
  and r.task_instance_id = e.task_instance_id
  and r.command_id = e.command_id;

-- legacy NULL commandId 行（finalChecks 等 SYSTEM 触发）：每行一条独立 run，
-- command_id 用 'legacy:<execution-id>' 标记，保证唯一且永远不会被真实命令重放命中。
insert into check_run (id, task_instance_id, step_instance_id, command_id, trigger_type, status,
                       created_at, started_at, ended_at)
select gen_random_uuid(),
       e.task_instance_id,
       e.step_instance_id,
       'legacy:' || e.id,
       e.trigger_type,
       case when e.status in ('QUEUED', 'RUNNING') then 'ERROR' else e.status end,
       e.started_at,
       e.started_at,
       e.ended_at
from check_execution e
where e.command_id is null;

update check_execution e
set check_run_id = r.id
from check_run r
where e.command_id is null
  and r.command_id = 'legacy:' || e.id;

-- 过渡唯一键退役（ADR-001 D4：由 check_run 聚合取代）。
-- 旧写入路径已随本里程碑删除，不存在绕开 check_run 直写 execution 的代码。
alter table check_execution drop constraint uk_check_command;
drop index uk_check_running;
