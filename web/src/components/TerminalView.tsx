import { useEffect, useRef, useState } from 'react';
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { getTenant, getToken } from '../api/client';
import '@xterm/xterm/css/xterm.css';

type ConnState = 'connecting' | 'connected' | 'reconnecting' | 'locked';

/**
 * xterm.js 终端（前端文档 §3.2.4）：二进制帧优先、指数退避重连、
 * ResizeObserver 去抖 resize、实例非 RUNNING 时锁定。
 * 字节流不进入全局状态库，直接由 xterm 消费。
 */
export function TerminalView({ instanceId, active }: { instanceId: string; active: boolean }) {
  const containerRef = useRef<HTMLDivElement>(null);
  const [state, setState] = useState<ConnState>(active ? 'connecting' : 'locked');
  const stateRef = useRef(state);
  stateRef.current = state;

  useEffect(() => {
    if (!active) {
      setState('locked');
      return;
    }
    const term = new Terminal({
      fontFamily: "'JetBrains Mono', monospace",
      fontSize: 13,
      theme: { background: '#0d0d0d', foreground: '#cccccc', cursor: '#5eead4' },
      convertEol: true,
    });
    const fit = new FitAddon();
    term.loadAddon(fit);
    term.open(containerRef.current!);
    fit.fit();

    let ws: WebSocket | null = null;
    let disposed = false;
    let retryMs = 1000;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    const sendResize = () => {
      if (ws?.readyState === WebSocket.OPEN) {
        ws.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }));
      }
    };

    const connect = () => {
      if (disposed) return;
      setState(retryMs === 1000 ? 'connecting' : 'reconnecting');
      const proto = location.protocol === 'https:' ? 'wss' : 'ws';
      const token = getToken() ?? '';
      // ADR-003：WS 握手鉴权走 ?token=&tenant=（浏览器 WS 无法设头）
      const tenant = getTenant() ? `&tenant=${encodeURIComponent(getTenant()!)}` : '';
      ws = new WebSocket(`${proto}://${location.host}/ws/terminal/${instanceId}?token=${encodeURIComponent(token)}${tenant}`);
      ws.binaryType = 'arraybuffer';

      ws.onopen = () => {
        setState('connected');
        retryMs = 1000;
        sendResize();
      };
      ws.onmessage = (e) => {
        if (e.data instanceof ArrayBuffer) {
          term.write(new Uint8Array(e.data));
        }
      };
      ws.onclose = () => {
        if (disposed) return;
        setState('reconnecting');
        retryTimer = setTimeout(connect, retryMs);
        retryMs = Math.min(retryMs * 2, 30000); // 1s/2s/4s …上限 30s
      };
    };

    term.onData((data) => {
      if (ws?.readyState === WebSocket.OPEN) {
        ws.send(new TextEncoder().encode(data));
      }
    });

    let resizeTimer: ReturnType<typeof setTimeout> | undefined;
    const observer = new ResizeObserver(() => {
      clearTimeout(resizeTimer);
      resizeTimer = setTimeout(() => {
        fit.fit();
        sendResize();
      }, 100); // 去抖 100ms
    });
    observer.observe(containerRef.current!);

    connect();

    return () => {
      disposed = true;
      clearTimeout(retryTimer);
      clearTimeout(resizeTimer);
      observer.disconnect();
      ws?.close();
      term.dispose();
    };
  }, [instanceId, active]);

  return (
    <div style={{ position: 'relative', height: '100%' }}>
      <div ref={containerRef} style={{ height: '100%', padding: 4 }} />
      {state !== 'connected' && (
        <div style={{
          position: 'absolute', inset: 0, display: 'flex', alignItems: 'center',
          justifyContent: 'center', background: 'rgba(13,13,13,.75)', color: 'var(--muted)',
        }}>
          {state === 'locked' ? '终端不可用：实例未在运行' : '连接已断开，正在重连…'}
        </div>
      )}
    </div>
  );
}
