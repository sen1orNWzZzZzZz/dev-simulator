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
/** ADR-003：当前工作空间（tenant_id UUID）；缺省时后端回退到个人空间。 */
const TENANT_KEY = 'devsim.tenant';

export const getToken = () => localStorage.getItem(TOKEN_KEY);
export const setToken = (token: string) => localStorage.setItem(TOKEN_KEY, token);
export const clearToken = () => localStorage.removeItem(TOKEN_KEY);

export const getTenant = () => localStorage.getItem(TENANT_KEY);
export const setTenant = (tenantId: string) => localStorage.setItem(TENANT_KEY, tenantId);
export const clearTenant = () => localStorage.removeItem(TENANT_KEY);

export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const token = getToken();
  const tenantId = getTenant();
  const resp = await fetch(path, {
    // 注意顺序：init 先展开，headers 最后合并——否则调用方自带的 headers
    // （如 Idempotency-Key）会整体覆盖掉 Content-Type/Authorization
    ...init,
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
      // ADR-003：租户解析优先级 header > query > 个人空间回退
      ...(tenantId ? { 'X-Tenant-Id': tenantId } : {}),
      ...(init?.headers ?? {}),
    },
  });
  if (resp.status === 401 && !path.startsWith('/api/auth/login')) {
    // 会话过期/无效：清 token 回登录页（避免各页面各自处理）
    clearToken();
    clearTenant();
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
        ...(getTenant() ? { 'X-Tenant-Id': getTenant()! } : {}),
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

  /** EventSource 不能设 header → 仅此路径用 ?token=&tenant=（WS 先例）。 */
  qaEventsUrl: (streamUrl: string) =>
    `${streamUrl}?token=${encodeURIComponent(getToken() ?? '')}${getTenant() ? `&tenant=${encodeURIComponent(getTenant()!)}` : ''}`,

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

  /* ---- ADR-003 多租户：工作空间 / 成员 / 平台管理 ---- */

  tenantsCurrent: () => request<CurrentTenantView>('/api/tenants/current'),

  tenantMembers: () => request<MemberView[]>('/api/tenants/current/members'),

  addTenantMember: (body: { username: string; displayName?: string; password?: string;
                            memberType?: string; roleCodes: string[] }) =>
    request<MemberView>('/api/tenants/current/members', { method: 'POST', body: JSON.stringify(body) }),

  updateTenantMember: (membershipId: string, status: string) =>
    request<MemberView>(`/api/tenants/current/members/${membershipId}`, {
      method: 'PATCH',
      body: JSON.stringify({ status }),
    }),

  adminTenants: () => request<TenantView[]>('/api/admin/tenants'),

  adminCreateTenant: (body: { code: string; name: string; type: string }) =>
    request<TenantView>('/api/admin/tenants', { method: 'POST', body: JSON.stringify(body) }),

  adminSetCapabilities: (tenantId: string, capabilities: string[]) =>
    request<string[]>(`/api/admin/tenants/${tenantId}/capabilities`, {
      method: 'PUT',
      body: JSON.stringify({ capabilities }),
    }),

  /* ---- ADR-003 P3 组织树 / 档案 / 邀请 / 导入 / 生命周期 ---- */

  orgUnits: () => request<OrgUnitView[]>('/api/tenants/current/org-units'),

  createOrgUnit: (body: { type: string; code: string; name: string; parentId?: string; sortOrder?: number }) =>
    request<OrgUnitView>('/api/tenants/current/org-units', { method: 'POST', body: JSON.stringify(body) }),

  updateOrgUnit: (unitId: string, body: { name?: string; sortOrder?: number; status?: string }) =>
    request<OrgUnitView>(`/api/tenants/current/org-units/${unitId}`, {
      method: 'PATCH',
      body: JSON.stringify(body),
    }),

  moveOrgUnit: (unitId: string, parentId: string | null) =>
    request<OrgUnitView>(`/api/tenants/current/org-units/${unitId}:move`, {
      method: 'POST',
      body: JSON.stringify({ parentId }),
    }),

  profileOf: (membershipId: string) =>
    request<ProfileView | null>(`/api/tenants/current/profiles/${membershipId}`),

  createProfile: (kind: 'employee' | 'student' | 'teacher', body: Record<string, unknown>) =>
    request<ProfileView>(`/api/tenants/current/profiles/${kind}`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  transferMember: (membershipId: string, orgUnitId: string, reason?: string) =>
    request<null>(`/api/tenants/current/profiles/${membershipId}:transfer`, {
      method: 'POST',
      body: JSON.stringify({ orgUnitId, reason }),
    }),

  inviteMember: (body: { username: string; memberType?: string; roleCodes: string[] }) =>
    request<InviteView>('/api/tenants/current/members:invite', {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  importMembersCsv: (csv: string) =>
    request<ImportCsvResult>('/api/tenants/current/members:import', {
      method: 'POST',
      body: JSON.stringify({ csv }),
    }),

  graduateMember: (membershipId: string, reason?: string) =>
    request<null>(`/api/tenants/current/members/${membershipId}:graduate`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),

  leaveMember: (membershipId: string, reason?: string) =>
    request<null>(`/api/tenants/current/members/${membershipId}:leave`, {
      method: 'POST',
      body: JSON.stringify({ reason }),
    }),

  myInvitations: () => request<InvitationView[]>('/api/me/invitations'),

  acceptInvitation: (token: string) =>
    request<null>(`/api/me/invitations/${token}/accept`, { method: 'POST' }),

  /* ---- ADR-003 P4 教学内核（§7 通用模型，学校/企业术语由前端区分） ---- */

  programs: () => request<ProgramView[]>('/api/learning/programs'),

  createProgram: (body: { code: string; name: string; description?: string }) =>
    request<ProgramView>('/api/learning/programs', { method: 'POST', body: JSON.stringify(body) }),

  offerings: (programId: string) =>
    request<OfferingView[]>(`/api/learning/programs/${programId}/offerings`),

  createOffering: (programId: string, body: { code: string; name: string }) =>
    request<OfferingView>(`/api/learning/programs/${programId}/offerings`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  offeringMembers: (offeringId: string) =>
    request<OfferingMemberView[]>(`/api/learning/offerings/${offeringId}/members`),

  addOfferingMember: (offeringId: string, username: string, role: string) =>
    request<OfferingMemberView>(`/api/learning/offerings/${offeringId}/members`, {
      method: 'POST',
      body: JSON.stringify({ username, role }),
    }),

  assignments: (offeringId: string) =>
    request<AssignmentView[]>(`/api/learning/offerings/${offeringId}/assignments`),

  createAssignment: (offeringId: string, body: { title: string; releaseId: string;
                                                 instructions?: string; availableAt?: string;
                                                 dueAt?: string; lateUntil?: string; maxScore?: number;
                                                 attemptLimit?: number;
                                                 submitPolicy?: 'REQUIRE_COMPLETED' | 'ALLOW_INCOMPLETE' }) =>
    request<AssignmentView>(`/api/learning/offerings/${offeringId}/assignments`, {
      method: 'POST',
      body: JSON.stringify(body),
    }),

  publishAssignment: (assignmentId: string) =>
    request<AssignmentView>(`/api/learning/assignments/${assignmentId}:publish`, { method: 'POST' }),

  myAssignments: () => request<AssignmentView[]>('/api/learning/assignments:mine'),

  mySubmissions: () => request<SubmissionView[]>('/api/learning/submissions:mine'),

  /** Epic 0：客户端生成幂等键——双击/断网重试不重复创建 Attempt 实例。 */
  startAssignment: (assignmentId: string) =>
    request<SubmissionView>(
      `/api/learning/assignments/${assignmentId}:start?idempotencyKey=${crypto.randomUUID()}`,
      { method: 'POST' }),

  submitSubmission: (submissionId: string) =>
    request<SubmissionView>(`/api/learning/submissions/${submissionId}:submit`, { method: 'POST' }),

  submissionsOf: (assignmentId: string) =>
    request<SubmissionView[]>(`/api/learning/assignments/${assignmentId}/submissions`),

  gradeSubmission: (submissionId: string, score: number, comment?: string) =>
    request<SubmissionView>(`/api/learning/submissions/${submissionId}/grade`, {
      method: 'POST',
      body: JSON.stringify({ score, comment }),
    }),
};

/** GET /api/tenants/current（ADR-003 §11.1-6）。 */
export interface CurrentTenantView {
  tenantId: string;
  code: string;
  type: string;
  roleCodes: string[];
  permissions: string[];
  capabilities: string[];
}

export interface MemberView {
  membershipId: string;
  tenantId: string;
  username: string;
  displayName: string;
  memberType: string;
  status: string;
  roleCodes: string[];
}

export interface TenantView {
  tenantId: string;
  code: string;
  name: string;
  type: string;
  status: string;
}

/** ADR-003 P3 组织树节点（平铺，按 parentId 组装）。 */
export interface OrgUnitView {
  id: string;
  parentId: string | null;
  type: string;
  code: string;
  name: string;
  path: string;
  sortOrder: number;
  status: string;
}

/** ADR-003 P3 档案统一视图（空字段按类型省略）。 */
export interface ProfileView {
  profileId: string;
  membershipId: string;
  profileType: string;
  no: string;
  primaryOrgUnitId: string | null;
  collegeOrgUnitId: string | null;
  administrativeClassId: string | null;
  positionOrTitle: string | null;
  jobLevelOrEmploymentType: string | null;
  enrollmentYear: number | null;
  educationLevel: string | null;
  status: string;
}

export interface InviteView {
  membershipId: string;
  username: string;
  inviteToken: string;
}

export interface ImportCsvResult {
  succeeded: number;
  skipped: number;
  errors: { line: number; username: string; error: string }[];
}

export interface InvitationView {
  membershipId: string;
  inviteToken: string;
  tenantName: string;
  memberType: string;
}

/* ---- ADR-003 P4 教学内核 ---- */

export interface ProgramView {
  id: string;
  code: string;
  name: string;
  description: string | null;
  status: string;
}

export interface OfferingView {
  id: string;
  programId: string;
  code: string;
  name: string;
  status: string;
  startsOn: string | null;
  endsOn: string | null;
}

export interface OfferingMemberView {
  id: string;
  userId: string;
  username: string;
  role: string;
  status: string;
}

export interface AssignmentView {
  id: string;
  offeringId: string;
  title: string;
  releaseId: string;
  instructions: string | null;
  availableAt: string | null;
  dueAt: string | null;
  lateUntil: string | null;
  maxScore: number;
  attemptLimit: number;
  submitPolicy: 'REQUIRE_COMPLETED' | 'ALLOW_INCOMPLETE';
  status: string;
}

export interface SubmissionView {
  id: string;
  assignmentId: string;
  userId: string;
  username: string;
  taskInstanceId: string | null;
  status: string;
  late: boolean;
  submittedAt: string | null;
  grade: { score: number; comment: string | null; gradedAt: string } | null;
}
