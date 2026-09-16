import { describe, expect, it } from 'vitest';
import { defaultHomeFor, requiresOrgWorkspace } from '../app/workspaceHome';
import type { WorkspaceView } from '../api/auth';

function ws(type: string, roleCodes: string[] = []): WorkspaceView {
  return { tenantId: 't1', code: 'c', name: 'n', type, roleCodes };
}

describe('defaultHomeFor', () => {
  it('个人空间落任务目录', () => {
    expect(defaultHomeFor(ws('PERSONAL', ['PERSONAL_OWNER']))).toBe('/catalog');
  });

  it('无工作空间时回退任务目录', () => {
    expect(defaultHomeFor(null)).toBe('/catalog');
    expect(defaultHomeFor(undefined)).toBe('/catalog');
  });

  it('学校学员落我的作业', () => {
    expect(defaultHomeFor(ws('EDUCATION', ['LEARNER']))).toBe('/learning/assignments');
  });

  it('学校教师/管理员落课程管理台', () => {
    expect(defaultHomeFor(ws('EDUCATION', ['INSTRUCTOR']))).toBe('/learning/programs');
    expect(defaultHomeFor(ws('EDUCATION', ['TENANT_ADMIN']))).toBe('/learning/programs');
  });

  it('企业员工落我的任务', () => {
    expect(defaultHomeFor(ws('ENTERPRISE', ['LEARNER']))).toBe('/learning/assignments');
  });
});

describe('requiresOrgWorkspace', () => {
  it('教学/组织路由要求组织型工作空间', () => {
    expect(requiresOrgWorkspace('/learning/programs')).toBe(true);
    expect(requiresOrgWorkspace('/learning/assignments')).toBe(true);
    expect(requiresOrgWorkspace('/tenant/org-units')).toBe(true);
    expect(requiresOrgWorkspace('/tenant/members')).toBe(true);
  });

  it('目录/实验室/管理端不做工作空间类型限制', () => {
    expect(requiresOrgWorkspace('/catalog')).toBe(false);
    expect(requiresOrgWorkspace('/lab/abc')).toBe(false);
    expect(requiresOrgWorkspace('/admin/review')).toBe(false);
  });
});
