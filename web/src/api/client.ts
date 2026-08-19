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

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const resp = await fetch(path, {
    headers: { 'Content-Type': 'application/json', ...(init?.headers ?? {}) },
    ...init,
  });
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
