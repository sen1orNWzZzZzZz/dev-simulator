import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect } from 'react';
import { getToken } from '../api/client';
import type { TaskEvent } from '../api/types';

/**
 * /ws/task-events/{instanceId} 订阅：事件驱动缓存失效/局部更新（前端文档 §4.2）。
 * 断线重连后主动拉取一次实例聚合视图对账。
 */
export function useTaskEvents(instanceId: string | undefined) {
  const queryClient = useQueryClient();

  useEffect(() => {
    if (!instanceId) return;
    let ws: WebSocket | null = null;
    let closedByUs = false;
    let retryMs = 1000;
    let retryTimer: ReturnType<typeof setTimeout> | undefined;

    const reconcile = () =>
      queryClient.invalidateQueries({ queryKey: ['instance', instanceId] });

    const connect = () => {
      const proto = location.protocol === 'https:' ? 'wss' : 'ws';
      const token = getToken() ?? '';
      ws = new WebSocket(`${proto}://${location.host}/ws/task-events/${instanceId}?token=${encodeURIComponent(token)}`);
      ws.onopen = () => {
        retryMs = 1000;
        reconcile(); // 重连对账：不依赖 WS 期间的漏事件
      };
      ws.onmessage = (e) => {
        try {
          const event = JSON.parse(e.data) as TaskEvent;
          if (event.type === 'check-result') {
            const stepId = event.payload.stepId as string | undefined;
            if (stepId) {
              queryClient.invalidateQueries({ queryKey: ['checks', instanceId, stepId] });
            }
          }
          // 所有事件都使聚合视图失效（服务端状态为权威）
          reconcile();
        } catch {
          /* 忽略无法解析的帧 */
        }
      };
      ws.onclose = () => {
        if (closedByUs) return;
        retryTimer = setTimeout(connect, retryMs);
        retryMs = Math.min(retryMs * 2, 30000);
      };
    };
    connect();

    return () => {
      closedByUs = true;
      if (retryTimer) clearTimeout(retryTimer);
      ws?.close();
    };
  }, [instanceId, queryClient]);
}
