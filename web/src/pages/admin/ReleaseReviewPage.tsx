import { useMemo, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate, useParams } from 'react-router-dom';
import { api, ApiError } from '../../api/client';
import { ReleaseStatusBadge } from '../../components/ReleaseStatusBadge';
import { ConfirmDialog } from '../../components/ConfirmDialog';
import { lineDiff } from '../../utils/lineDiff';

/**
 * /admin/review/:releaseId — 评审详情：风险面板 + 能力 diff + YAML 对照 +
 * 自动校验报告 + 评审记录 + 通过/驳回（docs §9.1）。
 */
export function ReleaseReviewPage() {
  const { releaseId } = useParams<{ releaseId: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [rejectReason, setRejectReason] = useState('');
  const [confirming, setConfirming] = useState<'approve' | 'reject' | null>(null);

  const { data: detail, isLoading, isError } = useQuery({
    queryKey: ['review-detail', releaseId],
    queryFn: () => api.reviewDetail(releaseId!),
    enabled: !!releaseId,
  });

  const diffRows = useMemo(
    () => (detail ? lineDiff(detail.previousYaml ?? '', detail.candidateYaml) : []),
    [detail],
  );
  // hooks 必须在提前 return 之前调用
  const latestReport = useMemoPrettyReport(detail?.latestReportJson);

  const invalidate = () => {
    queryClient.invalidateQueries({ queryKey: ['admin-definitions'] });
    queryClient.invalidateQueries({ queryKey: ['review-detail', releaseId] });
  };

  const approve = useMutation({
    mutationFn: () => api.approveRelease(releaseId!),
    onSuccess: () => { invalidate(); navigate('/admin/review'); },
  });
  const reject = useMutation({
    mutationFn: () => api.rejectRelease(releaseId!, rejectReason.trim()),
    onSuccess: () => { invalidate(); navigate('/admin/review'); },
  });

  if (isLoading) return <div className="muted" style={{ padding: 32 }}>加载评审详情…</div>;
  if (isError || !detail) {
    return <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
      <div className="card" style={{ borderColor: 'var(--blocked)' }}>评审详情加载失败。</div>
    </div>;
  }

  // Epic 0：可执行动作完全由后端 allowedActions 决定（VALIDATING/已决态都不渲染决策按钮）
  const actions = new Set(detail.release.allowedActions ?? []);
  const canApprove = actions.has('APPROVE');
  const canReject = actions.has('REJECT');
  const validating = detail.release.status === 'VALIDATING';

  return (
    <div style={{ maxWidth: 1100, margin: '0 auto', padding: 32, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <header style={{ display: 'flex', alignItems: 'center', gap: 16 }}>
        <h1 style={{ fontSize: 16, flex: 1 }}>
          {detail.taskKey} <span className="muted">v{detail.release.version}</span>
        </h1>
        <ReleaseStatusBadge status={detail.release.status} />
        <span className="muted" style={{ fontSize: 10 }}>digest {detail.release.digest.slice(0, 16)}…</span>
      </header>

      {detail.risks.length > 0 && (
        <div className="card" style={{ borderColor: 'var(--blocked)' }}>
          <h3 style={{ fontSize: 12, marginBottom: 8, color: 'var(--blocked)' }}>安全风险</h3>
          <ul style={{ paddingLeft: 18 }}>
            {detail.risks.map((risk) => <li key={risk} style={{ fontSize: 11 }}>{risk}</li>)}
          </ul>
        </div>
      )}

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>能力变化（vs 上一发布版）</h3>
        {!detail.previousRelease && <p className="muted">首个版本，无对照基线。</p>}
        {detail.capabilityDiff.checkerChanges.length === 0 && detail.capabilityDiff.envChanges.length === 0
          && detail.previousRelease && <p className="muted">无能力变化。</p>}
        {detail.capabilityDiff.checkerChanges.length > 0 && (
          <table style={{ width: '100%', fontSize: 11, borderCollapse: 'collapse', marginBottom: 8 }}>
            <tbody>
              {detail.capabilityDiff.checkerChanges.map((c) => (
                <tr key={c.checkRef}>
                  <td style={{ padding: '3px 8px', color: 'var(--white)' }}>{c.checkRef}</td>
                  <td style={{ padding: '3px 8px' }}>
                    <span className={`badge ${c.kind === 'REMOVED' ? 'b-blocked' : c.kind === 'ADDED' ? 'b-run' : 'b-fail'}`}>
                      {c.kind}
                    </span>
                  </td>
                  <td style={{ padding: '3px 8px' }} className="muted">{c.fromType ?? '—'} → {c.toType ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
        {detail.capabilityDiff.envChanges.length > 0 && (
          <table style={{ width: '100%', fontSize: 11, borderCollapse: 'collapse' }}>
            <tbody>
              {detail.capabilityDiff.envChanges.map((c) => (
                <tr key={c.field}>
                  <td style={{ padding: '3px 8px', color: 'var(--white)' }}>{c.field}</td>
                  <td style={{ padding: '3px 8px' }} className="muted">{c.from ?? '—'} → {c.to ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>
          YAML 对照 {detail.previousRelease
            ? <span className="muted">（左 - v{detail.previousRelease.version} / 右 + v{detail.release.version}）</span>
            : <span className="muted">（首个版本，全部为新增）</span>}
        </h3>
        <div style={{ maxHeight: 420, overflow: 'auto', fontSize: 11, lineHeight: 1.5 }}>
          {diffRows.map((row, i) => (
            <div key={i} style={{
              whiteSpace: 'pre-wrap', wordBreak: 'break-all', padding: '0 8px',
              background: row.type === 'add' ? '#4ade8012' : row.type === 'del' ? '#f8717112' : 'transparent',
              color: row.type === 'add' ? 'var(--pass)' : row.type === 'del' ? 'var(--blocked)' : 'var(--muted)',
            }}>
              {row.type === 'add' ? '+ ' : row.type === 'del' ? '- ' : '  '}{row.text}
            </div>
          ))}
        </div>
      </div>

      {latestReport && (
        <div className="card">
          <h3 style={{ fontSize: 12, marginBottom: 8 }}>自动校验报告</h3>
          <pre className="muted" style={{ fontSize: 11, overflow: 'auto', maxHeight: 240 }}>{latestReport}</pre>
        </div>
      )}

      <div className="card">
        <h3 style={{ fontSize: 12, marginBottom: 8 }}>评审记录</h3>
        <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
          {detail.records.map((r, i) => (
            <div key={i} style={{ fontSize: 11, display: 'flex', gap: 10 }}>
              <span className="muted" style={{ flexShrink: 0 }}>{new Date(r.createdAt).toLocaleString()}</span>
              <span style={{ color: 'var(--info)', flexShrink: 0 }}>{r.action}</span>
              <span className="muted" style={{ flexShrink: 0 }}>{r.actor}</span>
              {r.fromStatus && <span className="muted">{r.fromStatus} → {r.toStatus}</span>}
              {r.comment && <span style={{ color: 'var(--text)' }}>{r.comment}</span>}
            </div>
          ))}
        </div>
      </div>

      {validating && (
        <div className="card" role="status" style={{ borderColor: 'var(--info)' }}>
          <span style={{ color: 'var(--info)', fontSize: 12 }}>
            自动校验进行中，校验完成后才能通过或驳回…
          </span>
        </div>
      )}

      {(canApprove || canReject) && (
        <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <div style={{ display: 'flex', gap: 12, alignItems: 'center' }}>
            {canApprove && (
              <button className="btn btn-primary" onClick={() => setConfirming('approve')}>通过并发布</button>
            )}
            {canReject && (
              <>
                <input
                  value={rejectReason}
                  onChange={(e) => setRejectReason(e.target.value)}
                  placeholder="驳回理由（必填）"
                  style={{
                    flex: 1, background: 'var(--panel2)', border: '1px solid var(--border)',
                    color: 'var(--text)', padding: '6px 10px', fontFamily: 'var(--mono)', fontSize: 11,
                  }}
                />
                <button className="btn btn-danger" disabled={!rejectReason.trim()}
                        onClick={() => setConfirming('reject')}>驳回</button>
              </>
            )}
          </div>
          {(approve.isError || reject.isError) && (
            <div style={{ color: 'var(--blocked)', fontSize: 11 }}>
              {((approve.error ?? reject.error) as ApiError).message}
            </div>
          )}
        </div>
      )}

      {confirming === 'approve' && (
        <ConfirmDialog
          title={`发布 v${detail.release.version}`}
          impact="发布后学生即可从目录启动该版本；发布版本不可变。确认通过？"
          confirmLabel="通过并发布"
          busy={approve.isPending}
          onCancel={() => setConfirming(null)}
          onConfirm={() => approve.mutate()}
        />
      )}
      {confirming === 'reject' && (
        <ConfirmDialog
          title={`驳回 v${detail.release.version}`}
          impact={`驳回后该版本回到 REJECTED，作者修改后需重新导入提交。理由：${rejectReason}`}
          confirmLabel="确认驳回"
          busy={reject.isPending}
          onCancel={() => setConfirming(null)}
          onConfirm={() => reject.mutate()}
        />
      )}
    </div>
  );
}

/** 校验报告是 JSON 字符串，美化失败则原样展示。 */
function useMemoPrettyReport(reportJson?: string | null) {
  return useMemo(() => {
    if (!reportJson) return null;
    try {
      return JSON.stringify(JSON.parse(reportJson), null, 2);
    } catch {
      return reportJson;
    }
  }, [reportJson]);
}
