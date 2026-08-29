import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { api } from '../api/client';
import type { QaContextInfo } from '../api/types';

/** ADR-002 D1 冻结身份声明（0 轮时完整展示；固定 banner 用短句）。 */
const IDENTITY_STATEMENT =
  '我是答疑助手：我可以帮你理解目标、分析检查结果、回顾你的操作，' +
  '但不会替你操作沙箱、修改文件或直接完成任务。';
const BANNER = '答疑助手 · 不会替你操作';

/**
 * 答疑 Tab（ADR-002 P2，RFC §15）：固定身份 banner + 消息列表 + 输入发送。
 * commandId 客户端生成（api.askQa 内 crypto.randomUUID，双击/重试幂等）；
 * stepKey 取当前选中步骤（可为空——不选步骤也能提问）。
 */
export function QaTab({ instanceId, stepKey }: { instanceId: string; stepKey: string | null }) {
  const queryClient = useQueryClient();
  const [input, setInput] = useState('');
  const [lastContext, setLastContext] = useState<QaContextInfo | null>(null);

  const session = useQuery({
    queryKey: ['qa-session', instanceId],
    queryFn: () => api.qaSession(instanceId),
  });

  const ask = useMutation({
    mutationFn: (message: string) => api.askQa(instanceId, message, stepKey ?? undefined),
    onSuccess: (turn) => {
      setInput('');
      // 可解释性标签（RFC §15）；幂等重放时 contextInfo 为 null，保留上一次
      if (turn.contextInfo) {
        setLastContext(turn.contextInfo);
      }
      queryClient.invalidateQueries({ queryKey: ['qa-session', instanceId] });
    },
  });

  const messages = session.data?.messages ?? [];
  const send = () => {
    const message = input.trim();
    if (message && !ask.isPending) {
      ask.mutate(message);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10, height: '100%' }}>
      <div className="card muted" style={{ padding: '6px 10px', fontSize: 11 }}>
        {BANNER}
      </div>

      <div style={{ flex: 1, overflow: 'auto', display: 'flex', flexDirection: 'column', gap: 8 }}>
        {messages.length === 0 && (
          <div className="card" style={{ padding: '10px 12px' }}>
            <p style={{ marginBottom: 6 }}>{IDENTITY_STATEMENT}</p>
            <p className="muted" style={{ fontSize: 11 }}>
              提问时我会参考你的任务目标、当前步骤、最近检查和操作记录。
            </p>
          </div>
        )}
        {messages.map((m, i) => (
          <div
            key={i}
            className="card"
            style={{
              padding: '8px 12px',
              alignSelf: m.role === 'user' ? 'flex-end' : 'flex-start',
              maxWidth: '92%',
              borderColor: m.role === 'assistant' ? 'var(--accent)' : 'var(--border)',
            }}
          >
            <p style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{m.content}</p>
          </div>
        ))}
        {ask.isPending && <p className="muted">答疑助手思考中…</p>}
        {ask.isError && (
          <p style={{ color: 'var(--error)' }}>
            {(ask.error as Error).message}
          </p>
        )}
        {ask.data?.status === 'FAILED' && (
          <p style={{ color: 'var(--error)' }}>本轮答疑失败，可重试。</p>
        )}
        {lastContext && messages.length > 0 && (
          <p className="muted" style={{ fontSize: 11 }}>
            已参考最近 {lastContext.activityCount} 条操作
            {lastContext.latestCheckSummary ? `、最近一次检查：${lastContext.latestCheckSummary}` : ''}
            {lastContext.truncated ? '（仅最近窗口）' : ''}
          </p>
        )}
      </div>

      <div style={{ display: 'flex', gap: 8 }}>
        <textarea
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' && !e.shiftKey) {
              e.preventDefault();
              send();
            }
          }}
          placeholder={stepKey ? `就当前步骤（${stepKey}）提问…` : '提问（未选步骤则按当前进度推断）…'}
          rows={2}
          style={{
            flex: 1, resize: 'none', background: 'var(--bg)', color: 'var(--white)',
            border: '1px solid var(--border)', borderRadius: 4, padding: 8, fontSize: 12,
          }}
        />
        <button
          className="btn btn-primary"
          disabled={!input.trim() || ask.isPending}
          onClick={send}
        >
          发送
        </button>
      </div>
    </div>
  );
}
