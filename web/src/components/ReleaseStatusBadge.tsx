import type { ReleaseStatus } from '../api/types';

/** 评审状态徽章（docs §9.1 状态机配色：进行中蓝、通过绿、驳回红、归档灰）。 */
export function ReleaseStatusBadge({ status }: { status: ReleaseStatus | string }) {
  const cls: Record<string, string> = {
    DRAFT: '',
    VALIDATING: 'b-prov',
    TESTED: 'b-prov',
    PUBLISHED: 'b-run',
    REJECTED: 'b-blocked',
    DEPRECATED: 'b-fail',
    ARCHIVED: '',
  };
  return <span className={`badge ${cls[status] ?? ''}`}>{status}</span>;
}
