import type {
  ActivityEventView, CatalogEntry, DefinitionView, ImportResult, InstanceDetail,
  InstanceListItem, QaAskOutcome, QaSessionView, QaTurnAccepted, QaTurnView, ReleaseView, ReviewDetail, StepCheckOutcome,
  TaskInstanceView, TrackActivityRequest,
} from './types';

interface Envelope<T> { data: T; requestId: string; timestamp: string }
interface ErrorEnvelope { error: { code: string; message: string; details?: unknown }; requestId: string }

export class ApiError extends Error {
  constructor(
    public code: string,
    message: string,
    public requestId: string,
    public details?: unknown,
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
    // 注意顺序：init 先展开，headers 最后合并——否则调用方自带的 headers
    // （如 Idempotency-Key）会整体覆盖掉 Content-Type/Authorization
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      ...(init?.headers ?? {}),
    },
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
    throw new ApiError(err.error?.code ?? 'UNKNOWN', err.error?.message ?? resp.statusText, err.requestId,
      err.error?.details);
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

  renewInstance: (instanceId: string, minutes?: number) =>
    request<TaskInstanceView>(`/api/task-instances/${instanceId}/renew`, {
      method: 'POST',
      body: JSON.stringify(minutes != null ? { minutes } : {}),
    }),

  /* ---- ADR-002 P1 操作事件 ---- */

  trackActivity: (instanceId: string, body: TrackActivityRequest) =>
    request<{ recorded: boolean }>(`/api/task-instances/${instanceId}/activity`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  activityTimeline: (instanceId: string, afterCursor = 0, limit?: number) =>
    request<ActivityEventView[]>(
      `/api/task-instances/${instanceId}/activity?afterCursor=${afterCursor}${limit ? `&limit=${limit}` : ''}`),

  /* ---- ADR-002 P2/P3 答疑会话 ---- */

  qaSession: (instanceId: string) =>
    request<QaSessionView>(`/api/task-instances/${instanceId}/qa/session`),

  /** P3：202 → accepted（挂 SSE）；200 → replayed 终态重放。commandId 客户端生成（幂等）。 */
  askQa: async (instanceId: string, message: string, stepKey?: string): Promise<QaAskOutcome> => {
    const token = getToken();
    const resp = await fetch(`/api/task-instances/${instanceId}/qa/turns`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify({ commandId: crypto.randomUUID(), stepKey, message }),
    });
    const body = await resp.json();
    if (!resp.ok) {
      const err = body as ErrorEnvelope;
      throw new ApiError(err.error?.code ?? 'UNKNOWN', err.error?.message ?? resp.statusText, err.requestId,
        err.error?.details);
    }
    const data = (body as Envelope<QaTurnAccepted & QaTurnView>).data;
    return data.streamUrl
      ? { kind: 'accepted', accepted: { qaSessionId: data.qaSessionId, turnId: data.turnId, streamUrl: data.streamUrl } }
      : { kind: 'replayed', view: data };
  },

  cancelQa: (instanceId: string, turnId: string) =>
    request<{ turnId: string; status: string }>(
      `/api/task-instances/${instanceId}/qa/turns/${turnId}/cancel`, { method: 'POST' }),

  /** EventSource 不能设 Authorization header → 仅此路径用 ?token=（WS 先例）。 */
  qaEventsUrl: (streamUrl: string) => `${streamUrl}?token=${encodeURIComponent(getToken() ?? '')}`,

  /* ---- M2 评审/发布（docs §9.1） ---- */

  importPackage: (dir: string) =>
    request<ImportResult>('/api/admin/task-packages/import', {
      method: 'POST',
      body: JSON.stringify({ dir }),
    }),

  adminDefinitions: () => request<DefinitionView[]>('/api/admin/definitions'),

  definitionReleases: (taskKey: string) =>
    request<ReleaseView[]>(`/api/admin/definitions/${encodeURIComponent(taskKey)}/releases`),

  reviewDetail: (releaseId: string) =>
    request<ReviewDetail>(`/api/admin/releases/${releaseId}/review-detail`),

  submitRelease: (releaseId: string) =>
    request<ReleaseView>(`/api/admin/releases/${releaseId}/submit`, { method: 'POST' }),

  approveRelease: (releaseId: string) =>
    request<ReleaseView>(`/api/admin/releases/${releaseId}/approve`, { method: 'POST' }),

  rejectRelease: (releaseId: string, reason: string) =>
    request<ReleaseView>(`/api/admin/releases/${releaseId}/reject`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),

  deprecateDefinition: (taskKey: string) =>
    request<null>(`/api/admin/definitions/${encodeURIComponent(taskKey)}/deprecate`, { method: 'POST' }),

  archiveDefinition: (taskKey: string) =>
    request<null>(`/api/admin/definitions/${encodeURIComponent(taskKey)}/archive`, { method: 'POST' }),

  /* ---- M2 实例观察（管理端） ---- */

  adminInstances: () => request<InstanceListItem[]>('/api/admin/instances'),

  adminInstanceDetail: (instanceId: string) =>
    request<InstanceDetail>(`/api/admin/instances/${instanceId}`),

  adminForceTerminate: (instanceId: string) =>
    request<TaskInstanceView>(`/api/admin/instances/${instanceId}/force-terminate`, { method: 'POST' }),
};
