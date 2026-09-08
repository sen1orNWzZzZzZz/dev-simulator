import { createContext, useContext, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMe, login as apiLogin, logout as apiLogout, type Role, type UserView, type WorkspaceView } from '../api/auth';
import { getTenant, getToken, setTenant } from '../api/client';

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
      if (!workspaces.some((w) => w.tenantId === tenantId)) return;
      setTenant(tenantId);
      // 租户是数据可见性的维度：切换后全部缓存作废重新拉取
      queryClient.clear();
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
