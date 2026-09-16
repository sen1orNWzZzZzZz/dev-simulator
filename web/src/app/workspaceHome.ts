import type { WorkspaceView } from '../api/auth';

/** 组织型工作空间中带教学/管理职责的角色码（决定默认落点是管理台还是学习台）。 */
const STAFF_ROLES = ['TENANT_OWNER', 'TENANT_ADMIN', 'COURSE_OWNER', 'INSTRUCTOR', 'TEACHING_ASSISTANT'];

/**
 * FE-001 工作空间默认首页（纯函数，切换工作空间/登录/越权重定向共用）：
 * - 个人空间 → 任务目录（无教学内核）
 * - 组织空间 staff → 课程/培训管理台
 * - 组织空间学员 → 我的作业/任务
 */
export function defaultHomeFor(workspace: WorkspaceView | null | undefined): string {
  if (!workspace || workspace.type === 'PERSONAL') {
    return '/catalog';
  }
  const staff = workspace.roleCodes.some((c) => STAFF_ROLES.includes(c));
  return staff ? '/learning/programs' : '/learning/assignments';
}

/** 该路由是否要求组织型工作空间（个人空间没有教学内核/组织树）。 */
export function requiresOrgWorkspace(pathname: string): boolean {
  return pathname.startsWith('/learning/')
    || pathname.startsWith('/tenant/org-units')
    || pathname.startsWith('/tenant/members');
}
