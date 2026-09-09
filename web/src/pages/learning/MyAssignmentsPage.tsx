import { useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { api } from '../../api/client';
import { useLearningTerms } from './ProgramsPage';

/**
 * /learning/assignments — 学员视角（ADR-003 P4）：我所在开课的已发布作业，
 * 一键启动实验实例（自动绑定提交）→ 实验页；完成后回此页提交。
 */
export function MyAssignmentsPage() {
  const terms = useLearningTerms();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string | null>(null);

  const { data: assignmentList, isLoading } = useQuery({
    queryKey: ['myAssignments'],
    queryFn: api.myAssignments,
  });

  const startMutation = useMutation({
    mutationFn: (assignmentId: string) => api.startAssignment(assignmentId),
    onSuccess: (submission) => {
      if (submission.taskInstanceId) {
        navigate(`/lab/${submission.taskInstanceId}`);
      }
    },
    onError: (e) => setError((e as Error).message),
  });

  const submitMutation = useMutation({
    mutationFn: (submissionId: string) => api.submitSubmission(submissionId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['mySubmissions'] }),
    onError: (e) => setError((e as Error).message),
  });

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <h1 style={{ fontSize: 15, letterSpacing: '.12em' }}>我的{terms.assignment}</h1>
      {error && <div style={{ color: 'var(--blocked)', fontSize: 12 }}>{error}</div>}

      <div className="card">
        {isLoading && <div className="muted" style={{ fontSize: 12 }}>加载中…</div>}
        {(assignmentList ?? []).length === 0 && !isLoading && (
          <div className="muted" style={{ fontSize: 12 }}>暂无已发布的{terms.assignment}</div>
        )}
        {(assignmentList ?? []).map((a) => (
          <div key={a.id} style={{
            padding: '10px 8px', borderTop: '1px solid var(--border)', fontSize: 12,
            display: 'flex', alignItems: 'center', gap: 12,
          }}>
            <div style={{ flex: 1 }}>
              <div>{a.title}</div>
              <div className="muted" style={{ fontSize: 10, marginTop: 2 }}>
                满分 {a.maxScore}
                {a.dueAt && ` · 截止 ${new Date(a.dueAt).toLocaleString()}`}
              </div>
            </div>
            <button className="btn btn-primary" disabled={startMutation.isPending}
                    onClick={() => startMutation.mutate(a.id)}>
              开始实验
            </button>
          </div>
        ))}
      </div>

      <MySubmissions onSubmit={(id) => submitMutation.mutate(id)} submitting={submitMutation.isPending} />
    </div>
  );
}

/** 我的提交列表（状态 + 成绩 + 提交按钮）。 */
function MySubmissions({ onSubmit, submitting }: {
  onSubmit: (submissionId: string) => void;
  submitting: boolean;
}) {
  const { data: submissionList } = useQuery({
    queryKey: ['mySubmissions'],
    queryFn: api.mySubmissions,
  });
  const navigate = useNavigate();

  if (!submissionList || submissionList.length === 0) {
    return null;
  }
  return (
    <div className="card">
      <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>我的提交</div>
      {submissionList.map((s) => (
        <div key={s.id} style={{
          padding: '8px 8px', borderTop: '1px solid var(--border)', fontSize: 12,
          display: 'flex', alignItems: 'center', gap: 12,
        }}>
          <span style={{ fontFamily: 'var(--mono)', fontSize: 10 }} className="muted">
            {s.assignmentId.slice(0, 8)}…
          </span>
          <span style={{
            color: s.status === 'GRADED' ? 'var(--pass)'
              : s.status === 'SUBMITTED' ? 'var(--text)' : 'var(--muted)',
          }}>
            {s.status}
          </span>
          {s.grade && <span style={{ color: 'var(--pass)' }}>{s.grade.score} 分</span>}
          <span style={{ flex: 1 }} />
          {s.taskInstanceId && (
            <button className="btn" onClick={() => navigate(`/lab/${s.taskInstanceId}`)}>
              进入实验
            </button>
          )}
          {s.status === 'IN_PROGRESS' && (
            <button className="btn btn-primary" disabled={submitting}
                    onClick={() => onSubmit(s.id)}>
              提交
            </button>
          )}
        </div>
      ))}
    </div>
  );
}
