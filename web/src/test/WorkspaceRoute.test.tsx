import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { WorkspaceRoute } from '../components/WorkspaceRoute';

const authState = {
  currentTenant: null as { tenantId: string; code: string; name: string; type: string; roleCodes: string[] } | null,
};

vi.mock('../hooks/useAuth', () => ({
  useAuth: () => ({ currentTenant: authState.currentTenant }),
}));

function renderAt(path: string) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/learning/programs" element={
          <WorkspaceRoute><p>programs-page</p></WorkspaceRoute>
        } />
        <Route path="/catalog" element={<p>catalog-page</p>} />
      </Routes>
    </MemoryRouter>,
  );
}

describe('WorkspaceRoute', () => {
  it('个人空间访问组织路由 → 重定向默认首页', () => {
    authState.currentTenant = { tenantId: 'p', code: 'p', name: 'P', type: 'PERSONAL', roleCodes: ['PERSONAL_OWNER'] };
    renderAt('/learning/programs');
    expect(screen.queryByText('programs-page')).not.toBeInTheDocument();
    expect(screen.getByText('catalog-page')).toBeInTheDocument();
  });

  it('组织空间正常渲染组织路由', () => {
    authState.currentTenant = { tenantId: 'e', code: 'e', name: 'E', type: 'EDUCATION', roleCodes: ['LEARNER'] };
    renderAt('/learning/programs');
    expect(screen.getByText('programs-page')).toBeInTheDocument();
  });
});
