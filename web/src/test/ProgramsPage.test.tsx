import { describe, expect, it, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { MemoryRouter } from 'react-router-dom';
import { ProgramsPage } from '../pages/learning/ProgramsPage';
import { ApiError } from '../api/client';

/** FE-001 回归：创建课程失败时表单输入必须保留（历史 bug：.then 无条件清空）。 */

const createProgram = vi.fn();

vi.mock('../api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../api/client')>();
  return {
    ...actual,
    api: {
      ...actual.api,
      programs: () => Promise.resolve([]),
      catalog: () => Promise.resolve([]),
      createProgram: (body: unknown) => createProgram(body),
    },
  };
});

vi.mock('../hooks/useAuth', () => ({
  useAuth: () => ({
    user: { username: 't1', role: 'INSTRUCTOR', displayName: 'T1', workspaces: [] },
    currentTenant: { tenantId: 't1', code: 'c', name: 'n', type: 'EDUCATION', roleCodes: ['INSTRUCTOR'] },
    hasRole: () => true,
    hasWorkspaceRole: () => true,
  }),
}));

function renderPage() {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={qc}>
      <MemoryRouter>
        <ProgramsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('ProgramsPage 表单保留', () => {
  // 注意：beforeEach 不要写成 () => createProgram.mockReset()——箭头返回值
  // 会被 vitest 当作 afterEach 清理函数注册，测试后调用 mock 本身导致误判。
  beforeEach(() => { createProgram.mockReset(); });

  // 课程列与开课列各有"编码/名称"输入，取第一组（课程）
  const codeInput = () => screen.getAllByPlaceholderText('编码')[0];
  const nameInput = () => screen.getAllByPlaceholderText('名称')[0];

  it('创建失败：输入保留 + 错误展示', async () => {
    createProgram.mockRejectedValue(new ApiError('PROGRAM_CODE_TAKEN', '编码已存在', 'req-1'));
    renderPage();

    await userEvent.type(codeInput(), 'CS101');
    await userEvent.type(nameInput(), '计算机导论');
    await userEvent.click(screen.getAllByRole('button', { name: '+' })[0]);

    await screen.findByText('编码已存在');
    expect(codeInput()).toHaveValue('CS101');
    expect(nameInput()).toHaveValue('计算机导论');
  });

  it('创建成功：表单清空', async () => {
    createProgram.mockResolvedValue({ id: 'p1', code: 'CS101', name: '计算机导论', description: null, status: 'ACTIVE' });
    renderPage();

    await userEvent.type(codeInput(), 'CS101');
    await userEvent.type(nameInput(), '计算机导论');
    await userEvent.click(screen.getAllByRole('button', { name: '+' })[0]);

    await waitFor(() => expect(codeInput()).toHaveValue(''));
    expect(nameInput()).toHaveValue('');
  });
});
