import { useMutation } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { CheckResultView, StepCheckOutcome, StepView } from '../api/types';
import { QaTab } from './QaTab';

const STATUS_BADGE: Record<string, string> = {
  PASSED: 'b-run', FAILED: 'b-fail', ERROR: 'b-error', TIMEOUT: 'b-fail',
};

/**
 * 右侧面板（目标 + 检测结果 + 答疑 三个 Tab）。
 * ADR-002 P2：答疑不依赖选中步骤，!step 守卫下沉到 goal/results 内容内部，
 * tab 栏与答疑 tab 无条件渲染。
 */
export function FeedbackPanel({ instanceId, step, onOutcome }: {
  instanceId: string;
  step: StepView | null;
  onOutcome: (outcome: StepCheckOutcome) => void;
}) {
  const [tab, setTab] = useState<'goal' | 'results' | 'qa'>('goal');
  const [lastOutcome, setLastOutcome] = useState<StepCheckOutcome | null>(null);

  const runChecks = useMutation({
    mutationFn: () => api.runChecks(instanceId, step!.stepId),
    onSuccess: (outcome) => {
      setLastOutcome(outcome);
      setTab('results');
      onOutcome(outcome);
    },
  });

  useEffect(() => {
    setLastOutcome(null);
    // 切换步骤时答疑 tab 保持（会话是实例级的，不随步骤选择重置）
    setTab((t) => (t === 'qa' ? 'qa' : 'goal'));
  }, [step?.stepId]);

  const canCheck = step != null && (step.status === 'AVAILABLE' || step.status === 'IN_PROGRESS');
  const checking = step?.status === 'CHECKING' || runChecks.isPending;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%' }}>
      <div style={{ display: 'flex', gap: 0, borderBottom: '1px solid var(--border)' }}>
        {(['goal', 'results', 'qa'] as const).map((t) => (
          <button
            key={t}
            className="btn"
            onClick={() => setTab(t)}
            style={{
              border: 'none', borderBottom: tab === t ? '2px solid var(--accent)' : '2px solid transparent',
              color: tab === t ? 'var(--accent)' : 'var(--muted)', textTransform: 'none',
            }}
          >
            {t === 'goal' ? '目标' : t === 'results' ? '检测结果' : '答疑'}
            {t === 'results' && lastOutcome && ` (${lastOutcome.results.length})`}
          </button>
        ))}
      </div>

      <div style={{ flex: 1, overflow: 'auto', padding: 12 }}>
        {tab === 'goal' && (!step ? (
          <p className="muted">从左侧选择一个步骤</p>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <section>
              <h4 style={{ color: 'var(--white)', marginBottom: 4 }}>目标</h4>
              <p>{step.objective}</p>
            </section>
            <section>
              <h4 style={{ color: 'var(--white)', marginBottom: 4 }}>说明</h4>
              <p className="muted" style={{ whiteSpace: 'pre-wrap' }}>{step.instructions}</p>
            </section>
            {step.dependsOn.length > 0 && (
              <section>
                <h4 style={{ color: 'var(--white)', marginBottom: 4 }}>依赖步骤</h4>
                <p className="muted">{step.dependsOn.join(' → ')}</p>
              </section>
            )}
          </div>
        ))}

        {tab === 'results' && (!step ? (
          <p className="muted">从左侧选择一个步骤</p>
        ) : (
          <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            {!lastOutcome && <p className="muted">尚未运行检测</p>}
            {lastOutcome?.replayed && <p className="muted">（幂等重放：与上次结果相同）</p>}
            {lastOutcome?.results.map((r) => <CheckResultItem key={r.executionId} result={r} />)}
            {lastOutcome && lastOutcome.results.some((r) => r.status === 'ERROR' || r.status === 'TIMEOUT') && (
              <p style={{ color: 'var(--error)' }}>存在平台异常（ERROR/TIMEOUT），不计入失败，可重试。</p>
            )}
          </div>
        ))}

        {tab === 'qa' && <QaTab instanceId={instanceId} stepKey={step?.stepId ?? null} />}
      </div>

      {tab !== 'qa' && (
        <div style={{ padding: 12, borderTop: '1px solid var(--border)' }}>
          <button
            className="btn btn-primary"
            style={{ width: '100%' }}
            disabled={!canCheck || checking}
            onClick={() => runChecks.mutate()}
          >
            {checking ? '检测中…' : '运行检测'}
          </button>
          {runChecks.isError && (
            <p style={{ color: 'var(--blocked)', marginTop: 8 }}>
              检测请求失败：{(runChecks.error as Error).message}
            </p>
          )}
        </div>
      )}
    </div>
  );
}

function CheckResultItem({ result }: { result: CheckResultView }) {
  const [expanded, setExpanded] = useState(false);
  return (
    <div className="card" style={{ padding: '8px 12px', cursor: 'pointer' }} onClick={() => setExpanded(!expanded)}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
        <span className={`badge ${STATUS_BADGE[result.status] ?? ''}`}>{result.status}</span>
        <span style={{ flex: 1 }}>{result.checkKey}</span>
        {result.durationMs != null && <span className="muted">{result.durationMs}ms</span>}
      </div>
      {expanded && (
        <div style={{ marginTop: 8, fontSize: 11 }}>
          {result.summary && <p style={{ marginBottom: 6 }}>{result.summary}</p>}
          {(result.expectedJson || result.actualJson) && (
            <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 8 }}>
              <div>
                <div className="muted">期望</div>
                <pre style={{ whiteSpace: 'pre-wrap' }}>{result.expectedJson ?? '—'}</pre>
              </div>
              <div>
                <div className="muted">实际</div>
                <pre style={{ whiteSpace: 'pre-wrap' }}>{result.actualJson ?? '—'}</pre>
              </div>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
