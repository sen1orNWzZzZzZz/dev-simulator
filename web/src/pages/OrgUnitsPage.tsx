import { useMemo, useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, type OrgUnitView } from '../api/client';
import { useAuth } from '../hooks/useAuth';

/**
 * /tenant/org-units — 当前工作空间的组织树管理（ADR-003 P3 / 设计文档 §5.5）。
 * 企业/学校复用；写操作需要 ORG_MANAGE 权限（后端 PermissionService 权威校验）。
 */
export function OrgUnitsPage() {
  const queryClient = useQueryClient();
  const { currentTenant } = useAuth();
  const { data: units, isLoading, error } = useQuery({
    queryKey: ['orgUnits', currentTenant?.tenantId],
    queryFn: api.orgUnits,
  });

  const [type, setType] = useState('DEPARTMENT');
  const [code, setCode] = useState('');
  const [name, setName] = useState('');
  const [parentId, setParentId] = useState('');
  const [formError, setFormError] = useState<string | null>(null);

  const invalidate = () =>
    queryClient.invalidateQueries({ queryKey: ['orgUnits', currentTenant?.tenantId] });

  const createMutation = useMutation({
    mutationFn: () => api.createOrgUnit({
      type, code: code.trim(), name: name.trim(), parentId: parentId || undefined,
    }),
    onSuccess: () => {
      setCode(''); setName(''); setParentId(''); setFormError(null);
      invalidate();
    },
    onError: (e) => setFormError((e as Error).message),
  });

  const statusMutation = useMutation({
    mutationFn: ({ unitId, status }: { unitId: string; status: string }) =>
      api.updateOrgUnit(unitId, { status }),
    onSuccess: invalidate,
  });

  /** 平铺列表 → 带缩进深度的树序（path 已按字典序排好，深度由 path 段数得出）。 */
  const rows = useMemo(() => (units ?? []).map((u) => ({
    ...u,
    depth: u.path.split('/').length - 1,
  })), [units]);

  const isEducation = currentTenant?.type === 'EDUCATION';
  const typeOptions = isEducation
    ? ['SCHOOL', 'CAMPUS', 'COLLEGE', 'DEPARTMENT', 'MAJOR', 'ADMINISTRATIVE_CLASS', 'LAB_CENTER']
    : ['COMPANY', 'DIVISION', 'DEPARTMENT', 'TEAM', 'PROJECT_GROUP'];

  const inputStyle: React.CSSProperties = {
    background: 'var(--panel2)', border: '1px solid var(--border)',
    color: 'var(--text)', padding: '6px 10px', fontFamily: 'var(--mono)', fontSize: 12,
  };

  const onSubmit = (e: FormEvent) => {
    e.preventDefault();
    createMutation.mutate();
  };

  return (
    <div style={{ maxWidth: 960, margin: '0 auto', padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <h1 style={{ fontSize: 15, letterSpacing: '.12em' }}>
        组织树 <span className="muted" style={{ fontSize: 11 }}>{currentTenant?.name}</span>
      </h1>

      <div className="card" style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div className="muted" style={{ fontSize: 11 }}>新建节点（path 由后端按父节点物化）</div>
        <form onSubmit={onSubmit} style={{ display: 'flex', gap: 8, alignItems: 'center', flexWrap: 'wrap' }}>
          <select style={inputStyle} value={type} onChange={(e) => setType(e.target.value)}>
            {typeOptions.map((t) => <option key={t} value={t}>{t}</option>)}
          </select>
          <input style={inputStyle} placeholder="编码（租户内唯一）" value={code}
                 onChange={(e) => setCode(e.target.value)} />
          <input style={inputStyle} placeholder="名称" value={name}
                 onChange={(e) => setName(e.target.value)} />
          <select style={inputStyle} value={parentId} onChange={(e) => setParentId(e.target.value)}>
            <option value="">（根节点）</option>
            {rows.filter((u) => u.status === 'ACTIVE').map((u) => (
              <option key={u.id} value={u.id}>{'　'.repeat(u.depth)}{u.name}</option>
            ))}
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
        {rows.length === 0 && !isLoading && !error && (
          <div className="muted" style={{ fontSize: 12 }}>尚无组织节点</div>
        )}
        {rows.map((u: OrgUnitView & { depth: number }) => (
          <div key={u.id}
               style={{
                 display: 'flex', alignItems: 'center', gap: 10, padding: '7px 8px',
                 borderTop: '1px solid var(--border)', fontSize: 12,
               }}>
            <span style={{ paddingLeft: u.depth * 20, fontFamily: 'var(--mono)' }}>
              {u.name}
              <span className="muted" style={{ marginLeft: 8, fontSize: 10 }}>{u.path}</span>
            </span>
            <span className="muted" style={{ fontSize: 10 }}>{u.type}</span>
            <span style={{
              marginLeft: 'auto', fontSize: 10,
              color: u.status === 'ACTIVE' ? 'var(--pass)' : 'var(--blocked)',
            }}>
              {u.status}
            </span>
            <button className="btn" disabled={statusMutation.isPending}
                    onClick={() => statusMutation.mutate({
                      unitId: u.id, status: u.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE',
                    })}>
              {u.status === 'ACTIVE' ? '停用' : '启用'}
            </button>
          </div>
        ))}
      </div>
    </div>
  );
}
