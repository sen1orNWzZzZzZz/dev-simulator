-- ADR-003 P2：核心业务表租户化（设计文档 §9.1 / §13 阶段 A 回填）
-- 回填规则：任务定义/发布/评审 → platform 系统租户；实例及全部子表按实例归属用户的
-- 个人租户回填；归属用户不存在 → quarantine 隔离租户（§18.3，不默认归入任何组织）。
-- 子表显式冗余 tenant_id：组合外键防跨租户关联、简化审计导出、为 RLS 做准备（§9.1）。

-- ---------- task_definition / task_release / task_review → platform ----------
alter table task_definition add column tenant_id uuid references tenant (id);
update task_definition set tenant_id = (select id from tenant where code = 'platform');
alter table task_definition alter column tenant_id set not null;
alter table task_definition drop constraint uk_task_definition_key;
alter table task_definition
    add constraint uk_task_definition_key unique (tenant_id, task_key);

alter table task_release add column tenant_id uuid references tenant (id);
update task_release r set tenant_id = d.tenant_id
from task_definition d where d.id = r.task_definition_id;
alter table task_release alter column tenant_id set not null;

alter table task_review add column tenant_id uuid references tenant (id);
update task_review rv set tenant_id = r.tenant_id
from task_release r where r.id = rv.release_id;
alter table task_review alter column tenant_id set not null;

-- ---------- task_instance：按归属用户的个人租户回填 ----------
alter table task_instance add column tenant_id uuid references tenant (id);
update task_instance ti set tenant_id = coalesce(
    (select t.id from app_user u
         join tenant t on t.type = 'PERSONAL' and t.owner_user_id = u.id
         where u.username = ti.user_id),
    (select id from tenant where code = 'quarantine'));
alter table task_instance alter column tenant_id set not null;
alter table task_instance drop constraint uk_task_instance_idem;
alter table task_instance
    add constraint uk_task_instance_idem unique (tenant_id, user_id, idempotency_key);
create index idx_task_instance_tenant_status on task_instance (tenant_id, status);

-- ---------- 实例子表：按父实例回填 ----------
alter table step_instance add column tenant_id uuid references tenant (id);
update step_instance s set tenant_id = ti.tenant_id
from task_instance ti where ti.id = s.task_instance_id;
alter table step_instance alter column tenant_id set not null;

alter table check_run add column tenant_id uuid references tenant (id);
update check_run r set tenant_id = ti.tenant_id
from task_instance ti where ti.id = r.task_instance_id;
alter table check_run alter column tenant_id set not null;

alter table check_execution add column tenant_id uuid references tenant (id);
update check_execution e set tenant_id = ti.tenant_id
from task_instance ti where ti.id = e.task_instance_id;
alter table check_execution alter column tenant_id set not null;

alter table evidence add column tenant_id uuid references tenant (id);
update evidence ev set tenant_id = e.tenant_id
from check_execution e where e.id = ev.check_execution_id;
alter table evidence alter column tenant_id set not null;

alter table sandbox_instance add column tenant_id uuid references tenant (id);
update sandbox_instance s set tenant_id = ti.tenant_id
from task_instance ti where ti.id = s.task_instance_id;
alter table sandbox_instance alter column tenant_id set not null;

alter table task_activity_event add column tenant_id uuid references tenant (id);
update task_activity_event a set tenant_id = ti.tenant_id
from task_instance ti where ti.id = a.task_instance_id;
alter table task_activity_event alter column tenant_id set not null;

-- ---------- 答疑链路：qa_session 按实例，qa_turn 按会话，qa_tool_audit 按轮次 ----------
alter table qa_session add column tenant_id uuid references tenant (id);
update qa_session s set tenant_id = ti.tenant_id
from task_instance ti where ti.id = s.task_instance_id;
alter table qa_session alter column tenant_id set not null;

alter table qa_turn add column tenant_id uuid references tenant (id);
update qa_turn t set tenant_id = s.tenant_id
from qa_session s where s.id = t.qa_session_id;
alter table qa_turn alter column tenant_id set not null;

alter table qa_tool_audit add column tenant_id uuid references tenant (id);
update qa_tool_audit a set tenant_id = t.tenant_id
from qa_turn t where t.id = a.qa_turn_id;
alter table qa_tool_audit alter column tenant_id set not null;
