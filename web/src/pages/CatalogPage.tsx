import { useMutation, useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { api, ApiError } from '../api/client';
import type { CatalogEntry } from '../api/types';

/** /catalog — 任务目录（前端文档 §3.1） */
export function CatalogPage() {
  const navigate = useNavigate();
  const { data: tasks, isLoading, isError, refetch } = useQuery({
    queryKey: ['catalog'],
    queryFn: api.catalog,
  });

  const start = useMutation({
    mutationFn: (releaseId: string) => api.startInstance(releaseId),
    onSuccess: (view) => navigate(`/lab/${view.instanceId}`),
  });

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <header style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 24 }}>
        <h1 style={{ fontSize: 18, letterSpacing: '.15em' }}>
          DEV SIMULATOR <span className="muted" style={{ fontSize: 11 }}>本机 Docker Desktop</span>
        </h1>
      </header>

      {isLoading && <p className="muted">加载任务目录…</p>}
      {isError && (
        <div className="card">
          目录加载失败。<button className="btn" onClick={() => refetch()}>重试</button>
        </div>
      )}
      {tasks?.length === 0 && (
        <div className="card muted">暂无已发布任务，请联系教师导入任务包。</div>
      )}

      {start.isError && (
        <div className="card" style={{ borderColor: 'var(--blocked)', marginBottom: 16 }}>
          {(start.error as ApiError).code?.startsWith('SANDBOX')
            ? '环境创建失败，可重试'
            : `启动失败：${(start.error as Error).message}`}
        </div>
      )}

      <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fill, minmax(280px, 1fr))', gap: 16 }}>
        {tasks?.map((task) => (
          <TaskCard
            key={task.releaseId}
            task={task}
            starting={start.isPending && start.variables === task.releaseId}
            onStart={() => start.mutate(task.releaseId)}
          />
        ))}
      </div>
    </div>
  );
}

function TaskCard({ task, starting, onStart }: {
  task: CatalogEntry; starting: boolean; onStart: () => void;
}) {
  return (
    <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
      <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
        <strong style={{ fontSize: 13, color: 'var(--white)' }}>{task.title}</strong>
        {task.observabilityEnabled && <span className="badge b-prov">含实验观测</span>}
      </div>
      <p className="muted" style={{ flex: 1 }}>{task.description}</p>
      <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
        {task.difficulty && <span className="badge">{task.difficulty}</span>}
        {task.estimatedDuration && <span className="badge">{task.estimatedDuration}</span>}
        <span className="badge">v{task.version}</span>
        {task.tags.map((t) => <span key={t} className="badge">{t}</span>)}
      </div>
      <button className="btn btn-primary" disabled={starting} onClick={onStart}>
        {starting ? '创建中…' : '开始实验'}
      </button>
    </div>
  );
}
