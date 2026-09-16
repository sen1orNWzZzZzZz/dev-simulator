import { Component, type ErrorInfo, type ReactNode } from 'react';

interface Props {
  children: ReactNode;
}

interface State {
  error: Error | null;
}

/** FE-001 渲染崩溃兜底：整树白屏 → 可读错误块 + 重载入口。 */
export class ErrorBoundary extends Component<Props, State> {
  state: State = { error: null };

  static getDerivedStateFromError(error: Error): State {
    return { error };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error('[ErrorBoundary]', error, info.componentStack);
  }

  render() {
    if (this.state.error) {
      return (
        <div style={{ maxWidth: 720, margin: '48px auto', padding: 24 }}>
          <div className="card" role="alert" style={{ borderColor: 'var(--blocked)' }}>
            <p style={{ color: 'var(--blocked)', fontSize: 13 }}>页面出现异常</p>
            <p className="muted" style={{ fontSize: 11, marginTop: 6 }}>
              {this.state.error.message}
            </p>
            <button className="btn" style={{ marginTop: 12 }} onClick={() => location.reload()}>
              重新加载
            </button>
          </div>
        </div>
      );
    }
    return this.props.children;
  }
}
