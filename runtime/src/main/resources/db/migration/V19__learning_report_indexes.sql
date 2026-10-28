-- Classroom polling and weekly reports must not repeatedly scan other learners' executions.
create index idx_learning_execution_instance_time on check_execution(task_instance_id, started_at);
create index idx_learning_assignment_user on task_instance(tenant_id, assignment_id, user_id)
    where assignment_id is not null;
