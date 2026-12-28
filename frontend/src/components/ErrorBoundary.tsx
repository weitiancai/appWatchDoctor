import React from 'react'

interface State { error: Error | null }

/** Catches render errors so a broken view shows a message instead of a blank page. */
export default class ErrorBoundary extends React.Component<{ children: React.ReactNode }, State> {
  state: State = { error: null }

  static getDerivedStateFromError(error: Error): State {
    return { error }
  }

  componentDidCatch(error: Error, info: React.ErrorInfo) {
    console.error('[ErrorBoundary]', error, info)
  }

  render() {
    if (this.state.error) {
      return (
        <div className="page">
          <div className="card" style={{ borderLeft: '5px solid #c62828' }}>
            <h2>页面出错了</h2>
            <p className="muted" style={{ margin: '8px 0 12px' }}>已拦截渲染异常，其它页面不受影响。可以刷新重试，或把下面的信息反馈给开发者。</p>
            <pre className="err-pre">{String(this.state.error?.message || this.state.error)}</pre>
            <div className="row gap" style={{ marginTop: 12 }}>
              <button className="btn primary" onClick={() => this.setState({ error: null })}>重试</button>
              <button className="btn ghost" onClick={() => location.reload()}>刷新页面</button>
              <button className="btn ghost" onClick={() => { location.hash = '#/dashboard'; this.setState({ error: null }) }}>回概览</button>
            </div>
          </div>
        </div>
      )
    }
    return this.props.children
  }
}
