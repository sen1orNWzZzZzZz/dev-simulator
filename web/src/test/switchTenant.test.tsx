import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { AuthProvider, useAuth } from '../hooks/useAuth';
import type { UserView } from '../api/auth';

/** FE-001 回归：切换工作空间必须（a）作废缓存（b）导航到新空间默认首页。 */

const USER: UserView = {
  username: 'u1', role: 'STUDENT', displayName: 'U1',
  workspaces: [
    { tenantId: 'personal', code: 'u1', name: '个人空间', type: 'PERSONAL', roleCodes: ['PERSONAL_OWNER'] },
    { tenantId: 'school', code: 'sch', name: '某学校', type: 'EDUCATION', roleCodes: ['LEARNER'] },
  ],
};

vi.mock('../api/auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/auth')>();
  return { ...actual, fetchMe: () => Promise.resolve(USER) };
});

function Probe() {
  const { currentTenant, switchTenant } = useAuth();
  const location = useLocation();
  return (
    <div>
      <p data-testid="tenant">{currentTenant?.tenantId ?? 'none'}</p>
      <p data-testid="path">{location.pathname}</p>
      <button onClick={() => switchTenant('school')}>to-school</button>
    </div>
  );
}

describe('useAuth.switchTenant', () => {
  beforeEach(() => {
    localStorage.clear();
    localStorage.setItem('devsim.token', 't');
    localStorage.setItem('devsim.tenant', 'personal');
  });

  it('切换后更新当前空间并导航到其默认首页', async () => {
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    qc.setQueryData(['stale-key'], { stale: true });
    render(
      <QueryClientProvider client={qc}>
        <MemoryRouter initialEntries={['/catalog']}>
          <AuthProvider>
            <Probe />
          </AuthProvider>
        </MemoryRouter>
      </QueryClientProvider>,
    );

    await waitFor(() => expect(screen.getByTestId('tenant')).toHaveTextContent('personal'));
    await userEvent.click(screen.getByText('to-school'));

    await waitFor(() => expect(screen.getByTestId('path')).toHaveTextContent('/learning/assignments'));
    expect(localStorage.getItem('devsim.tenant')).toBe('school');
    // 缓存整体作废（跨租户数据不可复用）
    expect(qc.getQueryData(['stale-key'])).toBeUndefined();
  });
});
