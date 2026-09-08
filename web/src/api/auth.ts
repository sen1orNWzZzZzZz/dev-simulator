import { clearTenant, clearToken, getTenant, request, setTenant, setToken } from './client';

/** 与 auth 模块 API 对齐的类型（docs §13.2 五角色） */
export type Role = 'STUDENT' | 'INSTRUCTOR' | 'TASK_AUTHOR' | 'TASK_REVIEWER' | 'PLATFORM_ADMIN';

/** ADR-003 §11.1：/me 返回的可访问工作空间。 */
export interface WorkspaceView {
  tenantId: string;
  code: string;
  name: string;
  type: string;
  roleCodes: string[];
}

export interface UserView {
  username: string;
  role: Role;
  displayName: string;
  workspaces: WorkspaceView[];
}

interface LoginResponse {
  token: string;
  expiresAt: string;
  user: UserView;
}

export async function login(username: string, password: string): Promise<UserView> {
  const resp = await request<LoginResponse>('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username, password }),
  });
  setToken(resp.token);
  seedCurrentTenant(resp.user);
  return resp.user;
}

/** 开放注册（ADR-003 P4）：注册即建个人空间并直接登录。 */
export async function register(username: string, password: string, displayName: string,
                               email: string): Promise<UserView> {
  const resp = await request<LoginResponse>('/api/auth/register', {
    method: 'POST',
    body: JSON.stringify({ username, password, displayName, email: email || undefined }),
  });
  setToken(resp.token);
  seedCurrentTenant(resp.user);
  return resp.user;
}

/** 登录后初始化当前工作空间：优先个人空间（个人空间恒定存在，§6.1）。 */
function seedCurrentTenant(user: UserView) {
  const available = new Set(user.workspaces.map((w) => w.tenantId));
  const stored = getTenant();
  if (stored && available.has(stored)) return;
  const personal = user.workspaces.find((w) => w.type === 'PERSONAL') ?? user.workspaces[0];
  if (personal) setTenant(personal.tenantId);
}

export async function logout(): Promise<void> {
  try {
    await request('/api/auth/logout', { method: 'POST' });
  } finally {
    clearToken(); // 即使服务端会话已过期，本地也必须登出
    clearTenant();
  }
}

export const fetchMe = () => request<UserView>('/api/auth/me');
