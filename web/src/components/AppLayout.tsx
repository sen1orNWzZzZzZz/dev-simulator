import { Link, Outlet, useNavigate } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';

/** 全局壳：按角色渲染导航 + 当前用户/登出。 */
export function AppLayout() {
  const { user, hasRole, logout } = useAuth();
  const navigate = useNavigate();

  const onLogout = async () => {
    await logout();
    navigate('/login');
  };

  const linkStyle: React.CSSProperties = { color: 'var(--muted)', textDecoration: 'none', fontSize: 11, letterSpacing: '.08em' };

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column' }}>
      <nav style={{
        display: 'flex', alignItems: 'center', gap: 20, padding: '10px 24px',
        borderBottom: '1px solid var(--border)', background: 'var(--panel)', flexShrink: 0,
      }}>
        <Link to="/catalog" style={{ ...linkStyle, color: 'var(--white)', letterSpacing: '.15em' }}>
          DEV SIMULATOR
        </Link>
        <Link to="/catalog" style={linkStyle}>任务目录</Link>
        {hasRole('TASK_AUTHOR') && <Link to="/authoring/tasks" style={linkStyle}>我的任务</Link>}
        {hasRole('TASK_REVIEWER', 'PLATFORM_ADMIN') && (
          <Link to="/admin/review" style={linkStyle}>评审队列</Link>
        )}
        {hasRole('TASK_AUTHOR', 'TASK_REVIEWER', 'PLATFORM_ADMIN') && (
          <Link to="/admin/versions" style={linkStyle}>版本管理</Link>
        )}
        {hasRole('INSTRUCTOR', 'PLATFORM_ADMIN') && (
          <Link to="/admin/instances" style={linkStyle}>实例观察</Link>
        )}
        <span style={{ flex: 1 }} />
        <span className="muted" style={{ fontSize: 11 }}>
          {user?.displayName} · {user?.role}
        </span>
        <button className="btn" onClick={onLogout}>登出</button>
      </nav>
      <div style={{ flex: 1, overflow: 'auto' }}>
        <Outlet />
      </div>
    </div>
  );
}
