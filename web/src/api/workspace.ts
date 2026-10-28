import { request } from './client';

export interface WorkspaceFile {
  path: string;
  content: string;
  role: 'starter' | 'test';
  readOnly: boolean;
  revision: string;
}
export interface PythonExecution {
  status: 'PASSED' | 'FAILED' | 'ERROR' | 'TIMEOUT';
  exitCode?: number;
  stdout?: string;
  stderr?: string;
  truncated?: boolean;
  durationMs?: number;
  testsRun?: number;
  cases?: { id: string; status: string; message?: string }[];
  rules?: { path: string; node: string; minimum: number; actual?: number; passed: boolean; message?: string }[];
}
export interface Breakpoint { path: string; line: number }
export interface DebugState {
  sessionId: string;
  status: 'RUNNING' | 'PAUSED' | 'TERMINATED' | 'ERROR';
  stopId: number;
  reason?: string;
  stdout: string;
  truncated: boolean;
  stack: { id: number; path: string; line: number; function: string; variables: { name: string; type: string; value: string }[] }[];
}
export type DebugCommand =
  | { action: 'start'; path: string; revision: string; breakpoints: Breakpoint[] }
  | { action: 'state' | 'stop' | 'pause'; sessionId: string }
  | { action: 'continue' | 'step' | 'next' | 'return'; sessionId: string; stopId: number }
  | { action: 'breakpoints'; sessionId: string; breakpoints: Breakpoint[] };
export interface LanguageRequest {
  operation: 'diagnostics' | 'completion' | 'hover' | 'definition';
  path: string;
  content?: string;
  line?: number;
  column?: number;
}
export interface LanguageResult {
  diagnostics: { line: number; column: number; severity: string; message: string }[];
  items?: { label?: string; kind?: string; insertText?: string; name?: string; description?: string; documentation?: string; path?: string | null; line?: number; column?: number }[];
}
const base = (id: string) => `/api/task-instances/${encodeURIComponent(id)}/workspace`;
export const workspace = {
  files: (id: string) => request<{ files: WorkspaceFile[] }>(`${base(id)}/files`),
  sync: (id: string, files: { path: string; content: string; baseRevision: string }[]) =>
    request<{ files: WorkspaceFile[] }>(`${base(id)}/files`, { method: 'PUT', body: JSON.stringify({ files }) }),
  execute: (id: string, kind: 'run' | 'unit' | 'stdout' | 'ast', path?: string) =>
    request<PythonExecution>(`${base(id)}/executions`, { method: 'POST', body: JSON.stringify({ kind, path }) }),
  debug: (id: string, command: DebugCommand) =>
    request<DebugState>(`${base(id)}/debug`, { method: 'POST', body: JSON.stringify(command) }),
  language: (id: string, command: LanguageRequest) =>
    request<LanguageResult>(`${base(id)}/language`, { method: 'POST', body: JSON.stringify(command) }),
};
