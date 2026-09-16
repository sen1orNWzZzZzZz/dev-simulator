-- Epic 0 BE-002：检查失败次数语义（实施方案 §7.5）
-- failed_attempt_count 只在 CheckRun 终态为 FAILED 时 +1；
-- PASSED / ERROR / TIMEOUT / CANCELLED 不计入，不得解锁 failedAttemptsGte 提示或 solution。
alter table step_instance
    add column failed_attempt_count int not null default 0;

-- 存量回填：与该步骤关联的、终态 FAILED 的 check_run 数量（与 V4 聚合口径一致）
update step_instance si
set failed_attempt_count = coalesce(sub.cnt, 0)
from (
         select step_instance_id, count(*) as cnt
         from check_run
         where status = 'FAILED' and step_instance_id is not null
         group by step_instance_id
     ) sub
where si.id = sub.step_instance_id;
