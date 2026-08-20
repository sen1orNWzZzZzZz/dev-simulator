-- M2 修复：commandId 幂等粒度是"一次检测触发"而非"单个 check"。
-- 一个步骤可含多个 check（如 install-redis 的 server+cli），它们共享同一 commandId，
-- 旧唯一约束 (task_instance_id, command_id) 会让第二个 check 落库时冲突。
alter table check_execution drop constraint uk_check_command;
alter table check_execution
    add constraint uk_check_command unique (task_instance_id, command_id, check_key);
