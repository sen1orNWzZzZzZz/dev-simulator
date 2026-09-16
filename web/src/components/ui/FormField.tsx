import type { ReactNode } from 'react';

interface FormFieldProps {
  label: string;
  /** 字段级错误（VALIDATION_FAILED details.fieldErrors 的展示位） */
  error?: string | null;
  hint?: string;
  children: ReactNode;
}

/** FE-001 统一表单项：label + 控件 + hint/错误行（a11y：label htmlFor 由调用方用 id 关联）。 */
export function FormField({ label, error, hint, children }: FormFieldProps) {
  return (
    <label style={{ display: 'flex', flexDirection: 'column', gap: 4, fontSize: 12 }}>
      <span className="muted" style={{ fontSize: 11 }}>{label}</span>
      {children}
      {error
        ? <span role="alert" style={{ color: 'var(--blocked)', fontSize: 11 }}>{error}</span>
        : hint
          ? <span className="muted" style={{ fontSize: 10 }}>{hint}</span>
          : null}
    </label>
  );
}
