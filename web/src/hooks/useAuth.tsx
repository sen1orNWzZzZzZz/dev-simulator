import { createContext, useContext, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router-dom';
import { fetchMe, login as apiLogin, logout as apiLogout, type Role, type UserView, type WorkspaceView } from '../api/auth';
import { getTenant, getToken, setTenant } from '../api/client';
import { defaultHomeFor } from '../app/workspaceHome';

interface AuthContextValue {
  user: UserView | null;
  loading: boolean;
  /** ADR-003：当前工作空间（X-Tenant-Id 的来源）；未匹配时回退个人空间。 */
  currentTenant: WorkspaceView | null;
  switchTenant: (tenantId: string) => void;
  login: (username: string, password: string) => Promise<UserView>;
  logout: () => Promise<void>;
  hasRole: (...roles: Role[]) => boolean;
  /** 当前工作空间内的新式角色码（§18.2 映射后的 role code）。 */
  hasWorkspaceRole: (...roleCodes: string[]) => boolean;
}

const AuthContext = createContext<AuthContextValue>({
  user: null,
  loading: true,
  currentTenant: null,
  switchTenant: () => {},
  login: async () => { throw new Error('AuthProvider missing'); },
  logout: async () => {},
  hasRole: () => false,
  hasWorkspaceRole: () => false,
});

/** 会话上下文：token 存在时拉 /me 恢复会话；角色判断前后端双保险的前端半边。 */
export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const { data: user, isLoading } = useQuery({
    queryKey: ['me'],
    queryFn: fetchMe,
    enabled: !!getToken(),
    retry: false,
    staleTime: 5 * 60 * 1000,
  });

  const workspaces = user?.workspaces ?? [];
  const storedTenantId = getTenant();
  const currentTenant = workspaces.find((w) => w.tenantId === storedTenantId)
    ?? workspaces.find((w) => w.type === 'PERSONAL')
    ?? workspaces[0]
    ?? null;

  const value: AuthContextValue = {
    user: user ?? null,
    loading: !!getToken() && isLoading,
    currentTenant,
    switchTenant: (tenantId) => {
      const target = workspaces.find((w) => w.tenantId === tenantId);
      if (!target) return;
      setTenant(tenantId);
      // 租户是数据可见性的维度：先取消进行中的旧租户查询（避免迟到响应写入
      // 新租户缓存），再全量作废；最后离开可能失效的路由回到新空间默认首页。
      void queryClient.cancelQueries();
      queryClient.clear();
      navigate(defaultHomeFor(target));
    },
    login: async (username, password) => {
      const u = await apiLogin(username, password);
      queryClient.setQueryData(['me'], u);
      return u;
    },
    logout: async () => {
      await apiLogout();
      queryClient.clear();
    },
    // 过渡期双轨（ADR-003 D6）：旧全局角色 OR 当前工作空间角色码任一命中即放行；
    // 权威判定仍在后端
    hasRole: (...roles) => !!user && roles.includes(user.role),
    hasWorkspaceRole: (...roleCodes) =>
      !!currentTenant && roleCodes.some((c) => currentTenant.roleCodes.includes(c)),
  };
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export const useAuth = () => useContext(AuthContext);
