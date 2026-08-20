import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, ApiError } from '../../api/client';
import { ReleaseStatusBadge } from '../../components/ReleaseStatusBadge';

/** /authoring/tasks — 作者的任务包管理：导入（DRAFT 候选）+ 提交评审（docs §9.1）。 */
export function MyTasksPage() {
  const queryClient = useQueryClient();
  const [dir, setDir] = useState('');
  const [notice, setNotice] = useState<string | null>(null);

  const { data: definitions, isLoading } = useQuery({
    queryKey: ['admin-definitions'],
    queryFn: api.adminDefinitions,
  });

  const invalidate = () => queryClient.invalidateQueries({ queryKey: ['admin-definitions'] });

  const importPkg = useMutation({
    mutationFn: () => api.importPackage(dir.trim()),
    onSuccess: (result) => {
      setNotice(result.reusedExisting
        ? `内容未变化，复用既有版本（${result.status}）`
        : `已导入为 ${result.status} 候选，digest=${result.digest.slice(0, 12)}…`);
      setDir('');
      invalidate();
    },
  });

  const submit = useMutation({
    // 提交该任务最新的 DRAFT/REJECTED 版本（digest 幂等：未变更是同一行）
    mutationFn: async (taskKey: string) => {
      const releases = await api.definitionReleases(taskKey);
      const candidate = releases.find((r) => r.status === 'DRAFT' || r.status === 'REJECTED');
      if (!candidate) throw new Error('没有可提交的 DRAFT/REJECTED 版本（内容未变化时请先修改任务包再导入）');
      return api.submitRelease(candidate.releaseId);
    },
    onSuccess: (release) => {
      setNotice(release.status === 'TESTED'
        ? `v${release.version} 自动校验通过，待评审`
        : `v${release.version} 自动校验未通过（${release.status}），请查看评审详情`);
      invalidate();
    },
  });

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <h1 style={{ fontSize: 16, marginBottom: 16 }}>我的任务</h1>

      <div className="card" style={{ marginBottom: 20, display: 'flex', gap: 12, alignItems: 'flex-end' }}>
        <label style={{ flex: 1, display: 'flex', flexDirection: 'column', gap: 4 }}>
          <span className="muted" style={{ fontSize: 10 }}>任务包目录（服务端本机绝对路径）</span>
          <input
            value={dir}
            onChange={(e) => setDir(e.target.value)}
            placeholder="D:\path\to\task-package"
            style={{
              background: 'var(--panel2)', border: '1px solid var(--border)', color: 'var(--text)',
              padding: '8px 10px', fontFamily: 'var(--mono)', fontSize: 12,
            }}
          />
        </label>
        <button className="btn btn-primary" disabled={!dir.trim() || importPkg.isPending}
                onClick={() => { setNotice(null); importPkg.mutate(); }}>
          {importPkg.isPending ? '导入中…' : '导入任务包'}
        </button>
      </div>

      {notice && <div className="card" style={{ marginBottom: 16, borderColor: 'var(--accent)' }}>{notice}</div>}
      {(importPkg.isError || submit.isError) && (
        <div className="card" style={{ marginBottom: 16, borderColor: 'var(--blocked)' }}>
          {((importPkg.error ?? submit.error) as ApiError).message}
        </div>
      )}

      {isLoading && <p className="muted">加载中…</p>}
      <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
        {definitions?.map((def) => (
          <div key={def.taskKey} className="card"
               style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
            <div style={{ flex: 1 }}>
              <strong style={{ color: 'var(--white)', fontSize: 13 }}>{def.title}</strong>
              <div className="muted" style={{ fontSize: 11 }}>
                {def.taskKey} · v{def.latestVersion} · 更新于 {new Date(def.updatedAt).toLocaleString()}
              </div>
            </div>
            <ReleaseStatusBadge status={def.status} />
            <button
              className="btn"
              disabled={submit.isPending || !['DRAFT', 'REJECTED'].includes(def.status)}
              title="对最新的 DRAFT/REJECTED 版本跑自动校验并进入评审"
              onClick={() => { setNotice(null); submit.mutate(def.taskKey); }}>
              提交评审
            </button>
          </div>
        ))}
        {definitions?.length === 0 && (
          <div className="card muted">还没有任务，先导入一个任务包。</div>
        )}
      </div>
    </div>
  );
}
