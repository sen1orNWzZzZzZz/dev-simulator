import type { ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useAuth } from '../hooks/useAuth';
import { api } from '../api/client';
import type { Role } from '../api/auth';

interface PermissionGateProps {
  /** 旧全局角色（过渡期双轨，逐步由 workspaceRoles 替代） */
  roles?: Role[];
  /** 当前工作空间角色码（§18.2） */
  workspaceRoles?: string[];
  /** 租户能力开关（后端权威校验的展示层镜像，经 /api/tenants/current 获取） */
  capabilities?: string[];
  /** 不满足时的替代渲染；缺省渲染 null */
  fallback?: ReactNode;
  children: ReactNode;
}

/**
 * FE-001 权限渲染门：三组条件按"声明了就必须满足"求与（组内求或）。
 * 仅控制可见性——后端应用服务仍是权威校验点。
 */
export function PermissionGate({ roles, workspaceRoles, capabilities, fallback, children }: PermissionGateProps) {
  const { user, hasRole, hasWorkspaceRole, currentTenant } = useAuth();
  const needCapabilities = !!capabilities && capabilities.length > 0;
  const tenantView = useQuery({
    queryKey: ['tenants-current', currentTenant?.tenantId],
    queryFn: api.tenantsCurrent,
    enabled: needCapabilities && !!currentTenant,
    staleTime: 5 * 60 * 1000,
  });

  if (!user) {
    return <>{fallback ?? null}</>;
  }
  if (roles && roles.length > 0 && !hasRole(...roles)) {
    return <>{fallback ?? null}</>;
  }
  if (workspaceRoles && workspaceRoles.length > 0 && !hasWorkspaceRole(...workspaceRoles)) {
    return <>{fallback ?? null}</>;
  }
  if (needCapabilities) {
    // 能力清单未加载完成时保守隐藏（避免闪烁出无权限入口）
    const granted = new Set(tenantView.data?.capabilities ?? []);
    if (!capabilities!.some((c) => granted.has(c))) {
      return <>{fallback ?? null}</>;
    }
  }
  return <>{children}</>;
}
