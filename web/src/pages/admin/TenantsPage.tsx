import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, type TenantView } from '../../api/client';

/**
 * /admin/tenants — 平台级租户管理（ADR-003 P4，仅 PLATFORM_ADMIN）。
 * 列表 + 创建租户 + 能力开关（个人/隔离租户的能力不可改，后端会拒）。
 */
export function TenantsPage() {
  const queryClient = useQueryClient();
  const { data: tenants, isLoading, error } = useQuery({ queryKey: ['adminTenants'], queryFn: api.adminTenants });

  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [type, setType] = useState('EDUCATION');
  const [formError, setFormError] = useState<string | null>(null);

  const createMutation = useMutation({
    mutationFn: () => api.adminCreateTenant({ code: code.trim(), name: name.trim(), type }),
    onSuccess: () => {
      setCode(''); setName(''); setFormError(null);
      queryClient.invalidateQueries({ queryKey: ['adminTenants'] });
    },
    onError: (e) => setFormError(e.message),
  });

  const onSubmit = (e: FormEvent) => {
    e.preventDefault();
    createMutation.mutate();
  };

  const inputStyle: React.CSSProperties = {
    background: 'var(--panel2)', border: '1px solid var(--border)',
    color: 'var(--text)', padding: '6px 10px', fontFamily: 'var(--mono)', fontSize: 12,
  };

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <h1 style={{ fontSize: 15, letterSpacing: '.12em' }}>租户管理</h1>

      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div className="muted" style={{ fontSize: 11 }}>创建租户（EDUCATION / ENTERPRISE 自动附带默认能力集）</div>
        <form onSubmit={onSubmit} style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
          <input style={inputStyle} placeholder="code（唯一标识）" value={code}
                 onChange={(e) => setCode(e.target.value)} />
          <input style={inputStyle} placeholder="名称" value={name}
                 onChange={(e) => setName(e.target.value)} />
          <select style={inputStyle} value={type} onChange={(e) => setType(e.target.value)}>
            <option value="EDUCATION">EDUCATION</option>
            <option value="ENTERPRISE">ENTERPRISE</option>
          </select>
          <button className="btn btn-primary" type="submit"
                  disabled={createMutation.isPending || !code.trim() || !name.trim()}>
            创建
          </button>
        </form>
        {formError && <div style={{ color: 'var(--blocked)', fontSize: 11 }}>{formError}</div>}
      </div>

      <div className="card">
        {isLoading && <div className="muted" style={{ fontSize: 12 }}>加载中…</div>}
        {error && <div style={{ color: 'var(--blocked)', fontSize: 12 }}>{(error as Error).message}</div>}
        {tenants && (
          <table style={{ width: '100%', borderCollapse: 'collapse', fontSize: 12 }}>
            <thead>
              <tr className="muted" style={{ textAlign: 'left', fontSize: 10, letterSpacing: '.1em' }}>
                <th style={{ padding: '6px 8px' }}>CODE</th>
                <th style={{ padding: '6px 8px' }}>名称</th>
                <th style={{ padding: '6px 8px' }}>类型</th>
                <th style={{ padding: '6px 8px' }}>状态</th>
              </tr>
            </thead>
            <tbody>
              {tenants.map((t: TenantView) => (
                <tr key={t.tenantId} style={{ borderTop: '1px solid var(--border)' }}>
                  <td style={{ padding: '6px 8px', fontFamily: 'var(--mono)' }}>{t.code}</td>
                  <td style={{ padding: '6px 8px' }}>{t.name}</td>
                  <td style={{ padding: '6px 8px' }}>{t.type}</td>
                  <td style={{ padding: '6px 8px', color: t.status === 'ACTIVE' ? 'var(--pass)' : 'var(--blocked)' }}>
                    {t.status}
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
