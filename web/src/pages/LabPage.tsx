import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { api, ApiError } from '../api/client';
import type { InstanceStatus, StepView, TaskEvent } from '../api/types';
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
  const [leaseWarning, setLeaseWarning] = useState<string | null>(null);

  const { data: view, isLoading, isError, error } = useQuery({
    queryKey: ['instance', instanceId],
    queryFn: () => api.instanceView(instanceId!),
    enabled: !!instanceId,
    refetchInterval: (q) =>
      q.state.data?.status === 'PROVISIONING' || q.state.data?.status === 'CREATED' ? 2000 : false,
  });
  useTaskEvents(instanceId, (event: TaskEvent) => {
    if (event.type === 'lease-warning') {
      const seconds = event.payload.remainingSeconds as number | undefined;
      setLeaseWarning(seconds != null
        ? `租约即将到期（约 ${Math.max(1, Math.round(seconds / 60))} 分钟），请及时续期或保存工作。`
        : '租约即将到期，请及时续期或保存工作。');
    }
    if (event.type === 'lease-renewed') {
      setLeaseWarning(null); // 续租成功后撤销预警横幅
    }
  });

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

  // ADR-002 P1：仅显式点击上报 step.selected（自动选中不算用户操作）；
  // fire-and-forget，失败静默不阻塞 UI；eventId 客户端生成，双击/重试幂等。
  const handleSelectStep = (step: StepView) => {
    setSelectedStep(step);
    if (instanceId) {
      api.trackActivity(instanceId, {
        eventType: 'step.selected',
        stepKey: step.stepId,
        eventId: crypto.randomUUID(),
      }).catch(() => {});
    }
  };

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
  const renew = useMutation({
    mutationFn: () => api.renewInstance(instanceId!),
    onSuccess: () => {
      setLeaseWarning(null);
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
          <LeaseCountdown expiresAt={view.expiresAt} />
        )}
        {running && (
          <button className="btn" onClick={() => renew.mutate()} disabled={renew.isPending}>
            {renew.isPending ? '续期中…' : '续期'}
          </button>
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

      {leaseWarning && running && (
        <div className="pulse" style={{ padding: '8px 16px', background: '#fbbf2415', color: 'var(--fail)' }}>
          ⏳ {leaseWarning}
        </div>
      )}
      {renew.isError && (
        <div style={{ padding: '8px 16px', background: '#f8717115', color: 'var(--blocked)' }}>
          续期失败：{(renew.error as ApiError).message}
        </div>
      )}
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
          <StepsSidebar steps={view.steps} selectedId={selectedStep?.stepId ?? null} onSelect={handleSelectStep} />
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

/** 租约倒计时（每秒走表）；<5min 红色脉冲，到期后显示 00:00 等待回收事件。 */
function LeaseCountdown({ expiresAt }: { expiresAt: string }) {
  const [, tick] = useState(0);
  useEffect(() => {
    const timer = setInterval(() => tick((n) => n + 1), 1000);
    return () => clearInterval(timer);
  }, []);

  const remainingMs = Math.max(0, new Date(expiresAt).getTime() - Date.now());
  const totalSeconds = Math.floor(remainingMs / 1000);
  const hh = Math.floor(totalSeconds / 3600);
  const mm = Math.floor((totalSeconds % 3600) / 60);
  const ss = totalSeconds % 60;
  const text = hh > 0
    ? `${hh}:${String(mm).padStart(2, '0')}:${String(ss).padStart(2, '0')}`
    : `${String(mm).padStart(2, '0')}:${String(ss).padStart(2, '0')}`;
  const urgent = remainingMs < 5 * 60 * 1000;

  return (
    <span className={urgent ? 'pulse' : undefined}
          style={{ color: urgent ? 'var(--blocked)' : 'var(--muted)' }}>
      租约剩余 {text}
    </span>
  );
}
