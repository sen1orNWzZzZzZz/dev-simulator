import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import type { Role } from '../api/auth';

/**
 * 路由守卫：未登录跳 /login（记住来源）；roles 非空时做前端角色校验
 * （后端 @PreAuthorize 仍是权威，这里只是体验层）。
 */
export function RequireRole({ roles, children }: { roles?: Role[]; children: ReactNode }) {
  const { user, loading, hasRole } = useAuth();
  const location = useLocation();

  if (loading) {
    return <div className="muted" style={{ padding: 32 }}>会话恢复中…</div>;
  }
  if (!user) {
    return <Navigate to="/login" state={{ from: location.pathname }} replace />;
  }
  if (roles && !hasRole(...roles)) {
    return (
      <div style={{ maxWidth: 960, margin: '0 auto', padding: 32 }}>
        <div className="card" style={{ borderColor: 'var(--blocked)' }}>
          当前角色（{user.role}）无权访问该页面。
        </div>
      </div>
    );
  }
  return <>{children}</>;
}
