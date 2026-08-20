import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { api, ApiError } from '../../api/client';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useAuth } from '../../hooks/useAuth';

/** /admin/instances/:id — 实例详情：聚合视图 + 沙箱卡片 + outbox 时间线 + 证据 + 强杀。 */
export function InstanceDetailPage() {
  const { instanceId } = useParams<{ instanceId: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { hasRole } = useAuth();
  const [confirming, setConfirming] = useState(false);

  const { data: detail, isLoading, isError, error } = useQuery({
    queryKey: ['admin-instance', instanceId],
    queryFn: () => api.adminInstanceDetail(instanceId!),
    enabled: !!instanceId,
  });

  const forceTerminate = useMutation({
    mutationFn: () => api.adminForceTerminate(instanceId!),
    onSuccess: () => {
      setConfirming(false);
      queryClient.invalidateQueries({ queryKey: ['admin-instance', instanceId] });
      queryClient.invalidateQueries({ queryKey: ['admin-instances'] });
    },
  });

  if (isLoading) return <div className="muted" style={{ padding: 32 }}>加载实例详情…</div>;
  if (isError || !detail) {
    return <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <div className="card" style={{ borderColor: 'var(--blocked)' }}>
        实例详情加载失败：{(error as Error)?.message}
      </div>
    </div>;
  }

  const { view } = detail;
  const terminable = view.status === 'RUNNING' || view.status === 'BLOCKED' || view.status === 'PROVISIONING';

  return (
    <div style={{ maxWidth: 1100, margin: '0 auto', padding: 32, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <header style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
        <button className="btn" onClick={() => navigate('/admin/instances')}>← 实例列表</button>
        <h1 style={{ fontSize: 16, flex: 1 }}>
          {view.taskTitle} <span className="muted">v{view.taskVersion} · {view.userId}</span>
        </h1>
        <span className="badge">{view.status}</span>
        {hasRole('PLATFORM_ADMIN') && terminable && (
          <button className="btn btn-danger" onClick={() => setConfirming(true)}>强制终止</button>
        )}
      </header>

      {forceTerminate.isError && (
        <div className="card" style={{ borderColor: 'var(--blocked)' }}>
          强杀失败：{(forceTerminate.error as ApiError).message}
        </div>
      )}

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>沙箱</h3>
        <div style={{ fontSize: 11, display: 'grid', gridTemplateColumns: '120px 1fr', gap: '4px 12px' }}>
          <span className="muted">状态</span><span>{detail.sandboxStatus ?? '—'}</span>
          <span className="muted">Provider</span><span>{detail.sandboxProvider ?? '—'}</span>
          <span className="muted">容器引用</span><span>{detail.sandboxExternalRef ?? '—'}</span>
          <span className="muted">沙箱租约至</span>
          <span>{detail.sandboxLeaseExpiresAt ? new Date(detail.sandboxLeaseExpiresAt).toLocaleString() : '—'}</span>
          <span className="muted">实例租约至</span>
          <span>{view.expiresAt ? new Date(view.expiresAt).toLocaleString() : '—'}</span>
        </div>
      </div>

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>步骤进度</h3>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 11 }}>
          {view.steps.map((s) => (
            <div key={s.stepId} style={{ display: 'flex', gap: 12 }}>
              <span style={{ color: 'var(--white)', flex: 1 }}>{s.title}</span>
              <span className="muted">{s.status}</span>
              <span className="muted">尝试 {s.attemptCount} 次</span>
              {s.latestCheck && <span className="muted">最近检测 {s.latestCheck.status}</span>}
            </div>
          ))}
        </div>
      </div>

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>事件时间线（outbox）</h3>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 11, maxHeight: 320, overflow: 'auto' }}>
          {detail.timeline.map((e, i) => (
            <div key={i} style={{ display: 'flex', gap: 12 }}>
              <span className="muted" style={{ flexShrink: 0 }}>{new Date(e.occurredAt).toLocaleTimeString()}</span>
              <span style={{ color: 'var(--info)', flexShrink: 0 }}>{e.eventType}</span>
              <span className="muted" style={{ wordBreak: 'break-all' }}>{e.payloadJson}</span>
            </div>
          ))}
          {detail.timeline.length === 0 && <p className="muted">暂无事件。</p>}
        </div>
      </div>

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>证据</h3>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 11 }}>
          {detail.evidence.map((e) => (
            <div key={e.id} style={{ display: 'flex', gap: 12 }}>
              <span className="badge" style={{ flexShrink: 0 }}>{e.kind}</span>
              <span style={{ flex: 1, wordBreak: 'break-all' }}>{e.summary}</span>
              {e.redacted && <span className="muted">已脱敏</span>}
              {e.sensitivity !== 'PUBLIC' && <span className="muted">{e.sensitivity}</span>}
            </div>
          ))}
          {detail.evidence.length === 0 && <p className="muted">暂无证据记录。</p>}
        </div>
      </div>

      {confirming && (
        <ConfirmDialog
          title="强制终止实例"
          impact={`将立即终止 ${view.userId} 的实例并回收沙箱资源，操作会记入审计事件。确认强杀？`}
          confirmLabel="强制终止"
          busy={forceTerminate.isPending}
          onCancel={() => setConfirming(false)}
          onConfirm={() => forceTerminate.mutate()}
        />
      )}
    </div>
  );
}
