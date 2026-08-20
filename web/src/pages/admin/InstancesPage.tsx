import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import type { InstanceStatus } from '../../api/types';

const STATUS_BADGE: Record<InstanceStatus, string> = {
  CREATED: '', PROVISIONING: 'b-prov', RUNNING: 'b-run', BLOCKED: 'b-blocked',
  COMPLETED: 'b-done', EXPIRED: 'b-fail', TERMINATED: '',
};

/** /admin/instances — 讲师/管理员的全局实例观察列表（docs §14.2 M2 退出标准）。 */
export function InstancesPage() {
  const navigate = useNavigate();
  const { data: instances, isLoading } = useQuery({
    queryKey: ['admin-instances'],
    queryFn: api.adminInstances,
    refetchInterval: 15_000, // 观察视图轻量轮询，状态新鲜度优先
  });

  return (
    <div style={{ maxWidth: 1100, margin: '0 auto', padding: 32 }}>
      <h1 style={{ fontSize: 16, marginBottom: 16 }}>实例观察</h1>
      {isLoading && <p className="muted">加载中…</p>}

      <div className="card" style={{ padding: 0 }}>
        <table style={{ width: '100%', fontSize: 11, borderCollapse: 'collapse' }}>
          <thead>
            <tr className="muted" style={{ textAlign: 'left' }}>
              <th style={{ padding: '8px 12px' }}>任务</th>
              <th style={{ padding: '8px 12px' }}>用户</th>
              <th style={{ padding: '8px 12px' }}>状态</th>
              <th style={{ padding: '8px 12px' }}>沙箱</th>
              <th style={{ padding: '8px 12px' }}>开始时间</th>
              <th style={{ padding: '8px 12px' }}>租约到期</th>
              <th style={{ padding: '8px 12px' }} />
            </tr>
          </thead>
          <tbody>
            {instances?.map((row) => (
              <tr key={row.instanceId} style={{ borderTop: '1px solid var(--border)' }}>
                <td style={{ padding: '8px 12px', color: 'var(--white)' }}>
                  {row.taskTitle ?? row.taskKey ?? row.releaseId.slice(0, 8)}
                </td>
                <td style={{ padding: '8px 12px' }}>{row.userId}</td>
                <td style={{ padding: '8px 12px' }}>
                  <span className={`badge ${STATUS_BADGE[row.status] ?? ''}`}>{row.status}</span>
                </td>
                <td style={{ padding: '8px 12px' }} className="muted">{row.sandboxStatus ?? '—'}</td>
                <td style={{ padding: '8px 12px' }} className="muted">
                  {row.startedAt ? new Date(row.startedAt).toLocaleString() : '—'}
                </td>
                <td style={{ padding: '8px 12px' }} className="muted">
                  {row.expiresAt ? new Date(row.expiresAt).toLocaleString() : '—'}
                </td>
                <td style={{ padding: '8px 12px' }}>
                  <button className="btn" onClick={() => navigate(`/admin/instances/${row.instanceId}`)}>
                    详情
                  </button>
                </td>
              </tr>
            ))}
            {instances?.length === 0 && (
              <tr><td colSpan={7} style={{ padding: 16 }} className="muted">暂无实例。</td></tr>
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
}
