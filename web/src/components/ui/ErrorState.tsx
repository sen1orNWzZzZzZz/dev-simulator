import { ApiError } from '../../api/client';

interface ErrorStateProps {
  error: unknown;
  /** 提供则展示重试按钮（通常绑定 queryClient.invalidateQueries/refetch） */
  onRetry?: () => void;
}

/** FE-001 统一错误态：稳定错误码 + requestId（与后端错误包封一致，便于上报）。 */
export function ErrorState({ error, onRetry }: ErrorStateProps) {
  const apiErr = error instanceof ApiError ? error : null;
  const message = error instanceof Error ? error.message : '加载失败';
  return (
    <div className="card" role="alert" style={{ borderColor: 'var(--blocked)' }}>
      <p style={{ color: 'var(--blocked)', fontSize: 12 }}>{message}</p>
      {apiErr && (
        <p className="muted" style={{ fontSize: 10, marginTop: 4 }}>
          {apiErr.code} · requestId {apiErr.requestId}
        </p>
      )}
      {onRetry && (
        <button className="btn" style={{ marginTop: 8 }} onClick={onRetry}>重试</button>
      )}
    </div>
  );
}
