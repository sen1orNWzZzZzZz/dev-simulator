-- Durable author-suite control plane; no learner attempts or grades are created here.
create table author_verification_job (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    release_id uuid not null references task_release(id),
    requested_by uuid not null references app_user(id),
    actor varchar(128) not null,
    command_id uuid not null,
    package_digest varchar(64) not null,
    suite_digest varchar(64) not null,
    image_id varchar(80) not null,
    engine_version varchar(32) not null,
    status varchar(16) not null check(status in ('QUEUED','RUNNING','PASSED','FAILED','ERROR','CANCELLED')),
    attempt_token uuid,
    lease_until timestamptz,
    deadline timestamptz,
    error_code varchar(80),
    created_at timestamptz not null default now(),
    started_at timestamptz,
    ended_at timestamptz,
    unique(tenant_id,requested_by,command_id),
    unique(tenant_id,id)
);
create index idx_author_job_queue on author_verification_job(status,created_at);
create index idx_author_job_release on author_verification_job(tenant_id,release_id,created_at desc);
create table author_verification_case (
    job_id uuid not null references author_verification_job(id),
    case_id varchar(80) not null,
    repetition int not null check(repetition>=0),
    resource_id uuid not null unique,
    attempt_token uuid not null,
    status varchar(16) not null,
    report_json jsonb,
    cleanup_status varchar(16) not null default 'PENDING',
    cleanup_checked_at timestamptz,
    created_at timestamptz not null default now(),
    ended_at timestamptz,
    primary key(job_id,case_id,repetition)
);
alter table course_release drop constraint course_release_status_check;
alter table course_release add constraint course_release_status_check check(status in ('DRAFT','PUBLISHED'));
alter table course_release drop constraint course_release_validation_level_check;
alter table course_release add constraint course_release_validation_level_check check(validation_level in ('STATIC_ONLY','AUTHOR_VERIFIED'));
alter table course_release add column published_at timestamptz;
create table course_verification_proof (
    tenant_id uuid not null,
    course_release_id uuid not null,
    task_release_id uuid not null,
    verification_job_id uuid not null,
    primary key(course_release_id,task_release_id),
    foreign key(tenant_id,course_release_id) references course_release(tenant_id,id),
    foreign key(tenant_id,task_release_id) references task_release(tenant_id,id),
    foreign key(tenant_id,verification_job_id) references author_verification_job(tenant_id,id)
);
