import type { StepStatus, StepView } from '../api/types';

const STEP_META: Record<StepStatus, { icon: string; label: string; color: string }> = {
  LOCKED: { icon: '🔒', label: '锁定', color: 'var(--faint)' },
  AVAILABLE: { icon: '○', label: '可用', color: 'var(--info)' },
  IN_PROGRESS: { icon: '◐', label: '进行中', color: 'var(--accent)' },
  CHECKING: { icon: '⟳', label: '检测中', color: 'var(--info)' },
  PASSED: { icon: '✓', label: '已通过', color: 'var(--pass)' },
  BLOCKED: { icon: '!', label: '受阻', color: 'var(--blocked)' },
};

/** 左侧步骤栏（前端文档 §3.2.3）：六态图标+文字双通道，点击展开指令。 */
export function StepsSidebar({ steps, selectedId, onSelect }: {
  steps: StepView[];
  selectedId: string | null;
  onSelect: (step: StepView) => void;
}) {
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 6 }}>
      {steps.map((step) => {
        const meta = STEP_META[step.status];
        const clickable = step.status !== 'LOCKED';
        const selected = step.stepId === selectedId;
        return (
          <div
            key={step.stepId}
            className="card"
            onClick={() => clickable && onSelect(step)}
            title={step.status === 'LOCKED' ? `依赖: ${step.dependsOn.join(', ')}` : undefined}
            style={{
              padding: '10px 12px', cursor: clickable ? 'pointer' : 'not-allowed',
              borderColor: selected ? 'var(--accent)' : 'var(--border)',
              opacity: step.status === 'LOCKED' ? 0.55 : 1,
            }}
          >
            <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
              <span style={{ color: meta.color }}>{meta.icon}</span>
              <span style={{ color: selected ? 'var(--white)' : 'var(--text)', flex: 1 }}>{step.title}</span>
              {step.attemptCount > 0 && <span className="muted">×{step.attemptCount}</span>}
            </div>
            <div className="muted" style={{ fontSize: 10, marginTop: 4 }}>
              {meta.label}
              {step.optional && ' · 可选'}
              {step.latestCheck && ` · 最近检测 ${step.latestCheck.status}`}
            </div>
          </div>
        );
      })}
    </div>
  );
}
