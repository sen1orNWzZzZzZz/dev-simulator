-- Epic 0 评审整改 P0：assignment → task_release 的同租户复合 FK 与
-- "平台公共 Release 可被任意租户作业绑定"（loadReleaseVisible / assertReleaseVisible）
-- 冲突——租户 A 绑定平台 release 时服务层放行、DB 拒绝。
-- 决策（评审方案 C）：release_id 只保留 V12 的普通 FK（引用完整性），
-- 跨作用域可见性规则由服务层单点强制（TeachingService.loadReleaseVisible /
-- TaskRuntimeService.assertReleaseVisible，平台 release 只读可见、他租户私有不可见）。
alter table assignment drop constraint fk_assignment_release_tenant;
-- 该唯一约束仅服务于上面的复合 FK，一并移除（id 本身是主键）
alter table task_release drop constraint uk_task_release_tenant_id;
