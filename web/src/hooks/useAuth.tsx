import { createContext, useContext, type ReactNode } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchMe, login as apiLogin, logout as apiLogout, type Role, type UserView } from '../api/auth';
import { getToken } from '../api/client';

interface AuthContextValue {
  user: UserView | null;
  loading: boolean;
  login: (username: string, password: string) => Promise<UserView>;
  logout: () => Promise<void>;
  hasRole: (...roles: Role[]) => boolean;
}

const AuthContext = createContext<AuthContextValue>({
  user: null,
  loading: true,
  login: async () => { throw new Error('AuthProvider missing'); },
  logout: async () => {},
  hasRole: () => false,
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

  const value: AuthContextValue = {
    user: user ?? null,
    loading: !!getToken() && isLoading,
    login: async (username, password) => {
      const u = await apiLogin(username, password);
      queryClient.setQueryData(['me'], u);
      return u;
    },
    logout: async () => {
      await apiLogout();
      queryClient.clear();
    },
    hasRole: (...roles) => !!user && roles.includes(user.role),
  };
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export const useAuth = () => useContext(AuthContext);
