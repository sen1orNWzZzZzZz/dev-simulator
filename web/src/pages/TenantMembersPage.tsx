import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, type MemberView } from '../api/client';
import { useAuth } from '../hooks/useAuth';

/**
 * /tenant/members — 当前工作空间的成员管理（ADR-003 §11.1）。
 * 需要 MEMBER_MANAGE 权限（后端 PermissionService 权威校验，这里只是体验层）。
 */
export function TenantMembersPage() {
  const queryClient = useQueryClient();
  const { currentTenant } = useAuth();
  const { data: members, isLoading, error } = useQuery({
    queryKey: ['tenantMembers', currentTenant?.tenantId],
    queryFn: api.tenantMembers,
  });

  const [username, setUsername] = useState('');
  const [displayName, setDisplayName] = useState('');
  const [password, setPassword] = useState('');
  const [roleCode, setRoleCode] = useState('LEARNER');
  const [formError, setFormError] = useState<string | null>(null);

  const invalidate = () =>
    queryClient.invalidateQueries({ queryKey: ['tenantMembers', currentTenant?.tenantId] });

  const addMutation = useMutation({
    mutationFn: () => api.addTenantMember({
      username: username.trim(),
      displayName: displayName.trim() || undefined,
      password: password || undefined,
      memberType: currentTenant?.type === 'EDUCATION' ? 'STUDENT' : 'EMPLOYEE',
      roleCodes: [roleCode],
    }),
    onSuccess: () => {
      setUsername(''); setDisplayName(''); setPassword(''); setFormError(null);
      invalidate();
    },
    onError: (e) => setFormError(e.message),
  });

  const statusMutation = useMutation({
    mutationFn: ({ membershipId, status }: { membershipId: string; status: string }) =>
      api.updateTenantMember(membershipId, status),
    onSuccess: invalidate,
  });

  const onSubmit = (e: FormEvent) => {
    e.preventDefault();
    addMutation.mutate();
  };

  const inputStyle: React.CSSProperties = {
    background: 'var(--panel2)', border: '1px solid var(--border)',
    color: 'var(--text)', padding: '6px 10px', fontFamily: 'var(--mono)', fontSize: 12,
  };

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <h1 style={{ fontSize: 15, letterSpacing: '.12em' }}>
        成员管理 <span className="muted" style={{ fontSize: 11 }}>{currentTenant?.name}</span>
      </h1>

      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div className="muted" style={{ fontSize: 11 }}>
          添加成员（用户名不存在时自动创建账号，需提供初始密码 ≥8 位）
        </div>
        <form onSubmit={onSubmit} style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
          <input style={inputStyle} placeholder="用户名" value={username}
                 onChange={(e) => setUsername(e.target.value)} />
          <input style={inputStyle} placeholder="显示名（可选）" value={displayName}
                 onChange={(e) => setDisplayName(e.target.value)} />
          <input style={inputStyle} type="password" placeholder="初始密码（新用户必填）" value={password}
                 onChange={(e) => setPassword(e.target.value)} />
          <select style={inputStyle} value={roleCode} onChange={(e) => setRoleCode(e.target.value)}>
            <option value="LEARNER">LEARNER</option>
            <option value="INSTRUCTOR">INSTRUCTOR</option>
            <option value="TASK_AUTHOR">TASK_AUTHOR</option>
            <option value="TASK_REVIEWER">TASK_REVIEWER</option>
            <option value="TENANT_ADMIN">TENANT_ADMIN</option>
          </select>
          <button className="btn btn-primary" type="submit"
                  disabled={addMutation.isPending || !username.trim()}>
            添加
          </button>
        </form>
        {formError && <div style={{ color: 'var(--blocked)', fontSize: 11 }}>{formError}</div>}
      </div>

      <div className="card">
        {isLoading && <div className="muted" style={{ fontSize: 12 }}>加载中…</div>}
        {error && <div style={{ color: 'var(--blocked)', fontSize: 12 }}>{(error as Error).message}</div>}
        {members && (
          <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
            <thead>
              <tr className="muted" style={{ textAlign: 'left', fontSize: 10, letterSpacing: '.1em' }}>
                <th style={{ padding: '6px 8px' }}>用户名</th>
                <th style={{ padding: '6px 8px' }}>显示名</th>
                <th style={{ padding: '6px 8px' }}>角色</th>
                <th style={{ padding: '6px 8px' }}>状态</th>
                <th style={{ padding: '6px 8px' }} />
              </tr>
            </thead>
            <tbody>
              {members.map((m: MemberView) => (
                <tr key={m.membershipId} style={{ borderTop: '1px solid var(--border)' }}>
                  <td style={{ padding: '6px 8px', fontFamily: 'var(--mono)' }}>{m.username}</td>
                  <td style={{ padding: '6px 8px' }}>{m.displayName}</td>
                  <td style={{ padding: '6px 8px', fontFamily: 'var(--mono)', fontSize: 11 }}>
                    {m.roleCodes.join(', ')}
                  </td>
                  <td style={{ padding: '6px 8px', color: m.status === 'ACTIVE' ? 'var(--pass)' : 'var(--blocked)' }}>
                    {m.status}
                  </td>
                  <td style={{ padding: '6px 8px', textAlign: 'right' }}>
                    {m.status === 'ACTIVE' ? (
                      <button className="btn" disabled={statusMutation.isPending}
                              onClick={() => statusMutation.mutate({ membershipId: m.membershipId, status: 'SUSPENDED' })}>
                        停用
                      </button>
                    ) : (
                      <button className="btn" disabled={statusMutation.isPending}
                              onClick={() => statusMutation.mutate({ membershipId: m.membershipId, status: 'ACTIVE' })}>
                        启用
                      </button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </div>
    </div>
  );
}
