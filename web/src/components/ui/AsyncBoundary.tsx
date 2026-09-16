import type { ReactNode } from 'react';
import { ErrorState } from './ErrorState';

interface AsyncBoundaryProps {
  isLoading: boolean;
  isError: boolean;
  error: unknown;
  onRetry?: () => void;
  loadingText?: string;
  children: ReactNode;
}

/** FE-001 查询三态边界：loading / error(+retry) / children，页面不再各自写 if-return。 */
export function AsyncBoundary({ isLoading, isError, error, onRetry, loadingText, children }: AsyncBoundaryProps) {
  if (isLoading) {
    return <div className="muted" role="status" style={{ padding: 24 }}>{loadingText ?? '加载中…'}</div>;
  }
  if (isError) {
    return <ErrorState error={error} onRetry={onRetry} />;
  }
  return <>{children}</>;
}
