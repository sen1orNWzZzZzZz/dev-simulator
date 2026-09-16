import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useRef, useState } from 'react';
import { api, ApiError } from '../api/client';
import type { QaContextInfo, QaStreamEvent, QaTurnAccepted } from '../api/types';
import { appendStreamToken } from '../utils/qaStream';

/** ADR-002 D1 冻结身份声明（0 轮时完整展示；固定 banner 用短句）。 */
const IDENTITY_STATEMENT =
  '我是答疑助手：我可以帮你理解目标、分析检查结果、回顾你的操作，' +
  '但不会替你操作沙箱、修改文件或直接完成任务。';
const BANNER = '答疑助手 · 不会替你操作';

interface PendingTurn {
  turnId: string;
  text: string;
  tools: string[];
  failed?: string;
}

/**
 * 答疑 Tab（ADR-002 P3，RFC §15）：POST → 202 → EventSource 流式渲染
 * （token 追加到 pending 气泡、tool-summary 徽标、终态收尾）；流式中可取消；
 * 409 用 details.turnId 重挂进行中轮次；available===false 隐藏输入（§17）。
 * commandId 客户端生成（api.askQa 内 crypto.randomUUID，双击/重试幂等）。
 */
export function QaTab({ instanceId, stepKey }: { instanceId: string; stepKey: string | null }) {
  const queryClient = useQueryClient();
  const [input, setInput] = useState('');
  const [lastContext, setLastContext] = useState<QaContextInfo | null>(null);
  const [pending, setPending] = useState<PendingTurn | null>(null);
  const [streamError, setStreamError] = useState<string | null>(null);
  const sourceRef = useRef<EventSource | null>(null);

  const session = useQuery({
    queryKey: ['qa-session', instanceId],
    queryFn: () => api.qaSession(instanceId),
  });

  const closeStream = () => {
    sourceRef.current?.close();
    sourceRef.current = null;
  };
  useEffect(() => closeStream, []); // 卸载时断开 SSE

  const invalidate = () => queryClient.invalidateQueries({ queryKey: ['qa-session', instanceId] });

  /** 挂接（或 409 重挂）某轮次的 SSE 流；浏览器断线自带 Last-Event-ID 续传。 */
  const attach = (accepted: QaTurnAccepted) => {
    closeStream();
    setStreamError(null);
    setPending({ turnId: accepted.turnId, text: '', tools: [] });
    const source = new EventSource(api.qaEventsUrl(accepted.streamUrl));
    sourceRef.current = source;
    const on = <K extends QaStreamEvent['type']>(
      type: K,
      fn: (e: Extract<QaStreamEvent, { type: K }>) => void,
    ) => source.addEventListener(type, (ev) => fn(JSON.parse((ev as MessageEvent).data)));

    on('started', (e) => setLastContext(e.contextInfo));
    on('token', (e) =>
      setPending((p) => (p ? { ...p, text: appendStreamToken(p.text, e.text) } : p)));
    on('tool-summary', (e) =>
      setPending((p) => (p ? { ...p, tools: [...p.tools, `${e.tool}(${e.decision})`] } : p)));
    on('completed', () => {
      closeStream();
      setPending(null);
      invalidate();
    });
    on('failed', (e) => {
      closeStream();
      setPending(null);
      setStreamError(`本轮答疑失败（${e.errorCode}），可重试。`);
      invalidate();
    });
    on('cancelled', () => {
      closeStream();
      setPending(null);
      invalidate();
    });
    source.onerror = () => {
      if (source.readyState === EventSource.CLOSED) {
        closeStream();
        setPending(null);
        setStreamError('事件流连接中断，请刷新会话查看结果。');
        invalidate();
      }
      // CONNECTING：浏览器自动带 Last-Event-ID 重连，不干预
    };
  };

  const ask = useMutation({
    mutationFn: (message: string) => api.askQa(instanceId, message, stepKey ?? undefined),
    onSuccess: (outcome) => {
      setInput('');
      if (outcome.kind === 'replayed') {
        invalidate(); // 200 幂等重放：直接刷新历史
      } else {
        attach(outcome.accepted);
      }
    },
    onError: (error) => {
      // 409：上一条仍进行中——用 details.turnId 重挂其事件流
      if (error instanceof ApiError && error.code === 'QA_TURN_IN_PROGRESS') {
        const turnId = (error.details as { turnId?: string } | undefined)?.turnId;
        if (turnId) {
          attach({
            qaSessionId: session.data?.sessionId ?? '',
            turnId,
            streamUrl: `/api/task-instances/${instanceId}/qa/turns/${turnId}/events`,
          });
        }
      }
    },
  });

  const cancel = useMutation({
    mutationFn: () => api.cancelQa(instanceId, pending!.turnId),
    // 终态由 SSE cancelled 事件收尾；这里失败也只提示，不阻塞界面
  });

  const messages = session.data?.messages ?? [];
  const available = session.data?.available !== false;
  const busy = ask.isPending || pending !== null;
  const send = () => {
    const message = input.trim();
    if (message && !busy) {
      ask.mutate(message);
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 10, height: '100%' }}>
      <div className="card muted" style={{ padding: '6px 10px', fontSize: 11 }}>
        {BANNER}
      </div>

      <div style={{ flex: 1, overflow: 'auto', display: 'flex', flexDirection: 'column', gap: 8 }}>
        {messages.length === 0 && !pending && (
          <div className="card" style={{ padding: '10px 12px' }}>
            <p style={{ marginBottom: 6 }}>{IDENTITY_STATEMENT}</p>
            <p className="muted" style={{ fontSize: 11 }}>
              提问时我会参考你的任务目标、当前步骤、最近检查和操作记录。
            </p>
          </div>
        )}
        {messages.map((m, i) => (
          <div
            key={`${m.role}-${m.at}-${i}`}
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
        {pending && (
          <div
            className="card"
            style={{ padding: '8px 12px', alignSelf: 'flex-start', maxWidth: '92%', borderColor: 'var(--accent)' }}
          >
            {pending.text
              ? <p style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{pending.text}</p>
              : <p className="muted" style={{ fontSize: 12 }}>答疑助手思考中…</p>}
            {pending.tools.length > 0 && (
              <p className="muted" style={{ fontSize: 11, marginTop: 4 }}>
                已调用只读工具：{pending.tools.join('、')}
              </p>
            )}
          </div>
        )}
        {(ask.isError || streamError) && (
          <p style={{ color: 'var(--error)' }}>
            {streamError ?? (ask.error as Error).message}
          </p>
        )}
        {lastContext && (messages.length > 0 || pending) && (
          <p className="muted" style={{ fontSize: 11 }}>
            已参考最近 {lastContext.activityCount} 条操作
            {lastContext.latestCheckSummary ? `、最近一次检查：${lastContext.latestCheckSummary}` : ''}
            {lastContext.truncated ? '（仅最近窗口）' : ''}
          </p>
        )}
      </div>

      {!available && (
        <p className="muted" style={{ fontSize: 11 }}>
          答疑服务暂不可用（可查看历史记录），请稍后再试。
        </p>
      )}
      {available && (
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
            disabled={busy}
            style={{
              flex: 1, resize: 'none', background: 'var(--bg)', color: 'var(--white)',
              border: '1px solid var(--border)', borderRadius: 4, padding: 8, fontSize: 12,
            }}
          />
          {pending ? (
            <button
              className="btn"
              disabled={cancel.isPending}
              onClick={() => cancel.mutate()}
            >
              取消
            </button>
          ) : (
            <button
              className="btn btn-primary"
              disabled={!input.trim() || busy}
              onClick={send}
            >
              发送
            </button>
          )}
        </div>
      )}
    </div>
  );
}
