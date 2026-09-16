import type { ButtonHTMLAttributes, ReactNode } from 'react';

type Variant = 'default' | 'primary' | 'danger';

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: Variant;
  /** 异步提交进行中：禁用并展示等待文案，避免双击重复提交 */
  busy?: boolean;
  children: ReactNode;
}

/** FE-001 统一按钮：变体收敛到 default/primary/danger，busy 态内置。 */
export function Button({ variant = 'default', busy = false, disabled, children, ...rest }: ButtonProps) {
  const cls = variant === 'default' ? 'btn' : `btn btn-${variant}`;
  return (
    <button className={cls} disabled={disabled || busy} {...rest}>
      {busy ? '处理中…' : children}
    </button>
  );
}
