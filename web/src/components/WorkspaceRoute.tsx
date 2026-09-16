import type { ReactNode } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import { defaultHomeFor, requiresOrgWorkspace } from '../app/workspaceHome';

/**
 * FE-001 工作空间路由守卫：个人空间访问组织专属路由（教学/组织树/成员）
 * 时重定向到当前工作空间默认首页——切换工作空间后滞留在失效路由的问题由此兜底。
 * 权限细节仍由后端判定，这里只做工作空间类型级别的路由合法性。
 */
export function WorkspaceRoute({ children }: { children: ReactNode }) {
  const { currentTenant } = useAuth();
  const location = useLocation();

  if (currentTenant?.type === 'PERSONAL' && requiresOrgWorkspace(location.pathname)) {
    return <Navigate to={defaultHomeFor(currentTenant)} replace />;
  }
  return <>{children}</>;
}
