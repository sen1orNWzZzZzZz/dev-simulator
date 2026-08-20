import { clearToken, request, setToken } from './client';

/** 与 auth 模块 API 对齐的类型（docs §13.2 五角色） */
export type Role = 'STUDENT' | 'INSTRUCTOR' | 'TASK_AUTHOR' | 'TASK_REVIEWER' | 'PLATFORM_ADMIN';

export interface UserView {
  username: string;
  role: Role;
  displayName: string;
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
  return resp.user;
}

export async function logout(): Promise<void> {
  try {
    await request('/api/auth/logout', { method: 'POST' });
  } finally {
    clearToken(); // 即使服务端会话已过期，本地也必须登出
  }
}

export const fetchMe = () => request<UserView>('/api/auth/me');
