import type {
  CatalogEntry, StepCheckOutcome, TaskInstanceView,
} from './types';

interface Envelope<T> { data: T; requestId: string; timestamp: string }
interface ErrorEnvelope { error: { code: string; message: string; details?: unknown }; requestId: string }

export class ApiError extends Error {
  constructor(
    public code: string,
    message: string,
    public requestId: string,
  ) {
    super(message);
  }
}

/** 不透明 token 会话（M2）：与后端 auth_session 表对应，12h TTL。 */
const TOKEN_KEY = 'devsim.token';

export const getToken = () => localStorage.getItem(TOKEN_KEY);
export const setToken = (token: string) => localStorage.setItem(TOKEN_KEY, token);
export const clearToken = () => localStorage.removeItem(TOKEN_KEY);

export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const token = getToken();
  const resp = await fetch(path, {
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(init?.headers ?? {}),
    },
    ...init,
  });
  if (resp.status === 401 && !path.startsWith('/api/auth/login')) {
    // 会话过期/无效：清 token 回登录页（避免各页面各自处理）
    clearToken();
    if (!location.pathname.startsWith('/login')) {
      location.assign('/login');
    }
  }
  const body = await resp.json();
  if (!resp.ok) {
    const err = body as ErrorEnvelope;
    throw new ApiError(err.error?.code ?? 'UNKNOWN', err.error?.message ?? resp.statusText, err.requestId);
  }
  return (body as Envelope<T>).data;
}

export const api = {
  catalog: () => request<CatalogEntry[]>('/api/tasks'),

  startInstance: (releaseId: string) =>
    request<TaskInstanceView>('/api/task-instances', {
      method: 'POST',
      headers: { 'Idempotency-Key': crypto.randomUUID() },
      body: JSON.stringify({ releaseId }),
    }),

  instanceView: (instanceId: string) => request<TaskInstanceView>(`/api/task-instances/${instanceId}`),

  runChecks: (instanceId: string, stepId: string) =>
    request<StepCheckOutcome>(`/api/task-instances/${instanceId}/steps/${stepId}/checks`, {
      method: 'POST',
      body: JSON.stringify({ commandId: crypto.randomUUID() }),
    }),

  resetInstance: (instanceId: string) =>
    request<TaskInstanceView>(`/api/task-instances/${instanceId}/reset`, { method: 'POST' }),

  terminateInstance: (instanceId: string) =>
    request<TaskInstanceView>(`/api/task-instances/${instanceId}/terminate`, { method: 'POST' }),
};
