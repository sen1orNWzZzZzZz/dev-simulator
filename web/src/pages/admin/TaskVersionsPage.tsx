import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '../../api/client';
import { ReleaseStatusBadge } from '../../components/ReleaseStatusBadge';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { useAuth } from '../../hooks/useAuth';
import type { DefinitionView } from '../../api/types';

/** /admin/versions — 版本列表 + 弃用/归档（docs §9.1 生命周期后半段）。 */
export function TaskVersionsPage() {
  const { hasRole } = useAuth();
  const queryClient = useQueryClient();
  const [expanded, setExpanded] = useState<string | null>(null);
  const [pending, setPending] = useState<{ action: 'deprecate' | 'archive'; taskKey: string } | null>(null);

  const { data: definitions, isLoading } = useQuery({
    queryKey: ['admin-definitions'],
    queryFn: api.adminDefinitions,
  });

  const act = useMutation({
    mutationFn: ({ action, taskKey }: { action: 'deprecate' | 'archive'; taskKey: string }) =>
      action === 'deprecate' ? api.deprecateDefinition(taskKey) : api.archiveDefinition(taskKey),
    onSuccess: () => {
      setPending(null);
      queryClient.invalidateQueries({ queryKey: ['admin-definitions'] });
      queryClient.invalidateQueries({ queryKey: ['definition-releases'] });
    },
  });

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <h1 style={{ fontSize: 16, marginBottom: 16 }}>版本管理</h1>

      {act.isError && (
        <div className="card" style={{ marginBottom: 16, borderColor: 'var(--blocked)' }}>
          {(act.error as ApiError).message}
        </div>
      )}
      {isLoading && <p className="muted">加载中…</p>}

      <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
        {definitions?.map((def) => (
          <DefinitionRow
            key={def.taskKey}
            def={def}
            expanded={expanded === def.taskKey}
            onToggle={() => setExpanded(expanded === def.taskKey ? null : def.taskKey)}
            canArchive={hasRole('PLATFORM_ADMIN')}
            onAction={(action) => setPending({ action, taskKey: def.taskKey })}
          />
        ))}
      </div>

      {pending && (
        <ConfirmDialog
          title={pending.action === 'deprecate' ? `弃用 ${pending.taskKey}` : `归档 ${pending.taskKey}`}
          impact={pending.action === 'deprecate'
            ? '弃用后该任务所有 PUBLISHED 版本转为 DEPRECATED：历史实例继续运行，但目录不再展示、不可新建。'
            : '归档后该任务完全下线，不可恢复为可发布状态。确认归档？'}
          confirmLabel={pending.action === 'deprecate' ? '确认弃用' : '确认归档'}
          busy={act.isPending}
          onCancel={() => setPending(null)}
          onConfirm={() => act.mutate(pending)}
        />
      )}
    </div>
  );
}

function DefinitionRow({ def, expanded, onToggle, canArchive, onAction }: {
  def: DefinitionView;
  expanded: boolean;
  onToggle: () => void;
  canArchive: boolean;
  onAction: (action: 'deprecate' | 'archive') => void;
}) {
  const { data: releases } = useQuery({
    queryKey: ['definition-releases', def.taskKey],
    queryFn: () => api.definitionReleases(def.taskKey),
    enabled: expanded,
  });

  return (
    <div className="card">
      <div style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
        <div style={{ flex: 1 }}>
          <strong style={{ color: 'var(--white)', fontSize: 13 }}>{def.title}</strong>
          <div className="muted" style={{ fontSize: 11 }}>{def.taskKey} · v{def.latestVersion}</div>
        </div>
        <ReleaseStatusBadge status={def.status} />
        {def.status === 'PUBLISHED' && (
          <button className="btn btn-danger" onClick={() => onAction('deprecate')}>弃用</button>
        )}
        {canArchive && def.status === 'DEPRECATED' && (
          <button className="btn btn-danger" onClick={() => onAction('archive')}>归档</button>
        )}
        <button className="btn" onClick={onToggle}>{expanded ? '收起' : '版本'}</button>
      </div>
      {expanded && (
        <div style={{ marginTop: 12, borderTop: '1px solid var(--border)', paddingTop: 8 }}>
          {!releases && <p className="muted">加载版本…</p>}
          {releases?.map((r) => (
            <div key={r.releaseId} style={{ display: 'flex', gap: 12, fontSize: 11, padding: '3px 0' }}>
              <span style={{ color: 'var(--white)' }}>v{r.version}</span>
              <ReleaseStatusBadge status={r.status} />
              <span className="muted">digest {r.digest.slice(0, 12)}…</span>
              {r.publishedAt && <span className="muted">发布于 {new Date(r.publishedAt).toLocaleString()}</span>}
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
