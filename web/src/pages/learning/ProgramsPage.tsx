import { useState, type FormEvent } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { api, type AssignmentView } from '../../api/client';
import { useAuth } from '../../hooks/useAuth';

/** §7 术语：数据库与服务层通用模型，前端按租户类型展示。 */
export function useLearningTerms() {
  const { currentTenant } = useAuth();
  const edu = currentTenant?.type === 'EDUCATION';
  return {
    program: edu ? '课程' : '培训项目',
    offering: edu ? '开课' : '批次',
    assignment: edu ? '实验作业' : '考核任务',
    learner: edu ? '学生' : '员工',
  };
}

const inputStyle: React.CSSProperties = {
  background: 'var(--panel2)', border: '1px solid var(--border)',
  color: 'var(--text)', padding: '6px 10px', fontFamily: 'var(--mono)', fontSize: 12,
};

/**
 * /learning/programs — 教学管理（ADR-003 P4）：课程/开课/成员/作业。
 * 写操作需 COURSE_MANAGE 或开课 staff 角色（后端权威校验）。
 */
export function ProgramsPage() {
  const queryClient = useQueryClient();
  const terms = useLearningTerms();
  const [selectedProgram, setSelectedProgram] = useState<string | null>(null);
  const [selectedOffering, setSelectedOffering] = useState<string | null>(null);
  const [programCode, setProgramCode] = useState('');
  const [programName, setProgramName] = useState('');
  const [offeringCode, setOfferingCode] = useState('');
  const [offeringName, setOfferingName] = useState('');
  const [memberUsername, setMemberUsername] = useState('');
  const [memberRole, setMemberRole] = useState('LEARNER');
  const [assignTitle, setAssignTitle] = useState('');
  const [assignRelease, setAssignRelease] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [submissionsOf, setSubmissionsOf] = useState<string | null>(null);
  const [gradeInputs, setGradeInputs] = useState<Record<string, string>>({});

  const { data: programList } = useQuery({ queryKey: ['programs'], queryFn: api.programs });
  const { data: offeringList } = useQuery({
    queryKey: ['offerings', selectedProgram],
    queryFn: () => api.offerings(selectedProgram!),
    enabled: !!selectedProgram,
  });
  const { data: memberList } = useQuery({
    queryKey: ['offeringMembers', selectedOffering],
    queryFn: () => api.offeringMembers(selectedOffering!),
    enabled: !!selectedOffering,
  });
  const { data: assignmentList } = useQuery({
    queryKey: ['assignments', selectedOffering],
    queryFn: () => api.assignments(selectedOffering!),
    enabled: !!selectedOffering,
  });
  const { data: submissionList } = useQuery({
    queryKey: ['submissions', submissionsOf],
    queryFn: () => api.submissionsOf(submissionsOf!),
    enabled: !!submissionsOf,
  });
  const { data: catalogList } = useQuery({ queryKey: ['catalog'], queryFn: api.catalog });

  const invalidateAll = () => {
    queryClient.invalidateQueries({ queryKey: ['programs'] });
    queryClient.invalidateQueries({ queryKey: ['offerings'] });
    queryClient.invalidateQueries({ queryKey: ['offeringMembers'] });
    queryClient.invalidateQueries({ queryKey: ['assignments'] });
    queryClient.invalidateQueries({ queryKey: ['submissions'] });
  };

  /** 包装写操作：成功返回 true（调用方才允许清空表单），失败展示错误并返回 false。 */
  const wrap = (fn: () => Promise<unknown>) => async (): Promise<boolean> => {
    try {
      setError(null);
      await fn();
      invalidateAll();
      return true;
    } catch (e) {
      setError((e as Error).message);
      return false;
    }
  };

  const onCreateProgram = (e: FormEvent) => {
    e.preventDefault();
    wrap(() => api.createProgram({ code: programCode.trim(), name: programName.trim() }))()
      .then((ok) => { if (ok) { setProgramCode(''); setProgramName(''); } });
  };

  return (
    <div style={{ maxWidth: 1100, margin: '0 auto', padding: 24, display: 'flex', flexDirection: 'column', gap: 16 }}>
      <h1 style={{ fontSize: 15, letterSpacing: '.12em' }}>{terms.program}管理</h1>
      {error && <div style={{ color: 'var(--blocked)', fontSize: 12 }}>{error}</div>}

      <div style={{ display: 'flex', gap: 16, alignItems: 'flex-start' }}>
        {/* 课程列 */}
        <div className="card" style={{ flex: 1, minWidth: 0 }}>
          <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>{terms.program}</div>
          <form onSubmit={onCreateProgram} style={{ display: 'flex', gap: 6, marginBottom: 10 }}>
            <input style={{ ...inputStyle, width: 110 }} placeholder="编码" value={programCode}
                   onChange={(e) => setProgramCode(e.target.value)} />
            <input style={{ ...inputStyle, flex: 1 }} placeholder="名称" value={programName}
                   onChange={(e) => setProgramName(e.target.value)} />
            <button className="btn btn-primary" type="submit"
                    disabled={!programCode.trim() || !programName.trim()}>+</button>
          </form>
          {(programList ?? []).map((p) => (
            <div key={p.id}
                 onClick={() => { setSelectedProgram(p.id); setSelectedOffering(null); setSubmissionsOf(null); }}
                 style={{
                   padding: '7px 8px', cursor: 'pointer', fontSize: 12,
                   borderTop: '1px solid var(--border)',
                   background: selectedProgram === p.id ? 'var(--panel2)' : undefined,
                 }}>
              {p.name} <span className="muted" style={{ fontSize: 10 }}>{p.code}</span>
            </div>
          ))}
        </div>

        {/* 开课列 */}
        <div className="card" style={{ flex: 1, minWidth: 0, opacity: selectedProgram ? 1 : 0.4 }}>
          <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>{terms.offering}</div>
          <form onSubmit={(e) => {
            e.preventDefault();
            wrap(() => api.createOffering(selectedProgram!, {
              code: offeringCode.trim(), name: offeringName.trim(),
            }))().then((ok) => { if (ok) { setOfferingCode(''); setOfferingName(''); } });
          }} style={{ display: 'flex', gap: 6, marginBottom: 10 }}>
            <input style={{ ...inputStyle, width: 110 }} placeholder="编码" value={offeringCode}
                   onChange={(e) => setOfferingCode(e.target.value)} />
            <input style={{ ...inputStyle, flex: 1 }} placeholder="名称" value={offeringName}
                   onChange={(e) => setOfferingName(e.target.value)} />
            <button className="btn btn-primary" type="submit"
                    disabled={!selectedProgram || !offeringCode.trim() || !offeringName.trim()}>+</button>
          </form>
          {(offeringList ?? []).map((o) => (
            <div key={o.id}
                 onClick={() => { setSelectedOffering(o.id); setSubmissionsOf(null); }}
                 style={{
                   padding: '7px 8px', cursor: 'pointer', fontSize: 12,
                   borderTop: '1px solid var(--border)',
                   background: selectedOffering === o.id ? 'var(--panel2)' : undefined,
                 }}>
              {o.name} <span className="muted" style={{ fontSize: 10 }}>{o.status}</span>
            </div>
          ))}
        </div>
      </div>

      {selectedOffering && (
        <>
          <div className="card">
            <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>开课成员</div>
            <form onSubmit={(e) => {
              e.preventDefault();
              wrap(() => api.addOfferingMember(selectedOffering, memberUsername.trim(), memberRole))()
                .then((ok) => { if (ok) setMemberUsername(''); });
            }} style={{ display: 'flex', gap: 6, marginBottom: 10 }}>
              <input style={inputStyle} placeholder="用户名（须已是租户成员）" value={memberUsername}
                     onChange={(e) => setMemberUsername(e.target.value)} />
              <select style={inputStyle} value={memberRole} onChange={(e) => setMemberRole(e.target.value)}>
                {['COURSE_OWNER', 'INSTRUCTOR', 'TEACHING_ASSISTANT', 'LEARNER', 'GRADER']
                  .map((r) => <option key={r} value={r}>{r}</option>)}
              </select>
              <button className="btn" type="submit" disabled={!memberUsername.trim()}>添加</button>
            </form>
            {(memberList ?? []).map((m) => (
              <div key={m.id} style={{ fontSize: 12, padding: '4px 0', borderTop: '1px solid var(--border)' }}>
                <span style={{ fontFamily: 'var(--mono)' }}>{m.username}</span>
                <span className="muted" style={{ marginLeft: 8, fontSize: 10 }}>{m.role} · {m.status}</span>
              </div>
            ))}
          </div>

          <div className="card">
            <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>{terms.assignment}</div>
            <form onSubmit={(e) => {
              e.preventDefault();
              wrap(() => api.createAssignment(selectedOffering, {
                title: assignTitle.trim(), releaseId: assignRelease,
              }))().then((ok) => { if (ok) setAssignTitle(''); });
            }} style={{ display: 'flex', gap: 6, marginBottom: 10, flexWrap: 'wrap' }}>
              <input style={{ ...inputStyle, flex: 1 }} placeholder="作业标题" value={assignTitle}
                     onChange={(e) => setAssignTitle(e.target.value)} />
              <select style={inputStyle} value={assignRelease}
                      onChange={(e) => setAssignRelease(e.target.value)}>
                <option value="">选择已发布任务版本</option>
                {(catalogList ?? []).map((c) => (
                  <option key={c.releaseId} value={c.releaseId}>
                    {c.title} v{c.version}
                  </option>
                ))}
              </select>
              <button className="btn" type="submit"
                      disabled={!assignTitle.trim() || !assignRelease}>创建</button>
            </form>
            {(assignmentList ?? []).map((a: AssignmentView) => (
              <div key={a.id} style={{
                fontSize: 12, padding: '6px 0', borderTop: '1px solid var(--border)',
                display: 'flex', alignItems: 'center', gap: 10,
              }}>
                <span style={{ flex: 1 }}>{a.title}</span>
                <span className="muted" style={{ fontSize: 10 }}>{a.status} · 满分 {a.maxScore}</span>
                {a.status === 'DRAFT' && (
                  <button className="btn" onClick={() => wrap(() => api.publishAssignment(a.id))()}>
                    发布
                  </button>
                )}
                <button className="btn"
                        onClick={() => setSubmissionsOf(submissionsOf === a.id ? null : a.id)}>
                  提交情况
                </button>
              </div>
            ))}
          </div>

          {submissionsOf && (
            <div className="card">
              <div className="muted" style={{ fontSize: 11, marginBottom: 8 }}>提交与评分</div>
              {(submissionList ?? []).map((s) => (
                <div key={s.id} style={{
                  fontSize: 12, padding: '6px 0', borderTop: '1px solid var(--border)',
                  display: 'flex', alignItems: 'center', gap: 10,
                }}>
                  <span style={{ fontFamily: 'var(--mono)' }}>{s.username}</span>
                  <span className="muted" style={{ fontSize: 10 }}>{s.status}</span>
                  {s.grade && (
                    <span style={{ color: 'var(--pass)' }}>{s.grade.score} 分</span>
                  )}
                  <span style={{ flex: 1 }} />
                  {s.status !== 'IN_PROGRESS' && (
                    <>
                      <input style={{ ...inputStyle, width: 70 }} placeholder="分数"
                             value={gradeInputs[s.id] ?? ''}
                             onChange={(e) => setGradeInputs({ ...gradeInputs, [s.id]: e.target.value })} />
                      <button className="btn" disabled={!gradeInputs[s.id]}
                              onClick={() => wrap(() => api.gradeSubmission(
                                s.id, Number(gradeInputs[s.id])))()}>
                        {s.grade ? '改分' : '评分'}
                      </button>
                    </>
                  )}
                </div>
              ))}
              {(submissionList ?? []).length === 0 && (
                <div className="muted" style={{ fontSize: 12 }}>尚无提交</div>
              )}
            </div>
          )}
        </>
      )}
    </div>
  );
}
