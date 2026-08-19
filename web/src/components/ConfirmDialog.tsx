import { useState } from 'react';

/** 危险操作三段式确认（前端文档 §3.7 思路在 M1 的简化版）：说明影响范围 → 明确确认。 */
export function ConfirmDialog({ title, impact, confirmLabel, onConfirm, onCancel, busy }: {
  title: string;
  impact: string;
  confirmLabel: string;
  onConfirm: () => void;
  onCancel: () => void;
  busy?: boolean;
}) {
  return (
    <div style={{
      position: 'fixed', inset: 0, background: 'rgba(0,0,0,.6)', display: 'flex',
      alignItems: 'center', justifyContent: 'center', zIndex: 100,
    }}>
      <div className="card" style={{ width: 420, borderColor: 'var(--blocked)' }}>
        <h3 style={{ marginBottom: 12, color: 'var(--white)' }}>{title}</h3>
        <p className="muted" style={{ marginBottom: 20 }}>{impact}</p>
        <div style={{ display: 'flex', gap: 12, justifyContent: 'flex-end' }}>
          <button className="btn" onClick={onCancel} disabled={busy}>取消</button>
          <button className="btn btn-danger" onClick={onConfirm} disabled={busy}>
            {busy ? '执行中…' : confirmLabel}
          </button>
        </div>
      </div>
    </div>
  );
}

export function useConfirmDialog() {
  const [open, setOpen] = useState(false);
  return { open, show: () => setOpen(true), hide: () => setOpen(false) };
}
