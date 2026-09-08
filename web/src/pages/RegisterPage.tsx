import { useState, type FormEvent } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import { useQueryClient } from '@tanstack/react-query';
import { register } from '../api/auth';
import { ApiError } from '../api/client';

/** /register — 开放注册（ADR-003 P4）：注册即建个人空间并直接登录。 */
export function RegisterPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();

  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [password2, setPassword2] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const onSubmit = async (e: FormEvent) => {
    e.preventDefault();
    if (password !== password2) {
      setError('两次输入的密码不一致');
      return;
    }
    setSubmitting(true);
    setError(null);
    try {
      const user = await register(username.trim(), password, displayName.trim(), email.trim());
      queryClient.setQueryData(['me'], user);
      navigate('/catalog', { replace: true });
    } catch (err) {
      if (err instanceof ApiError) {
        setError(err.code === 'AUTH_USERNAME_TAKEN' ? '用户名已被占用'
          : err.code === 'AUTH_EMAIL_TAKEN' ? '邮箱已注册'
          : err.code === 'AUTH_PASSWORD_WEAK' ? '密码至少 8 位'
          : `注册失败：${err.message}`);
      } else {
        setError(`注册失败：${(err as Error).message}`);
      }
    } finally {
      setSubmitting(false);
    }
  };

  const inputStyle: React.CSSProperties = {
    width: '100%', background: 'var(--panel2)', border: '1px solid var(--border)',
    color: 'var(--text)', padding: '8px 10px', fontFamily: 'var(--mono)', fontSize: 12,
  };

  return (
    <div style={{ maxWidth: 360, margin: '8vh auto', padding: 24 }}>
      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
        <h1 style={{ fontSize: 16, letterSpacing: '.15em' }}>
          DEV SIMULATOR <span className="muted" style={{ fontSize: 10 }}>注册</span>
        </h1>
        <form onSubmit={onSubmit} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>用户名</span>
            <input style={inputStyle} value={username} autoFocus autoComplete="username"
                   onChange={(e) => setUsername(e.target.value)} />
          </label>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>显示名</span>
            <input style={inputStyle} value={displayName} autoComplete="nickname"
                   onChange={(e) => setDisplayName(e.target.value)} />
          </label>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>邮箱（可选）</span>
            <input style={inputStyle} type="email" value={email} autoComplete="email"
                   onChange={(e) => setEmail(e.target.value)} />
          </label>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>密码（至少 8 位）</span>
            <input style={inputStyle} type="password" value={password} autoComplete="new-password"
                   onChange={(e) => setPassword(e.target.value)} />
          </label>
          <label style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            <span className="muted" style={{ fontSize: 10 }}>确认密码</span>
            <input style={inputStyle} type="password" value={password2} autoComplete="new-password"
                   onChange={(e) => setPassword2(e.target.value)} />
          </label>
          {error && <div style={{ color: 'var(--blocked)', fontSize: 11 }}>{error}</div>}
          <button className="btn btn-primary" type="submit"
                  disabled={submitting || !username || !password || !password2}>
            {submitting ? '注册中…' : '注册'}
          </button>
        </form>
        <div className="muted" style={{ fontSize: 11, textAlign: 'center' }}>
          已有账号？<Link to="/login" style={{ color: 'var(--accent)' }}>直接登录</Link>
        </div>
      </div>
    </div>
  );
}
