import { useState, type FormEvent } from 'react';
import { useLocation, useNavigate, Link } from 'react-router-dom';
import { useAuth } from '../hooks/useAuth';
import { ApiError } from '../api/client';

/** /login — 账号密码登录（M2 轻量认证）。 */
export function LoginPage() {
  const { login } = useAuth();
  const navigate = useNavigate();
  const location = useLocation();
  const from = (location.state as { from?: string } | null)?.from ?? '/catalog';

  const [username, setUsername] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const onSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      await login(username.trim(), password);
      navigate(from, { replace: true });
    } catch (err) {
      setError(err instanceof ApiError && err.code === 'AUTH_INVALID_CREDENTIALS'
        ? '用户名或密码错误'
        : `登录失败：${(err as Error).message}`);
    } finally {
      setSubmitting(false);
    }
  };

  const inputStyle: React.CSSProperties = {
    width: '100%', background: 'var(--panel2)', border: '1px solid var(--border)',
    color: 'var(--text)', padding: '8px 10px', fontFamily: 'var(--mono)', fontSize: 12,
  };

  return (
    <div style={{ maxWidth: 360, margin: '12vh auto', padding: 24 }}>
      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
        <h1 style={{ fontSize: 16, letterSpacing: '.15em' }}>
          DEV SIMULATOR <span className="muted" style={{ fontSize: 10 }}>登录</span>
        </h1>
        <form onSubmit={onSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>用户名</span>
            <input style={inputStyle} value={username} autoFocus autoComplete="username"
                   onChange={(e) => setUsername(e.target.value)} />
          </label>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>密码</span>
            <input style={inputStyle} type="password" value={password} autoComplete="current-password"
                   onChange={(e) => setPassword(e.target.value)} />
          </label>
          {error && <div style={{ color: 'var(--blocked)', fontSize: 11 }}>{error}</div>}
          <button className="btn btn-primary" type="submit"
                  disabled={submitting || !username || !password}>
            {submitting ? '登录中…' : '登录'}
          </button>
        </form>
        <div className="muted" style={{ fontSize: 11, textAlign: 'center' }}>
          没有账号？<Link to="/register" style={{ color: 'var(--accent)' }}>注册</Link>
        </div>
      </div>
    </div>
  );
}
