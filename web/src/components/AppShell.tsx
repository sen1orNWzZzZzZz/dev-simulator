import { Link, Outlet, useNavigate } from 'react-router-dom';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api } from '../api/client';
import { useAuth } from '../hooks/useAuth';
import { PermissionGate } from './PermissionGate';

/**
 * FE-001 应用壳（由 AppLayout 演进）：跳转主内容链接（a11y）+ 按角色/能力渲染导航
 * + 工作空间切换（切换逻辑在 useAuth.switchTenant：清缓存 + 回默认首页）+ 邀请横幅。
 */
export function AppShell() {
  const { user, hasRole, hasWorkspaceRole, currentTenant, switchTenant, logout } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  // ADR-003 P3：待接受的邀请横幅（令牌随查询返回，接受后刷新工作空间列表）
  const { data: invitations } = useQuery({
    queryKey: ['myInvitations'],
    queryFn: api.myInvitations,
  });
  const acceptMutation = useMutation({
    mutationFn: (token: string) => api.acceptInvitation(token),
    onSuccess: () => {
      queryClient.invalidateQueries({ queryKey: ['myInvitations'] });
      queryClient.invalidateQueries({ queryKey: ['me'] });
      location.reload();  // 工作空间列表在 useAuth 首载时拉取，接受后需刷新
    },
  });

  const onLogout = async () => {
    await logout();
    navigate('/login');
  };

  const linkStyle: React.CSSProperties = { color: 'var(--muted)', textDecoration: 'none', fontSize: 11, letterSpacing: '.08em' };

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <a className="skip-link" href="#main-content">跳到主内容</a>
      <nav style={{
        display: 'flex', alignItems: 'center', gap: 20, padding: '10px 24px',
        borderBottom: '1px solid var(--border)', background: 'var(--panel)', flexShrink: 0,
      }}>
        <Link to="/catalog" style={{ ...linkStyle, color: 'var(--white)', letterSpacing: '.15em' }}>
          DEV SIMULATOR
        </Link>
        <Link to="/catalog" style={linkStyle}>任务目录</Link>
        <PermissionGate roles={['TASK_AUTHOR']}>
          <Link to="/authoring/tasks" style={linkStyle}>我的任务</Link>
        </PermissionGate>
        <PermissionGate roles={['TASK_REVIEWER', 'PLATFORM_ADMIN']}>
          <Link to="/admin/review" style={linkStyle}>评审队列</Link>
        </PermissionGate>
        <PermissionGate roles={['TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN']}>
          <Link to="/admin/versions" style={linkStyle}>版本管理</Link>
        </PermissionGate>
        <PermissionGate roles={['INSTRUCTOR', 'PLATFORM_ADMIN']}>
          <Link to="/admin/instances" style={linkStyle}>实例观察</Link>
        </PermissionGate>
        <PermissionGate roles={['PLATFORM_ADMIN']}>
          <Link to="/admin/tenants" style={linkStyle}>租户管理</Link>
        </PermissionGate>
        {(hasRole('PLATFORM_ADMIN') || hasWorkspaceRole('TENANT_ADMIN', 'PERSONAL_OWNER')) && (
          <Link to="/tenant/members" style={linkStyle}>成员管理</Link>
        )}
        {(hasRole('PLATFORM_ADMIN') || hasWorkspaceRole('TENANT_ADMIN')) &&
          currentTenant?.type !== 'PERSONAL' && (
          <Link to="/tenant/org-units" style={linkStyle}>组织树</Link>
        )}
        {currentTenant && currentTenant.type !== 'PERSONAL' && (
          <>
            <Link to="/learning/assignments" style={linkStyle}>
              {currentTenant.type === 'EDUCATION' ? '我的作业' : '我的任务'}
            </Link>
            {(hasRole('PLATFORM_ADMIN') || hasWorkspaceRole('TENANT_ADMIN', 'COURSE_OWNER', 'INSTRUCTOR')) && (
              <Link to="/learning/programs" style={linkStyle}>
                {currentTenant.type === 'EDUCATION' ? '课程管理' : '培训管理'}
              </Link>
            )}
          </>
        )}
        <span style={{ flex: 1 }} />
        {(user?.workspaces.length ?? 0) > 1 && currentTenant && (
          <select
            className="btn"
            style={{ fontFamily: 'var(--mono)', fontSize: 11 }}
            title="切换工作空间"
            aria-label="切换工作空间"
            value={currentTenant.tenantId}
            onChange={(e) => switchTenant(e.target.value)}
          >
            {user!.workspaces.map((w) => (
              <option key={w.tenantId} value={w.tenantId}>{w.name}</option>
            ))}
          </select>
        )}
        <span className="muted" style={{ fontSize: 11 }}>
          {user?.displayName} · {user?.role}
        </span>
        <button className="btn" onClick={onLogout}>登出</button>
      </nav>
      {(invitations ?? []).length > 0 && (
        <div style={{
          padding: '8px 24px', fontSize: 12, display: 'flex', gap: 12, alignItems: 'center',
          background: 'var(--panel2)', borderBottom: '1px solid var(--border)', flexShrink: 0,
        }}>
          {invitations!.map((inv) => (
            <span key={inv.membershipId}>
              邀请你加入「{inv.tenantName}」（{inv.memberType}）
              <button className="btn btn-primary" style={{ marginLeft: 8 }}
                      disabled={acceptMutation.isPending}
                      onClick={() => acceptMutation.mutate(inv.inviteToken)}>
                接受
              </button>
            </span>
          ))}
        </div>
      )}
      <div id="main-content" style={{ flex: 1, overflow: 'auto' }}>
        <Outlet />
      </div>
    </div>
  );
}
