-- BE-003（实施方案 §7.4）：任务制品不可变模型。
-- 物理 task_artifact 按 package_digest 全局去重（内容寻址），task_release 按租户独立：
-- 唯一键 (tenant_id, package_digest) 取代旧的全局 digest 唯一——不同租户导入相同任务包
-- 各自持有独立 release（状态机互不影响），但共享同一物理 blob。

create table task_artifact (
    id             uuid         primary key,
    package_digest varchar(64)  not null,
    storage_uri    varchar(1024) not null,
    manifest_json  jsonb        not null,
    size_bytes     bigint       not null,
    created_at     timestamptz  not null default now(),
    constraint uk_task_artifact_digest unique (package_digest)
);

alter table task_release add column artifact_id uuid references task_artifact (id);
-- 规范化全包 digest（覆盖 task.yaml + starter/fixtures/tests 等全部有效文件）；
-- 存量行为 NULL（历史 release 只摘要过 task.yaml，语义不同，不伪造回填）。
alter table task_release add column package_digest varchar(64);
comment on column task_release.package_digest is 'BE-003：规范化全包 SHA-256；NULL = 迁移前仅覆盖 task.yaml 的历史 release';
comment on column task_release.digest is 'task.yaml 的 SHA-256（定义 digest，兼容保留；去重语义由 package_digest 承担）';

-- 旧的全局 digest 唯一约束退役：release 去重边界从全局改为租户内。
alter table task_release drop constraint uk_task_release_digest;
create unique index uk_task_release_package
    on task_release (tenant_id, package_digest) where package_digest is not null;
