-- M1: immutable compiled course candidates. Runtime validation/publishing is deliberately not enabled.
-- V16 removed this lookup key when relaxing assignment visibility. Course children are tenant-owned.
-- Restoring the key does not restore the old assignment FK or change public release visibility.
alter table task_release add constraint uk_task_release_tenant_id unique (tenant_id, id);

create table course_release (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    course_key varchar(80) not null,
    version varchar(64) not null,
    title varchar(256) not null,
    source_digest varchar(64) not null,
    package_digest varchar(64) not null,
    artifact_id uuid not null references task_artifact(id),
    lock_json jsonb not null,
    status varchar(24) not null default 'DRAFT' check (status = 'DRAFT'),
    validation_level varchar(24) not null default 'STATIC_ONLY' check (validation_level = 'STATIC_ONLY'),
    created_by uuid not null references app_user(id),
    created_at timestamptz not null default now(),
    constraint uk_course_version unique (tenant_id, course_key, version),
    constraint uk_course_package unique (tenant_id, package_digest),
    constraint uk_course_tenant_id unique (tenant_id, id)
);

create table course_release_lesson (
    id uuid primary key,
    tenant_id uuid not null,
    course_release_id uuid not null,
    lesson_key varchar(80) not null,
    lesson_order int not null check (lesson_order >= 0),
    task_release_id uuid not null,
    task_dir varchar(256) not null,
    package_digest varchar(64) not null,
    depends_on_json jsonb not null default '[]'::jsonb check (jsonb_typeof(depends_on_json) = 'array'),
    constraint uk_course_lesson_key unique (course_release_id, lesson_key),
    constraint uk_course_lesson_order unique (course_release_id, lesson_order),
    constraint fk_course_lesson_parent foreign key (tenant_id, course_release_id)
        references course_release(tenant_id, id),
    constraint fk_course_lesson_task foreign key (tenant_id, task_release_id)
        references task_release(tenant_id, id)
);
create index idx_course_release_tenant on course_release(tenant_id, created_at desc);
