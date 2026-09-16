import { QueryClient } from '@tanstack/react-query';

/** FE-001 单例 QueryClient（router/lazy 模块外也可引用，如 401 后清缓存）。 */
export const queryClient = new QueryClient({
  defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
});
