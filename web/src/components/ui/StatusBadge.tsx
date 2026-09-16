type Tone = 'run' | 'prov' | 'blocked' | 'done' | 'fail' | 'error' | 'neutral';

/** 状态 → 色调的单一映射（实例/步骤/发布状态共用，页面不得各自配色）。 */
const TONE_BY_STATUS: Record<string, Tone> = {
  RUNNING: 'run', PASSED: 'run', COMPLETED: 'done', PUBLISHED: 'done', ACTIVE: 'run', OPEN: 'run',
  CREATED: 'prov', PROVISIONING: 'prov', QUEUED: 'prov', CHECKING: 'prov', VALIDATING: 'prov',
  IN_PROGRESS: 'prov', TESTED: 'prov', AVAILABLE: 'prov', INVITED: 'prov',
  BLOCKED: 'blocked', REJECTED: 'blocked', FAILED: 'fail', DRAFT: 'neutral',
  ERROR: 'error', TIMEOUT: 'fail', CANCELLED: 'neutral', TERMINATED: 'neutral',
  EXPIRED: 'fail', DEPRECATED: 'neutral', ARCHIVED: 'neutral', CLOSED: 'neutral',
  SUSPENDED: 'blocked', LEFT: 'neutral', SUBMITTED: 'done', GRADED: 'done', LOCKED: 'neutral',
};

/** FE-001 通用状态徽标；未知状态按 neutral 渲染原值（不吞信息）。 */
export function StatusBadge({ status }: { status: string }) {
  const tone = TONE_BY_STATUS[status] ?? 'neutral';
  const cls = tone === 'neutral' ? 'badge' : `badge b-${tone}`;
  return (
    <span className={cls}>
      <span className="dot" />
      {status}
    </span>
  );
}
