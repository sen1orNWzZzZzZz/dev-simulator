-- ADR-002 P4 策略闭环
-- 1) qa_turn.guard_rule：输出 guard 命中规则 ID（逗号拼接，null=未命中）
-- 2) step_instance.started_at：首次实际参与时间（提示阶梯 when.afterSeconds 的时钟；
--    存量行为 null → afterSeconds 条件按不满足处理，保守方向）

alter table qa_turn add column guard_rule varchar(64);
comment on column qa_turn.guard_rule is 'P4 输出 guard 命中规则 ID（QA-GUARD-*，逗号拼接）；null=未命中';

alter table step_instance add column started_at timestamptz;
comment on column step_instance.started_at is '首次进入检测（学生首次实际参与）时间；提示阶梯 afterSeconds 由此起算';
