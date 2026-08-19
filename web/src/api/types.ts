/** 与 runtime API DTO 对齐的类型（M1 子集） */

export interface CatalogEntry {
  releaseId: string;
  taskKey: string;
  version: string;
  title: string;
  description?: string;
  difficulty?: 'beginner' | 'intermediate' | 'advanced';
  estimatedDuration?: string;
  tags: string[];
  observabilityEnabled: boolean;
}

export type InstanceStatus =
  | 'CREATED' | 'PROVISIONING' | 'RUNNING' | 'BLOCKED' | 'COMPLETED' | 'EXPIRED' | 'TERMINATED';

export type StepStatus =
  | 'LOCKED' | 'AVAILABLE' | 'IN_PROGRESS' | 'CHECKING' | 'PASSED' | 'BLOCKED';

export type CheckStatus =
  | 'QUEUED' | 'RUNNING' | 'PASSED' | 'FAILED' | 'ERROR' | 'TIMEOUT' | 'CANCELLED';

export interface CheckSummary {
  executionId: string;
  checkKey: string;
  status: CheckStatus;
  summary?: string;
  endedAt?: string;
}

export interface StepView {
  stepId: string;
  title: string;
  objective: string;
  instructions: string;
  dependsOn: string[];
  optional: boolean;
  status: StepStatus;
  attemptCount: number;
  latestCheck?: CheckSummary | null;
}

export interface TaskInstanceView {
  instanceId: string;
  userId: string;
  releaseId: string;
  taskKey: string;
  taskTitle: string;
  taskVersion: string;
  status: InstanceStatus;
  sandboxStatus: string;
  startedAt?: string;
  completedAt?: string;
  expiresAt?: string;
  steps: StepView[];
}

export interface CheckResultView {
  executionId: string;
  checkKey: string;
  trigger: string;
  status: CheckStatus;
  summary?: string;
  expectedJson?: string;
  actualJson?: string;
  diagnosticsJson?: string;
  durationMs?: number;
  startedAt: string;
  endedAt?: string;
}

export interface StepCheckOutcome {
  stepId: string;
  stepStatus: StepStatus;
  replayed: boolean;
  results: CheckResultView[];
  taskStatus: InstanceStatus;
}

export interface TaskEvent {
  type: 'step-status' | 'check-result' | 'sandbox-status' | 'task-completed' | 'lease-warning';
  payload: Record<string, unknown>;
}
