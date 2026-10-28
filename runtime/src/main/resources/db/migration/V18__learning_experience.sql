-- Learning paths are immutable ordered assignment sequences scoped to an offering.
create table learning_path (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    offering_id uuid not null,
    title varchar(256) not null,
    created_by uuid not null references app_user(id),
    created_at timestamptz not null default now(),
    unique (tenant_id, id),
    unique (tenant_id, offering_id),
    foreign key (tenant_id, offering_id) references offering(tenant_id, id)
);
create table learning_path_stage (
    tenant_id uuid not null,
    path_id uuid not null,
    assignment_id uuid not null,
    position int not null check (position >= 0),
    primary key (path_id, position),
    unique (tenant_id, assignment_id),
    foreign key (tenant_id, path_id) references learning_path(tenant_id, id),
    foreign key (tenant_id, assignment_id) references assignment(tenant_id, id)
);
create table learning_bookmark (
    tenant_id uuid not null references tenant(id),
    user_id uuid not null references app_user(id),
    release_id uuid not null references task_release(id),
    created_at timestamptz not null default now(),
    primary key (tenant_id, user_id, release_id)
);
create table learning_notification (
    id uuid primary key,
    tenant_id uuid not null references tenant(id),
    user_id uuid not null references app_user(id),
    sender_id uuid references app_user(id),
    kind varchar(32) not null check (kind in ('DEADLINE', 'TEACHER_HINT')),
    title varchar(256) not null,
    body varchar(2048) not null,
    assignment_id uuid not null,
    dedupe_key varchar(256) not null,
    created_at timestamptz not null default now(),
    read_at timestamptz,
    unique (tenant_id, user_id, dedupe_key),
    foreign key (tenant_id, assignment_id) references assignment(tenant_id, id)
);
create index idx_notification_inbox on learning_notification(tenant_id, user_id, created_at desc, id desc);
create table learning_notification_dispatch (
    tenant_id uuid not null references tenant(id),
    sender_id uuid not null references app_user(id),
    command_id uuid not null,
    payload_hash varchar(64) not null,
    recipients int not null,
    created_at timestamptz not null default now(),
    primary key (tenant_id, sender_id, command_id)
);
create index idx_learning_instance_history on task_instance(tenant_id, user_id, created_at desc);
create index idx_learning_instance_completion on task_instance(tenant_id, user_id, completed_at) where completed_at is not null;
