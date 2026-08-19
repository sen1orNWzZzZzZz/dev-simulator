import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { api } from '../api/client';
import type { InstanceStatus, StepView } from '../api/types';
import { ConfirmDialog } from '../components/ConfirmDialog';
import { FeedbackPanel } from '../components/FeedbackPanel';
import { StepsSidebar } from '../components/StepsSidebar';
import { TerminalView } from '../components/TerminalView';
import { useTaskEvents } from '../hooks/useTaskEvents';

const STATUS_BADGE: Record<InstanceStatus, string> = {
  CREATED: '', PROVISIONING: 'b-prov', RUNNING: 'b-run', BLOCKED: 'b-blocked',
  COMPLETED: 'b-done', EXPIRED: 'b-fail', TERMINATED: '',
};

/** /lab/:instanceId — 实验工作台（前端文档 §3.2 四区布局的 M1 版：三栏 + 顶部状态条） */
export function LabPage() {
  const { instanceId } = useParams<{ instanceId: string }>();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [selectedStep, setSelectedStep] = useState<StepView | null>(null);
  const [confirm, setConfirm] = useState<'reset' | 'terminate' | null>(null);

  const { data: view, isLoading, isError, error } = useQuery({
    queryKey: ['instance', instanceId],
    queryFn: () => api.instanceView(instanceId!),
    enabled: !!instanceId,
    refetchInterval: (q) =>
      q.state.data?.status === 'PROVISIONING' || q.state.data?.status === 'CREATED' ? 2000 : false,
  });
  useTaskEvents(instanceId);

  // 自动选中第一个可操作步骤（步骤通过事件后自动展开新解锁的后继）
  useEffect(() => {
    if (!view) return;
    const current = selectedStep && view.steps.find((s) => s.stepId === selectedStep.stepId);
    if (current) {
      setSelectedStep(current); // 同步最新状态
      return;
    }
    const next = view.steps.find((s) => s.status === 'IN_PROGRESS' || s.status === 'CHECKING')
      ?? view.steps.find((s) => s.status === 'AVAILABLE')
      ?? view.steps[0];
    if (next && next.status !== 'LOCKED') setSelectedStep(next);
  }, [view]); // eslint-disable-line react-hooks/exhaustive-deps

  const reset = useMutation({
    mutationFn: () => api.resetInstance(instanceId!),
    onSuccess: (fresh) => {
      setConfirm(null);
      navigate(`/lab/${fresh.instanceId}`, { replace: true });
    },
  });
  const terminate = useMutation({
    mutationFn: () => api.terminateInstance(instanceId!),
    onSuccess: () => {
      setConfirm(null);
      queryClient.invalidateQueries({ queryKey: ['instance', instanceId] });
    },
  });

  if (isLoading) return <div style={{ padding: 32 }} className="muted">加载实例…</div>;
  if (isError || !view) {
    return <div style={{ padding: 32 }}>实例加载失败：{(error as Error)?.message}</div>;
  }

  const running = view.status === 'RUNNING';
  const passedRequired = view.steps.filter((s) => !s.optional && s.status === 'PASSED').length;
  const totalRequired = view.steps.filter((s) => !s.optional).length;

  return (
    <div style={{ display: 'flex', flexDirection: 'column', height: '100%' }}>
      {/* 顶部状态条（§3.2.2） */}
      <header style={{
        display: 'flex', alignItems: 'center', gap: 12, padding: '8px 16px',
        borderBottom: '1px solid var(--border)', background: 'var(--panel)',
      }}>
        <button className="btn" onClick={() => navigate('/catalog')}>← 目录</button>
        <strong style={{ color: 'var(--white)' }}>{view.taskTitle}</strong>
        <span className="badge">v{view.taskVersion}</span>
        <span className={`badge ${STATUS_BADGE[view.status]}`}>
          <span className="dot" />{view.status}
        </span>
        <span className="badge"><span className="dot" />沙箱 {view.sandboxStatus}</span>
        {view.expiresAt && running && (
          <span className="muted">租约至 {new Date(view.expiresAt).toLocaleTimeString()}</span>
        )}
        <span style={{ flex: 1 }} />
        <span className="muted">进度 {passedRequired}/{totalRequired}</span>
        <button className="btn" onClick={() => setConfirm('reset')} disabled={!running && view.status !== 'BLOCKED'}>
          重置任务
        </button>
        <button
          className="btn btn-danger"
          onClick={() => setConfirm('terminate')}
          disabled={view.status === 'TERMINATED' || view.status === 'COMPLETED'}
        >
          终止任务
        </button>
      </header>

      {view.status === 'BLOCKED' && (
        <div style={{ padding: '8px 16px', background: '#f8717115', color: 'var(--blocked)' }}>
          环境异常（BLOCKED）。可尝试重置任务；持续失败请联系支持。
        </div>
      )}
      {view.status === 'COMPLETED' && (
        <div style={{ padding: '8px 16px', background: '#5eead415', color: 'var(--accent)' }}>
          🎉 任务已完成！必做步骤与 finalChecks 全部通过。
        </div>
      )}

      {/* 三栏布局（§3.2.1） */}
      <div style={{ display: 'grid', gridTemplateColumns: '260px 1fr 340px', flex: 1, minHeight: 0 }}>
        <aside style={{ overflow: 'auto', padding: 12, borderRight: '1px solid var(--border)' }}>
          <StepsSidebar steps={view.steps} selectedId={selectedStep?.stepId ?? null} onSelect={setSelectedStep} />
        </aside>
        <main style={{ minWidth: 0, minHeight: 0 }}>
          <TerminalView instanceId={view.instanceId} active={running} />
        </main>
        <aside style={{ borderLeft: '1px solid var(--border)', minHeight: 0 }}>
          <FeedbackPanel
            instanceId={view.instanceId}
            step={selectedStep}
            onOutcome={() => queryClient.invalidateQueries({ queryKey: ['instance', instanceId] })}
          />
        </aside>
      </div>

      {confirm === 'reset' && (
        <ConfirmDialog
          title="重置任务"
          impact="将销毁当前容器与其中全部未保存的修改，并以同一任务版本创建全新实例。"
          confirmLabel="确认重置"
          busy={reset.isPending}
          onConfirm={() => reset.mutate()}
          onCancel={() => setConfirm(null)}
        />
      )}
      {confirm === 'terminate' && (
        <ConfirmDialog
          title="终止任务"
          impact="实例进入终态 TERMINATED，沙箱资源（容器/网络/卷）将被精确回收，不可恢复。"
          confirmLabel="确认终止"
          busy={terminate.isPending}
          onConfirm={() => terminate.mutate()}
          onCancel={() => setConfirm(null)}
        />
      )}
    </div>
  );
}
