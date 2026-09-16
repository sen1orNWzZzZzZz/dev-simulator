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
  /** ADR-001 P1：本次触发的 CheckRun 聚合 id（重放时返回原 run） */
  checkRunId?: string;
}

export interface TaskEvent {
  type: 'step-status' | 'check-result' | 'sandbox-status' | 'task-completed'
    | 'lease-warning' | 'lease-renewed';
  payload: Record<string, unknown>;
}

/* ---- ADR-002 P1 操作事件（答疑 Agent 数据面） ---- */

export interface TrackActivityRequest {
  eventType: 'step.selected' | 'hint.opened';
  stepKey?: string;
  payload?: Record<string, unknown>;
  /** 客户端生成的幂等键：双击/重试不产生重复事件 */
  eventId: string;
}

export interface ActivityEventView {
  cursor: number;
  eventType: string;
  source: string;
  trust: 'PLATFORM' | 'USER_REPORTED' | 'UNTRUSTED';
  stepKey: string | null;
  /** 源侧幂等键；terminal.command.completed 的 payload.cmdId 引用对应 started 的 eventId */
  eventId: string;
  payloadJson: string | null;
  occurredAt: string;
}

/* ---- ADR-002 P2 答疑会话 ---- */

export interface QaContextInfo {
  activityCount: number;
  latestCheckSummary?: string | null;
  fromCursor: number;
  toCursor: number;
  truncated: boolean;
}

export interface QaTurnView {
  turnId: string;
  qaSessionId: string;
  status: 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
  assistantMessage?: string | null;
  finishReason?: string | null;
  /** 幂等重放：与上次结果相同（此时 contextInfo 为 null） */
  replayed: boolean;
  contextInfo?: QaContextInfo | null;
  createdAt: string;
}

export interface QaMessageView {
  role: 'user' | 'assistant';
  content: string;
  at: string;
}

export interface QaSessionView {
  /** null = 尚未提问过（前端展示身份声明块） */
  sessionId?: string | null;
  status?: string | null;
  policyVersion: string;
  /** P3：harness 不健康时 false——隐藏输入框，历史只读（RFC §17） */
  available: boolean;
  messages: QaMessageView[];
}

/* ---- ADR-002 P3 流式答疑 ---- */

/** POST turns 的 202 应答：挂 EventSource 到 streamUrl（contextInfo 在 started 事件里）。 */
export interface QaTurnAccepted {
  qaSessionId: string;
  turnId: string;
  streamUrl: string;
}

/** askQa 二态：202 受理（accepted）| 200 终态幂等重放（replayed）。 */
export type QaAskOutcome =
  | { kind: 'accepted'; accepted: QaTurnAccepted }
  | { kind: 'replayed'; view: QaTurnView };

/** SSE 事件联合（id 即序号，断线用 Last-Event-ID 续传）。 */
export type QaStreamEvent =
  | { type: 'started'; contextInfo: QaContextInfo }
  | { type: 'token'; text: string }
  | { type: 'tool-summary'; tool: string; decision: string; resourceScope: string; resultSize: number }
  | { type: 'completed'; assistantMessage: string; finishReason: string; promptTokens: number; completionTokens: number }
  | { type: 'failed'; errorCode: string; message: string }
  | { type: 'cancelled' };

/* ---- M2 评审/发布（docs §9.1） ---- */

export type ReleaseStatus =
  | 'DRAFT' | 'VALIDATING' | 'TESTED' | 'PUBLISHED' | 'REJECTED' | 'DEPRECATED' | 'ARCHIVED';

export interface ReleaseView {
  releaseId: string;
  version: string;
  status: ReleaseStatus;
  digest: string;
  publishedAt?: string | null;
  taskDefinitionId: string;
  /** Epic 0：后端状态机单一权威输出——前端只渲染，不自行复制发布规则。 */
  allowedActions: string[];
}

export interface DefinitionView {
  taskKey: string;
  title: string;
  status: ReleaseStatus;
  latestVersion: string;
  updatedAt: string;
}

export interface CheckerChange {
  checkRef: string;
  kind: 'ADDED' | 'REMOVED' | 'TYPE_CHANGED';
  fromType?: string | null;
  toType?: string | null;
}

export interface FieldChange {
  field: string;
  from?: string | null;
  to?: string | null;
}

export interface CapabilityDiff {
  checkerChanges: CheckerChange[];
  envChanges: FieldChange[];
}

export interface ReviewRecord {
  action: string;
  actor: string;
  fromStatus?: string | null;
  toStatus?: string | null;
  comment?: string | null;
  createdAt: string;
}

export interface ReviewDetail {
  release: ReleaseView;
  taskKey: string;
  candidateYaml: string;
  previousRelease?: ReleaseView | null;
  previousYaml?: string | null;
  capabilityDiff: CapabilityDiff;
  risks: string[];
  latestReportJson?: string | null;
  records: ReviewRecord[];
}

export interface ImportResult {
  releaseId: string;
  digest: string;
  reusedExisting: boolean;
  status: ReleaseStatus;
}

/* ---- M2 实例观察（管理端） ---- */

export interface InstanceListItem {
  instanceId: string;
  userId: string;
  releaseId: string;
  taskKey?: string | null;
  taskTitle?: string | null;
  status: InstanceStatus;
  sandboxStatus?: string | null;
  startedAt?: string | null;
  expiresAt?: string | null;
  completedAt?: string | null;
}

export interface TimelineEntry {
  eventType: string;
  payloadJson: string;
  occurredAt: string;
}

export interface EvidenceItem {
  id: string;
  checkExecutionId: string;
  kind: string;
  summary: string;
  sensitivity: string;
  redacted: boolean;
}

export interface InstanceDetail {
  view: TaskInstanceView;
  sandboxStatus?: string | null;
  sandboxProvider?: string | null;
  sandboxExternalRef?: string | null;
  sandboxLeaseExpiresAt?: string | null;
  timeline: TimelineEntry[];
  evidence: EvidenceItem[];
}
