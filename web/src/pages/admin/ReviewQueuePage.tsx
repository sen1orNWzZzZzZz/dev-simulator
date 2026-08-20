import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { ReleaseStatusBadge } from '../../components/ReleaseStatusBadge';

/** /admin/review — 评审队列：默认只看待评审（TESTED/VALIDATING），可切全部。 */
export function ReviewQueuePage() {
  const navigate = useNavigate();
  const [showAll, setShowAll] = useState(false);

  const { data: definitions, isLoading } = useQuery({
    queryKey: ['admin-definitions'],
    queryFn: api.adminDefinitions,
  });

  const pending = definitions?.filter((d) => d.status === 'TESTED' || d.status === 'VALIDATING');
  const rows = showAll ? definitions : pending;

  const openLatest = async (taskKey: string) => {
    const releases = await api.definitionReleases(taskKey);
    const candidate = releases[0]; // 后端按创建倒序
    if (candidate) navigate(`/admin/review/${candidate.releaseId}`);
  };

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <div style={{ display: 'flex', alignItems: 'center', marginBottom: 16, gap: 16 }}>
        <h1 style={{ fontSize: 16, flex: 1 }}>评审队列</h1>
        <label className="muted" style={{ fontSize: 11, display: 'flex', gap: 6, alignItems: 'center' }}>
          <input type="checkbox" checked={showAll} onChange={(e) => setShowAll(e.target.checked)} />
          显示全部状态
        </label>
      </div>

      {isLoading && <p className="muted">加载中…</p>}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
        {rows?.map((def) => (
          <div key={def.taskKey} className="card"
               style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
            <div style={{ flex: 1 }}>
              <strong style={{ color: 'var(--white)', fontSize: 13 }}>{def.title}</strong>
              <div className="muted" style={{ fontSize: 11 }}>
                {def.taskKey} · v{def.latestVersion} · 更新于 {new Date(def.updatedAt).toLocaleString()}
              </div>
            </div>
            <ReleaseStatusBadge status={def.status} />
            <button className="btn" onClick={() => openLatest(def.taskKey)}>评审详情</button>
          </div>
        ))}
        {rows?.length === 0 && (
          <div className="card muted">{showAll ? '暂无任务定义。' : '暂无待评审任务。'}</div>
        )}
      </div>
    </div>
  );
}
