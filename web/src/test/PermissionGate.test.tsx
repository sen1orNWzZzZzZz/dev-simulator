import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { PermissionGate } from '../components/PermissionGate';
import type { UserView } from '../api/auth';

const authState = {
  user: null as UserView | null,
  currentTenant: null as UserView['workspaces'][number] | null,
};

vi.mock('../hooks/useAuth', () => ({
  useAuth: () => ({
    user: authState.user,
    currentTenant: authState.currentTenant,
    hasRole: (...roles: string[]) => !!authState.user && roles.includes(authState.user.role),
    hasWorkspaceRole: (...codes: string[]) =>
      !!authState.currentTenant && codes.some((c) => authState.currentTenant!.roleCodes.includes(c)),
  }),
}));

vi.mock('../api/client', () => ({
  api: {
    tenantsCurrent: () =>
      Promise.resolve({
        tenantId: 't1', code: 'c', type: 'EDUCATION',
        roleCodes: [], permissions: [], capabilities: ['COURSE_MANAGEMENT'],
      }),
  },
}));

function renderGate(ui: React.ReactElement) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(<QueryClientProvider client={qc}>{ui}</QueryClientProvider>);
}

const STUDENT: UserView = {
  username: 's1', role: 'STUDENT', displayName: 'S1',
  workspaces: [{ tenantId: 't1', code: 'c', name: 'n', type: 'EDUCATION', roleCodes: ['LEARNER'] }],
};

describe('PermissionGate', () => {
  beforeEach(() => {
    authState.user = STUDENT;
    authState.currentTenant = STUDENT.workspaces[0];
  });

  it('未登录不渲染 children', () => {
    authState.user = null;
    renderGate(<PermissionGate roles={['STUDENT']}><p>secret</p></PermissionGate>);
    expect(screen.queryByText('secret')).not.toBeInTheDocument();
  });

  it('全局角色命中时渲染', () => {
    renderGate(<PermissionGate roles={['STUDENT']}><p>secret</p></PermissionGate>);
    expect(screen.getByText('secret')).toBeInTheDocument();
  });

  it('全局角色不命中渲染 fallback', () => {
    renderGate(
      <PermissionGate roles={['PLATFORM_ADMIN']} fallback={<p>no-access</p>}>
        <p>secret</p>
      </PermissionGate>,
    );
    expect(screen.queryByText('secret')).not.toBeInTheDocument();
    expect(screen.getByText('no-access')).toBeInTheDocument();
  });

  it('工作空间角色码判定（学员无 TENANT_ADMIN）', () => {
    renderGate(
      <PermissionGate workspaceRoles={['TENANT_ADMIN']}><p>admin-only</p></PermissionGate>,
    );
    expect(screen.queryByText('admin-only')).not.toBeInTheDocument();
  });

  it('能力开关命中时渲染（COURSE_MANAGEMENT 已授予）', async () => {
    renderGate(
      <PermissionGate capabilities={['COURSE_MANAGEMENT']}><p>course-ui</p></PermissionGate>,
    );
    expect(await screen.findByText('course-ui')).toBeInTheDocument();
  });

  it('能力未授予时隐藏', async () => {
    renderGate(
      <PermissionGate capabilities={['AUDIT_EXPORT']}><p>audit-ui</p></PermissionGate>,
    );
    // 等待 tenantsCurrent 查询落地后仍不渲染
    await new Promise((r) => setTimeout(r, 20));
    expect(screen.queryByText('audit-ui')).not.toBeInTheDocument();
  });
});
