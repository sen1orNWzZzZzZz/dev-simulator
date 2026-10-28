import { request } from './client';

export interface StudioDocument {
  schemaVersion: 'devsim.studio/v1';
  id: string;
  title: string;
  taskKey: string;
  version: string;
  description: string;
  image: string;
  updatedAt: string;
  steps: { id: string; title: string; objective: string; body: string; hint: string }[];
  files: { path: string; content: string; role: 'starter' | 'test' | 'reference' }[];
  checks: { unit: boolean; stdout: boolean; ast: boolean };
  expectedStdout?: string | null;
  astRules?: { path: string; node: string; name?: string | null; minimum: number }[] | null;
}
export interface CloudDraft {
  draft: StudioDocument;
  revision: number;
  updatedAt: string;
}
export const studio = {
  list: () => request<CloudDraft[]>('/api/authoring/studio/drafts'),
  get: (id: string) => request<CloudDraft>(`/api/authoring/studio/drafts/${encodeURIComponent(id)}`),
  save: (draft: StudioDocument, baseRevision: number) =>
    request<CloudDraft>(`/api/authoring/studio/drafts/${encodeURIComponent(draft.id)}`, {
      method: 'PUT', body: JSON.stringify({ draft, baseRevision }),
    }),
  remove: (id: string, revision: number) =>
    request<{ deleted: boolean }>(`/api/authoring/studio/drafts/${encodeURIComponent(id)}?revision=${revision}`, { method: 'DELETE' }),
  compile: (id: string, revision: number) =>
    request<{ draftId: string; sourceRevision: number; release: { releaseId: string; digest: string; status: string; reusedExisting: boolean } }>(
      `/api/authoring/studio/drafts/${encodeURIComponent(id)}:compile`, { method: 'POST', body: JSON.stringify({ revision }) },
    ),
};
